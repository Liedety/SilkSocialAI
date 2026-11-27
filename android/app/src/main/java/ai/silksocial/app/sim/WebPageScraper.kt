package ai.silksocial.app.sim

import ai.silksocial.app.ai.int
import ai.silksocial.app.ai.lenientJson
import ai.silksocial.app.ai.str
import ai.silksocial.app.data.repo.ImageRefererRegistry
import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.resume

/**
 * Offscreen Android WebView extractor used as a fallback for JavaScript-rendered galleries
 * when static HTTP parsing returns too few images.
 */
class WebPageScraper(private val context: Context) {
    private val mutex = Mutex()

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        private val EXTRACT_JS = """
            (() => {
              const seen = new Set();
              const out = [];
              const push = (raw, alt, w, h) => {
                if (!raw || typeof raw !== 'string') return;
                if (raw.startsWith('data:') || raw.startsWith('blob:')) return;
                let url = raw;
                try { url = new URL(raw, location.href).href; } catch (e) { return; }
                if (!url.startsWith('http') || seen.has(url)) return;
                seen.add(url);
                out.push({ url, alt: (alt || '').slice(0, 120), w: w || 0, h: h || 0 });
              };
              for (const img of document.images) {
                const w = img.naturalWidth || img.width || 0;
                const h = img.naturalHeight || img.height || 0;
                if ((w > 0 && w < 120) || (h > 0 && h < 120)) continue;
                const src = img.currentSrc || img.getAttribute('src') || img.dataset.src || img.dataset.original || '';
                push(src, img.alt, w, h);
              }
              for (const el of document.querySelectorAll('[data-src], [data-original], source[srcset]')) {
                const raw = el.getAttribute('data-src') || el.getAttribute('data-original') || (el.getAttribute('srcset') || '').split(',')[0].trim().split(' ')[0];
                push(raw, el.getAttribute('alt') || '', 0, 0);
              }
              for (const a of document.querySelectorAll('a[href]')) {
                const href = a.getAttribute('href') || '';
                if (/\.(jpe?g|png|webp|gif)(\?.*)?$/i.test(href)) {
                  push(href, a.getAttribute('title') || a.textContent || '', 0, 0);
                }
              }
              return JSON.stringify(out.slice(0, 45));
            })()
        """.trimIndent()
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun scrapeImages(pageUrl: String, timeoutMs: Long = 6_500L): List<ImageHit> = mutex.withLock {
        var webView: WebView? = null
        try {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<List<ImageHit>> { cont ->
                        val wv = WebView(context).also { webView = it }
                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            userAgentString = DESKTOP_UA
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            loadsImagesAutomatically = true
                        }
                        var settled = false
                        wv.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                if (settled) return
                                kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                                    delay(1_400L)
                                    if (settled || !cont.isActive) return@launch
                                    view.evaluateJavascript(EXTRACT_JS) { raw ->
                                        if (settled) return@evaluateJavascript
                                        settled = true
                                        val parsed = parseJsResult(raw, pageUrl)
                                        if (cont.isActive) cont.resume(parsed)
                                    }
                                }
                            }
                        }
                        cont.invokeOnCancellation { wv.stopLoading() }
                        wv.loadUrl(pageUrl)
                    }
                }
            } ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        } finally {
            val victim = webView
            if (victim != null) {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching {
                        victim.stopLoading()
                        victim.destroy()
                    }
                }
            }
        }
    }

    private fun parseJsResult(raw: String?, pageUrl: String): List<ImageHit> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        val elem = runCatching { lenientJson.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr = when (elem) {
            is JsonArray -> elem
            is JsonPrimitive -> elem.contentOrNull?.let { inner ->
                runCatching { lenientJson.parseToJsonElement(inner) as? JsonArray }.getOrNull()
            }
            else -> null
        } ?: return emptyList()
        return arr.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val url = o.str("url") ?: return@mapNotNull null
            ImageRefererRegistry.register(url, pageUrl)
            ImageHit(
                url = url,
                page = pageUrl,
                title = o.str("alt") ?: "",
                width = o.int("w") ?: 0,
                height = o.int("h") ?: 0,
            )
        }
    }
}
