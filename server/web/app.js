(function () {
    "use strict";

    const $ = (sel, root) => (root || document).querySelector(sel);
    const $$ = (sel, root) => Array.from((root || document).querySelectorAll(sel));

    const state = {
        lang: localStorage.getItem("silksocial.lang") || ((navigator.language || "en").toLowerCase().startsWith("ru") ? "ru" : "en"),
        view: "home",
        status: null,
        online: true,
        selectedIp: localStorage.getItem("silksocial.ip") || "",
        kind: "chat",
        uncensored: localStorage.getItem("silksocial.uncensored") === "1",
        modelsTab: "recommended",
        rec: {},
        recLoading: false,
        recError: "",
        searchQuery: "",
        searchResults: null,
        searching: false,
        searchError: "",
        inspect: null,
        inspectLoading: false,
        installed: null,
        hw: null,
        settings: null,
        logs: [],
        chat: [],
        chatAbort: null,
        lastDownloadState: "",
        pairSig: "",
    };

    const ICONS = {
        copy: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"><rect x="9" y="9" width="12" height="12" rx="2"/><path d="M5 15V5a2 2 0 0 1 2-2h10"/></svg>',
        check: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linejoin="round" stroke-linecap="round"><path d="M20 6 9 17l-5-5"/></svg>',
        refresh: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"><path d="M21 12a9 9 0 1 1-3-6.7"/><path d="M21 4v5h-5"/></svg>',
        trash: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"><path d="M3 6h18"/><path d="M8 6V4h8v2"/><path d="M6 6l1 14h10l1-14"/></svg>',
    };

    // ------------------------------------------------------------------ helpers

    function t(key, vars) {
        const dict = window.I18N[state.lang] || window.I18N.en;
        let text = dict[key] !== undefined ? dict[key] : (window.I18N.en[key] !== undefined ? window.I18N.en[key] : key);
        if (vars) Object.keys(vars).forEach((k) => { text = text.split("{" + k + "}").join(vars[k]); });
        return text;
    }

    function esc(value) {
        return String(value === undefined || value === null ? "" : value)
            .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
    }

    function fmtBytes(bytes) {
        if (!bytes) return "0";
        const gb = bytes / 1073741824;
        if (gb >= 1) return gb.toFixed(1) + " " + t("unitGb");
        return (bytes / 1048576).toFixed(0) + " " + t("unitMb");
    }

    function fmtNum(n) { return Number(n || 0).toLocaleString(state.lang === "ru" ? "ru-RU" : "en-US"); }

    function fmtEta(sec) {
        if (sec === null || sec === undefined) return "";
        if (sec < 60) return t("etaSec", { n: sec });
        if (sec < 3600) return t("etaMin", { n: Math.round(sec / 60) });
        return t("etaHour", { n: (sec / 3600).toFixed(1) });
    }

    async function api(path, options) {
        const opts = Object.assign({ headers: {} }, options || {});
        if (opts.body && typeof opts.body !== "string") {
            opts.body = JSON.stringify(opts.body);
            opts.headers["Content-Type"] = "application/json";
        }
        let res;
        try {
            res = await fetch(path, opts);
        } catch (e) {
            setOnline(false);
            throw { status: 0, message: "network" };
        }
        setOnline(true);
        if (!res.ok) {
            let detail = "";
            try {
                const data = await res.json();
                detail = data.detail || (data.error && data.error.message) || "";
                if (data.error && data.error.code === "local_only") showBanner(t("localOnly"));
            } catch (e) { /* not JSON */ }
            throw { status: res.status, message: String(detail) };
        }
        return res.json();
    }

    function errText(e) {
        if (!e) return t("error");
        if (e.status === 0) return t("connectionLost");
        if (e.message === "forbidden") return t("errForbidden");
        if (e.message === "not_found") return t("errNotFound");
        if (String(e.message || "").startsWith("network")) return t("errHfNetwork");
        return e.message || t("error");
    }

    function setOnline(value) {
        if (state.online === value) return;
        state.online = value;
        if (value) hideBanner(); else showBanner(t("connectionLost"));
        renderPill();
    }

    function showBanner(text) { const el = $("#banner"); el.textContent = text; el.hidden = false; }
    function hideBanner() { $("#banner").hidden = true; }
    function toast(text) { showBanner(text); setTimeout(hideBanner, 6000); }

    function copyText(text, btn) {
        const done = () => {
            if (!btn) return;
            btn.innerHTML = ICONS.check;
            setTimeout(() => { btn.innerHTML = ICONS.copy; }, 1500);
        };
        if (navigator.clipboard && window.isSecureContext) {
            navigator.clipboard.writeText(text).then(done, () => fallbackCopy(text, done));
        } else {
            fallbackCopy(text, done);
        }
    }

    function fallbackCopy(text, done) {
        const ta = document.createElement("textarea");
        ta.value = text;
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        try { document.execCommand("copy"); done(); } catch (e) { /* ignore */ }
        ta.remove();
    }

    // ------------------------------------------------------------------ top bar

    function applyStaticText() {
        document.documentElement.lang = state.lang;
        $$("[data-i18n]").forEach((el) => { el.textContent = t(el.dataset.i18n); });
        $$("#lang button").forEach((b) => b.classList.toggle("active", b.dataset.lang === state.lang));
    }

    function renderPill() {
        const pill = $("#statusPill");
        const text = $("#statusPillText");
        const s = state.status;
        pill.className = "pill";
        if (!state.online) {
            pill.classList.add("bad");
            text.textContent = t("pillOffline");
        } else if (!s) {
            pill.classList.add("busy");
            text.textContent = t("pillConnecting");
        } else if (s.model.is_loading) {
            pill.classList.add("busy");
            text.textContent = t("pillLoading");
        } else if (s.model.is_generating) {
            pill.classList.add("busy");
            text.textContent = t("pillGenerating");
        } else if (s.model.ready) {
            pill.classList.add("ok");
            text.textContent = t("pillReady");
        } else {
            text.textContent = t("pillNoModel");
        }
    }

    function setView(view) {
        if (!["home", "models", "system"].includes(view)) view = "home";
        state.view = view;
        if (location.hash !== "#" + view) history.replaceState(null, "", "#" + view);
        $$(".nav-btn").forEach((b) => b.classList.toggle("active", b.dataset.view === view));
        $$(".view").forEach((v) => v.classList.toggle("active", v.id === "view-" + view));
        if (view === "home") renderHome(true);
        if (view === "models") enterModels();
        if (view === "system") enterSystem();
    }

    // ------------------------------------------------------------------ messages and badges

    function loadErrorText(err) {
        if (!err) return "";
        switch (err.code) {
            case "engine_missing": return t("errEngineMissing");
            case "file_missing": return t("errFileMissing");
            case "is_projector": return t("errIsProjector");
            case "file_invalid": return t("errFileInvalid");
            case "out_of_memory": return t("errOom");
            case "load_failed": return t("errLoadFailed", { arch: err.arch || "?", engine: err.engine || "?" });
            case "engine_crash": return t("errEngineCrash");
            default: return err.message || t("error");
        }
    }

    function planNotes(plan) {
        const out = [];
        const warns = (plan && plan.warnings) || [];
        if (warns.includes("engine_cpu_only")) out.push({ cls: "warn", text: t("warnEngineCpuOnly") });
        else if (warns.includes("cpu_only_with_gpu")) out.push({ cls: "warn", text: t("warnCpuOnly") });
        if (warns.includes("partial_offload")) {
            const ratio = plan.n_layer ? (plan.layers_gpu / plan.n_layer) : 1;
            out.push({ cls: ratio < 0.5 ? "warn" : "", text: ratio < 0.5 ? t("warnPartialSlow") : t("infoPartialGpu") });
        }
        if (warns.includes("memory_tight")) out.push({ cls: "warn", text: t("warnMemory") });
        if (warns.includes("fallback_settings")) out.push({ cls: "", text: t("warnFallback") });
        if (warns.includes("ctx_above_training")) out.push({ cls: "", text: t("warnCtxTrain") });
        if (warns.includes("vision_handler_missing")) out.push({ cls: "warn", text: t("warnVisionNoHandler") });
        return out;
    }

    function notesHtml(notes) {
        return notes.map((n) => '<div class="note ' + n.cls + '">' + esc(n.text) + "</div>").join("");
    }

    function fitBadge(fit) {
        const map = {
            gpu_full: ["strong", "fitGpuFull"],
            gpu_partial: ["", "fitGpuPartial"],
            cpu_ok: ["", "fitCpuOk"],
            too_big: ["bad", "fitTooBig"],
            projector: ["", "fitProjector"],
        };
        const entry = map[fit];
        return entry ? '<span class="badge ' + entry[0] + '">' + esc(t(entry[1])) + "</span>" : "";
    }

    function archBadge(supported, arch) {
        return supported === false ? '<span class="badge bad">' + esc(t("archUnsupported", { a: arch || "?" })) + "</span>" : "";
    }

    function uncensoredBadge(item) {
        return item && item.uncensored ? '<span class="badge">' + esc(t("badgeUncensored")) + "</span>" : "";
    }

    // ------------------------------------------------------------------ HOME

    function initHome() {
        $("#view-home").innerHTML =
            '<div class="grid">' +
            '<div class="card" id="pairCard"></div>' +
            '<div class="card" id="modelCard"></div>' +
            "</div>" +
            '<div class="stack" style="margin-top:16px">' +
            '<div class="card" id="chatCard"></div>' +
            "</div>";
        renderChatCard();
    }

    function renderHome(force) {
        if (force) state.pairSig = "";
        const s = state.status;
        if (!s) return;
        renderPairCard(s);
        renderModelCard(s);
    }

    function selectedAdapter(s) {
        const list = s.network.adapters;
        const wanted = state.selectedIp || s.network.preferred_ip;
        return list.find((a) => a.ip === wanted) || list[0];
    }

    function adapterLabel(a) {
        const kind = t("net_" + a.kind) !== "net_" + a.kind ? t("net_" + a.kind) : a.kind;
        return a.ip + " - " + a.interface + " (" + kind + ")";
    }

    function phoneText(s) {
        if (!s.phone.connected) return t("phoneWaiting");
        const sec = s.phone.seconds_ago || 0;
        return t("phoneConnected", { s: sec, ip: s.phone.address || "" });
    }

    function renderPairCard(s) {
        const card = $("#pairCard");
        const adapter = selectedAdapter(s);
        const sig = JSON.stringify([adapter.pair_uri, s.network.adapters.map((a) => a.ip), state.lang]);
        if (sig !== state.pairSig) {
            state.pairSig = sig;
            const options = s.network.adapters.map((a) =>
                '<option value="' + esc(a.ip) + '"' + (a.ip === adapter.ip ? " selected" : "") + ">" + esc(adapterLabel(a)) + "</option>").join("");
            card.innerHTML =
                "<h2>" + esc(t("pairTitle")) + "</h2>" +
                '<div class="pair">' +
                '<div class="qr-box" id="qrBox" title="' + esc(adapter.pair_uri) + '"></div>' +
                '<div class="pair-side">' +
                '<div class="muted small">' + esc(t("pairHint")) + "</div>" +
                (s.network.adapters.length > 1
                    ? '<div><span class="field-label">' + esc(t("network")) + '</span><select id="adapterSelect" style="width:100%">' + options + "</select></div>"
                    : "") +
                (adapter.kind === "virtual" || adapter.kind === "loopback" ? '<div class="note warn">' + esc(t("virtualWarn")) + "</div>" : "") +
                '<div class="phone" id="phoneLine"></div>' +
                "</div></div>" +
                '<div style="margin-top:14px"><span class="field-label">' + esc(t("pairUrl")) + '</span>' +
                '<div class="url-row"><code id="pairUrl">' + esc(adapter.url) + '</code><button class="btn icon-btn" id="copyUrl" title="' + esc(t("copy")) + '">' + ICONS.copy + "</button></div></div>";
            drawQr($("#qrBox"), adapter.pair_uri);
            $("#copyUrl").onclick = () => copyText(adapter.url, $("#copyUrl"));
            const select = $("#adapterSelect");
            if (select) {
                select.onchange = () => {
                    state.selectedIp = select.value;
                    localStorage.setItem("silksocial.ip", select.value);
                    api("/api/settings", { method: "POST", body: { preferred_ip: select.value } }).catch(() => {});
                    renderPairCard(state.status);
                };
            }
        }
        $("#phoneLine").innerHTML = '<span class="dot' + (s.phone.connected ? " on" : "") + '"></span><span>' + esc(phoneText(s)) + "</span>";
    }

    function drawQr(box, text) {
        box.innerHTML = "";
        if (!window.QRCode) {
            box.textContent = t("qrUnavailable");
            return;
        }
        try {
            // The library builds the matrix; drawing it ourselves with whole-pixel modules keeps edges crisp.
            const holder = document.createElement("div");
            const qr = new window.QRCode(holder, { text: text, width: 172, height: 172, colorDark: "#000000", colorLight: "#ffffff", correctLevel: window.QRCode.CorrectLevel.M });
            const model = qr._oQRCode;
            const count = model.getModuleCount();
            const scale = Math.max(1, Math.floor(172 / count));
            const size = count * scale;
            const canvas = document.createElement("canvas");
            canvas.width = size;
            canvas.height = size;
            canvas.style.imageRendering = "pixelated";
            const ctx = canvas.getContext("2d");
            ctx.fillStyle = "#ffffff";
            ctx.fillRect(0, 0, size, size);
            ctx.fillStyle = "#000000";
            for (let r = 0; r < count; r++) {
                for (let c = 0; c < count; c++) {
                    if (model.isDark(r, c)) ctx.fillRect(c * scale, r * scale, scale, scale);
                }
            }
            box.appendChild(canvas);
        } catch (e) {
            box.textContent = t("qrUnavailable");
        }
    }

    function renderModelCard(s) {
        const m = s.model;
        const card = $("#modelCard");
        let html = "<h2>" + esc(t("modelTitle")) + "</h2>";
        if (!s.engine.available) {
            html += '<div class="note warn">' + esc(t("engineMissing")) + "</div>";
        }
        if (m.is_loading) {
            const pct = Math.round(m.loading_progress || 0);
            html += '<div class="item-title">' + esc(m.loading_model) + "</div>" +
                '<div class="muted small">' + esc(t("step_" + (m.loading_step_code || "preparing")) || m.loading_step) + " - " + esc(t("elapsed", { s: Math.round(m.loading_elapsed || 0) })) + "</div>" +
                '<div class="progress"><span style="width:' + pct + '%"></span></div>';
        } else if (m.ready) {
            const p = m.plan || {};
            html += '<div class="item-title">' + esc(m.model) + "</div>" +
                '<dl class="kv" style="margin-top:10px">' +
                "<dt>" + esc(t("ctx")) + "</dt><dd>" + fmtNum(m.n_ctx) + " " + esc(t("tokens")) + "</dd>" +
                "<dt>" + esc(t("vision")) + "</dt><dd>" + esc(m.projector ? t("yes") + " (" + m.projector + ")" : t("no")) + "</dd>" +
                "<dt>" + esc(t("offload")) + "</dt><dd>" + esc(t("offload_" + (p.offload || "none"))) + (p.n_layer ? " (" + p.layers_gpu + "/" + p.n_layer + ")" : "") + "</dd>" +
                "<dt>" + esc(t("recBatch")) + "</dt><dd>" + esc(m.recommended_batch) + "</dd>" +
                "<dt>" + esc(t("recPrompt")) + "</dt><dd>" + fmtNum(m.recommended_prompt_tokens) + " " + esc(t("tokens")) + "</dd>" +
                (m.load_seconds ? "<dt>" + esc(t("loadTime")) + "</dt><dd>" + esc(t("seconds", { s: m.load_seconds })) + "</dd>" : "") +
                "</dl>" + notesHtml(planNotes(p)) +
                '<div class="row" style="margin-top:12px"><button class="btn" id="unloadBtn">' + esc(t("unload")) + "</button>" +
                '<button class="btn ghost" id="toModels">' + esc(t("changeModel")) + "</button></div>";
        } else {
            html += '<div class="muted">' + esc(t("noModel")) + "</div>" +
                '<div class="row" style="margin-top:12px"><button class="btn primary" id="toModels">' + esc(t("chooseModel")) + "</button></div>";
        }
        if (m.load_error && !m.is_loading) html += '<div class="note warn">' + esc(loadErrorText(m.load_error)) + "</div>";
        card.innerHTML = html;
        const unload = $("#unloadBtn");
        if (unload) unload.onclick = async () => { unload.disabled = true; await api("/api/models/unload", { method: "POST" }).catch(() => {}); refreshStatus(); };
        const toModels = $("#toModels");
        if (toModels) toModels.onclick = () => setView("models");
    }

    // ------------------------------------------------------------------ chat test

    function renderChatCard() {
        $("#chatCard").innerHTML =
            "<h2>" + esc(t("chatTitle")) + "</h2>" +
            '<div class="muted small" style="margin-bottom:10px">' + esc(t("chatHint")) + "</div>" +
            '<div class="chat-log" id="chatLog"></div>' +
            '<div class="row"><input type="text" id="chatInput" style="flex:1" placeholder="' + esc(t("chatPlaceholder")) + '">' +
            '<button class="btn primary" id="chatSend">' + esc(t("send")) + '</button><button class="btn ghost" id="chatClear">' + esc(t("clear")) + "</button></div>";
        $("#chatSend").onclick = sendChat;
        $("#chatInput").onkeydown = (e) => { if (e.key === "Enter") sendChat(); };
        $("#chatClear").onclick = () => { if (state.chatAbort) state.chatAbort.abort(); state.chat = []; redrawChat(); };
        redrawChat();
    }

    function redrawChat() {
        const log = $("#chatLog");
        if (!log) return;
        if (!state.chat.length) {
            log.innerHTML = '<div class="muted small">' + esc(t("chatEmpty")) + "</div>";
            return;
        }
        log.innerHTML = state.chat.map((m) => {
            let html = "";
            if (m.reasoning) html += '<div class="msg reasoning">' + esc(m.reasoning) + "</div>";
            html += '<div class="msg"><span class="who">' + esc(m.role === "user" ? t("you") : t("model")) + "</span>" + esc(m.content || (m.pending ? "..." : "")) + "</div>";
            return html;
        }).join("");
        log.scrollTop = log.scrollHeight;
    }

    async function sendChat() {
        const input = $("#chatInput");
        const text = input.value.trim();
        if (!text || state.chatAbort) return;
        input.value = "";
        state.chat.push({ role: "user", content: text });
        const reply = { role: "assistant", content: "", reasoning: "", pending: true };
        state.chat.push(reply);
        redrawChat();
        const controller = new AbortController();
        state.chatAbort = controller;
        try {
            const res = await fetch("/v1/chat/completions", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    messages: state.chat.filter((m) => m !== reply).map((m) => ({ role: m.role, content: m.content })),
                    stream: true,
                    max_tokens: 512,
                }),
                signal: controller.signal,
            });
            if (!res.ok) {
                let msg = t("error");
                try { const d = await res.json(); msg = (d.error && d.error.message) || msg; } catch (e) { /* ignore */ }
                reply.content = msg;
            } else {
                const reader = res.body.getReader();
                const decoder = new TextDecoder();
                let buf = "";
                for (;;) {
                    const { value, done } = await reader.read();
                    if (done) break;
                    buf += decoder.decode(value, { stream: true });
                    let idx;
                    while ((idx = buf.indexOf("\n\n")) >= 0) {
                        const line = buf.slice(0, idx).trim();
                        buf = buf.slice(idx + 2);
                        if (!line.startsWith("data:")) continue;
                        const data = line.slice(5).trim();
                        if (data === "[DONE]") continue;
                        try {
                            const obj = JSON.parse(data);
                            if (obj.error) { reply.content += "\n" + obj.error.message; continue; }
                            const d = (obj.choices && obj.choices[0] && obj.choices[0].delta) || {};
                            if (d.content) reply.content += d.content;
                            if (d.reasoning_content) reply.reasoning += d.reasoning_content;
                        } catch (e) { /* partial line */ }
                    }
                    redrawChat();
                }
            }
        } catch (e) {
            if (e.name !== "AbortError") reply.content = t("connectionLost");
        } finally {
            reply.pending = false;
            state.chatAbort = null;
            redrawChat();
        }
    }

    // ------------------------------------------------------------------ MODELS

    function initModels() {
        $("#view-models").innerHTML =
            '<div class="tabs" id="modelsTabs">' +
            '<button class="tab" data-tab="recommended" data-i18n="tabRecommended"></button>' +
            '<button class="tab" data-tab="search" data-i18n="tabSearch"></button>' +
            '<button class="tab" data-tab="installed" data-i18n="tabInstalled"></button>' +
            "</div>" +
            '<div id="modelsBody"></div>';
        $$("#modelsTabs .tab").forEach((b) => {
            b.onclick = () => { state.modelsTab = b.dataset.tab; state.inspect = null; enterModels(); };
        });
    }

    function enterModels() {
        applyStaticText();
        $$("#modelsTabs .tab").forEach((b) => b.classList.toggle("active", b.dataset.tab === state.modelsTab && !state.inspect));
        if (state.inspect || state.inspectLoading) return renderInspect();
        if (state.modelsTab === "recommended") return renderRecommended(false);
        if (state.modelsTab === "search") return renderSearch();
        return renderInstalled();
    }

    function filterBarHtml() {
        return '<div class="row" style="margin-bottom:14px">' +
            '<div class="chips">' +
            '<button class="chip' + (state.kind === "chat" ? " active" : "") + '" data-kind="chat">' + esc(t("kindChat")) + "</button>" +
            '<button class="chip' + (state.kind === "vision" ? " active" : "") + '" data-kind="vision">' + esc(t("kindVision")) + "</button>" +
            "</div>" +
            '<label class="check" title="' + esc(t("uncensoredHint")) + '"><input type="checkbox" id="uncensoredToggle"' + (state.uncensored ? " checked" : "") + "><span>" + esc(t("uncensored")) + "</span></label>" +
            '<span class="spacer"></span>' +
            "</div>";
    }

    function bindFilterBar(onChange) {
        $$(".chip[data-kind]").forEach((c) => {
            c.onclick = () => { state.kind = c.dataset.kind; onChange(); };
        });
        const tog = $("#uncensoredToggle");
        if (tog) tog.onchange = () => {
            state.uncensored = tog.checked;
            localStorage.setItem("silksocial.uncensored", tog.checked ? "1" : "0");
            onChange();
        };
    }

    function recKey() { return state.kind + ":" + (state.uncensored ? 1 : 0); }

    async function renderRecommended(refresh) {
        const body = $("#modelsBody");
        const key = recKey();
        const data = state.rec[key];
        body.innerHTML = filterBarHtml() +
            '<div class="card"><div class="row"><h2 style="margin:0">' + esc(t("recTitle")) + '</h2><span class="spacer"></span>' +
            '<button class="btn ghost" id="recRefresh">' + ICONS.refresh + esc(t("refresh")) + "</button></div>" +
            '<div id="recBody" style="margin-top:12px"></div></div>';
        bindFilterBar(() => renderRecommended(false));
        $("#recRefresh").onclick = () => renderRecommended(true);
        const target = $("#recBody");
        if (data && !refresh) {
            target.innerHTML = recListHtml(data);
            bindRecList(data.items);
            return;
        }
        target.innerHTML = '<div class="empty">' + esc(t("loadingCatalog")) + "</div>";
        try {
            const res = await api("/api/recommendations?kind=" + state.kind + "&uncensored=" + (state.uncensored ? "true" : "false") + (refresh ? "&refresh=true" : ""));
            state.rec[key] = res;
            if (recKey() === key && state.modelsTab === "recommended" && !state.inspect) {
                target.innerHTML = recListHtml(res);
                bindRecList(res.items);
            }
        } catch (e) {
            target.innerHTML = '<div class="note warn">' + esc(t("catalogError")) + " " + esc(errText(e)) + "</div>";
        }
    }

    function profileHtml(profile) {
        if (!profile) return "";
        return '<div class="muted small" style="margin-bottom:10px">' + esc(t("profileLine", {
            tier: t("tier_" + profile.tier),
            gpu: profile.gpu_budget_gb,
            ram: profile.ram_budget_gb,
        })) + "</div>";
    }

    function recListHtml(data) {
        if (!data.items.length) return profileHtml(data.profile) + '<div class="empty">' + esc(t("recEmpty")) + "</div>";
        let group = "";
        let html = profileHtml(data.profile) + '<div class="list">';
        data.items.forEach((item, idx) => {
            if (item.group !== group) {
                group = item.group;
                html += '<h3>' + esc(t("group_" + group)) + "</h3>";
            }
            html += '<div class="item"><div class="item-main">' +
                '<div class="item-title"><button class="link" data-open="' + esc(item.repo_id) + '">' + esc(item.repo_id) + "</button></div>" +
                '<div class="item-meta">' +
                (item.params_b ? "<span>" + esc(t("paramsB", { n: item.params_b })) + "</span>" : "") +
                "<span>" + esc(item.file.quant || "") + "</span>" +
                "<span>" + esc(fmtBytes(item.total_bytes)) + "</span>" +
                fitBadge(item.fit) + archBadge(item.arch_supported, item.arch) + uncensoredBadge(item) +
                (item.projector ? '<span class="badge">' + esc(t("badgeVision")) + "</span>" : "") +
                "<span>" + esc(t("downloadsN", { n: fmtNum(item.downloads) })) + "</span>" +
                "</div></div>" +
                '<div class="item-actions">' +
                (item.installed
                    ? '<span class="badge strong">' + esc(t("installed")) + "</span>"
                    : '<button class="btn primary" data-rec="' + idx + '">' + esc(t("downloadAndLoad")) + "</button>") +
                "</div></div>";
        });
        return html + "</div>";
    }

    function bindRecList(items) {
        $$("[data-open]").forEach((b) => { b.onclick = () => openRepo(b.dataset.open); });
        $$("[data-rec]").forEach((b) => {
            b.onclick = () => {
                const item = items[Number(b.dataset.rec)];
                const files = [{ filename: item.file.filename, size_bytes: item.file.size_bytes, role: "model", local_name: item.file.local_name }];
                if (item.projector) files.push({ filename: item.projector.filename, size_bytes: item.projector.size_bytes, role: "projector", local_name: item.projector.local_name });
                startDownload(item.repo_id, files, true, b);
            };
        });
    }

    function renderSearch() {
        const body = $("#modelsBody");
        body.innerHTML = filterBarHtml() +
            '<div class="card">' +
            '<div class="row"><input type="text" id="searchInput" style="flex:1" placeholder="' + esc(t("searchPlaceholder")) + '" value="' + esc(state.searchQuery) + '">' +
            '<button class="btn primary" id="searchBtn">' + esc(t("search")) + "</button></div>" +
            '<div class="muted small" style="margin-top:8px">' + esc(state.uncensored ? t("searchHintUncensored") : t("searchHint")) + "</div>" +
            '<div id="searchBody" style="margin-top:12px"></div></div>';
        bindFilterBar(() => { state.searchResults = null; renderSearch(); if (state.searchQuery || state.uncensored) runSearch(); });
        $("#searchBtn").onclick = runSearch;
        $("#searchInput").onkeydown = (e) => { if (e.key === "Enter") runSearch(); };
        drawSearchResults();
    }

    async function runSearch() {
        const input = $("#searchInput");
        const q = (input ? input.value : state.searchQuery).trim();
        state.searchQuery = q;
        if (!q && !state.uncensored) return;
        if (q.includes("/") && !q.includes(" ") && q.split("/").filter(Boolean).length >= 2 && (q.includes("huggingface.co") || q.split("/").length === 2)) {
            return openRepo(q);
        }
        state.searching = true;
        state.searchError = "";
        drawSearchResults();
        try {
            const res = await api("/api/hf/search?q=" + encodeURIComponent(q) + "&kind=" + state.kind + "&uncensored=" + (state.uncensored ? "true" : "false"));
            state.searchResults = res.results;
        } catch (e) {
            state.searchResults = null;
            state.searchError = errText(e);
        }
        state.searching = false;
        if (state.modelsTab === "search" && !state.inspect) drawSearchResults();
    }

    function drawSearchResults() {
        const target = $("#searchBody");
        if (!target) return;
        if (state.searching) { target.innerHTML = '<div class="empty">' + esc(t("searching")) + "</div>"; return; }
        if (state.searchError) { target.innerHTML = '<div class="note warn">' + esc(state.searchError) + "</div>"; return; }
        if (!state.searchResults) { target.innerHTML = ""; return; }
        if (!state.searchResults.length) { target.innerHTML = '<div class="empty">' + esc(t("nothingFound")) + "</div>"; return; }
        target.innerHTML = '<div class="list">' + state.searchResults.map((r) =>
            '<div class="item"><div class="item-main">' +
            '<div class="item-title"><button class="link" data-open="' + esc(r.repo_id) + '">' + esc(r.repo_id) + "</button></div>" +
            '<div class="item-meta">' +
            (r.params_b ? "<span>" + esc(t("paramsB", { n: r.params_b })) + "</span>" : "") +
            (r.arch ? "<span>" + esc(r.arch) + "</span>" : "") +
            archBadge(r.arch_supported, r.arch) + uncensoredBadge(r) +
            "<span>" + esc(t("downloadsN", { n: fmtNum(r.downloads) })) + "</span>" +
            "</div></div>" +
            '<div class="item-actions"><button class="btn" data-open="' + esc(r.repo_id) + '">' + esc(t("open")) + "</button></div></div>"
        ).join("") + "</div>";
        $$("[data-open]", target).forEach((b) => { b.onclick = () => openRepo(b.dataset.open); });
    }

    async function openRepo(repoId) {
        state.inspect = null;
        state.inspectLoading = repoId;
        enterModels();
        try {
            state.inspect = await api("/api/hf/inspect", { method: "POST", body: { repo_id: repoId, kind: state.kind } });
        } catch (e) {
            state.inspect = { error: errText(e), repo_id: repoId };
        }
        state.inspectLoading = false;
        if (state.view === "models") enterModels();
    }

    function renderInspect() {
        const body = $("#modelsBody");
        const back = '<button class="btn ghost" id="inspectBack">' + esc(t("back")) + "</button>";
        if (state.inspectLoading) {
            body.innerHTML = '<div class="row" style="margin-bottom:12px">' + back + "</div>" +
                '<div class="card"><div class="empty">' + esc(t("loadingRepo", { r: state.inspectLoading })) + "</div></div>";
            $("#inspectBack").onclick = () => { state.inspectLoading = false; state.inspect = null; enterModels(); };
            return;
        }
        const r = state.inspect;
        let html = '<div class="row" style="margin-bottom:12px">' + back + "</div>";
        if (r.error) {
            html += '<div class="card"><h2>' + esc(r.repo_id) + '</h2><div class="note warn">' + esc(r.error) + "</div></div>";
            body.innerHTML = html;
            $("#inspectBack").onclick = () => { state.inspect = null; enterModels(); };
            return;
        }
        html += '<div class="card"><h2>' + esc(r.repo_id) + "</h2>" +
            '<div class="item-meta" style="margin-bottom:12px">' +
            (r.params_b ? "<span>" + esc(t("paramsB", { n: r.params_b })) + "</span>" : "") +
            (r.arch ? "<span>" + esc(r.arch) + "</span>" : "") +
            (r.kind === "vision" ? '<span class="badge">' + esc(t("badgeVision")) + "</span>" : "") +
            archBadge(r.arch_supported, r.arch) + uncensoredBadge(r) +
            '<a class="small muted" href="https://huggingface.co/' + esc(r.repo_id) + '" target="_blank" rel="noopener">huggingface.co</a>' +
            "</div>";
        const rec = r.recommended_download;
        if (rec && rec.file) {
            html += "<h3>" + esc(t("recommendedFile")) + "</h3>" +
                '<div class="item"><div class="item-main"><div class="item-title">' + esc(rec.file.local_name) + "</div>" +
                '<div class="item-meta"><span>' + esc(fmtBytes(rec.total_bytes)) + "</span>" + fitBadge(rec.file.fit) +
                (rec.projector ? "<span>" + esc(t("withProjector", { p: rec.projector.local_name })) + "</span>" : "") +
                "</div></div>" +
                '<div class="item-actions">' +
                (rec.all_installed
                    ? '<button class="btn" id="recLoad">' + esc(t("load")) + "</button>"
                    : '<button class="btn primary" id="recDownload">' + esc(t("downloadAndLoad")) + "</button>") +
                "</div></div>";
        }
        if (!r.has_gguf) {
            html += '<div class="note warn">' + esc(t("noGguf")) + "</div>";
            if (r.suggestions && r.suggestions.length) {
                html += "<h3>" + esc(t("suggestions")) + '</h3><div class="list">' + r.suggestions.map((sg) =>
                    '<div class="item"><div class="item-main"><div class="item-title"><button class="link" data-open="' + esc(sg.repo_id) + '">' + esc(sg.repo_id) + "</button></div></div></div>").join("") + "</div>";
            }
        } else {
            html += "<h3>" + esc(t("allFiles")) + '</h3><div class="list">' + r.files.map((f, idx) =>
                '<div class="item"><div class="item-main"><div class="item-title">' + esc(f.filename) + "</div>" +
                '<div class="item-meta"><span>' + esc(fmtBytes(f.size_bytes)) + "</span>" + (f.quant ? "<span>" + esc(f.quant) + "</span>" : "") +
                fitBadge(f.fit) + (f.split ? '<span class="badge bad">' + esc(t("splitFile")) + "</span>" : "") + "</div></div>" +
                '<div class="item-actions">' +
                (f.installed ? '<span class="badge strong">' + esc(t("installed")) + "</span>"
                    : (f.split ? "" : '<button class="btn" data-file="' + idx + '">' + esc(t("download")) + "</button>")) +
                "</div></div>").join("") + "</div>";
        }
        html += "</div>";
        body.innerHTML = html;
        $("#inspectBack").onclick = () => { state.inspect = null; enterModels(); };
        $$("[data-open]", body).forEach((b) => { b.onclick = () => openRepo(b.dataset.open); });
        const dl = $("#recDownload");
        if (dl) dl.onclick = () => {
            const files = [{ filename: rec.file.filename, size_bytes: rec.file.size_bytes, role: "model", local_name: rec.file.local_name }];
            if (rec.projector) files.push({ filename: rec.projector.filename, size_bytes: rec.projector.size_bytes, role: "projector", local_name: rec.projector.local_name });
            startDownload(r.repo_id, files, true, dl);
        };
        const ld = $("#recLoad");
        if (ld) ld.onclick = () => loadModel(rec.file.local_name, rec.projector ? rec.projector.local_name : null);
        $$("[data-file]", body).forEach((b) => {
            b.onclick = () => {
                const f = r.files[Number(b.dataset.file)];
                startDownload(r.repo_id, [{ filename: f.filename, size_bytes: f.size_bytes, role: f.is_projector ? "projector" : "model", local_name: f.local_name }], false, b);
            };
        });
    }

    async function renderInstalled() {
        const body = $("#modelsBody");
        body.innerHTML = '<div class="card"><div class="row"><h2 style="margin:0">' + esc(t("installedTitle")) + '</h2><span class="spacer"></span>' +
            '<button class="btn ghost" id="instRefresh">' + ICONS.refresh + esc(t("refresh")) + "</button></div>" +
            '<div id="instBody" style="margin-top:12px"><div class="empty">' + esc(t("loading")) + "</div></div></div>";
        $("#instRefresh").onclick = renderInstalled;
        try {
            state.installed = await api("/api/models");
        } catch (e) {
            $("#instBody").innerHTML = '<div class="note warn">' + esc(errText(e)) + "</div>";
            return;
        }
        drawInstalled();
    }

    function drawInstalled() {
        const target = $("#instBody");
        if (!target || !state.installed) return;
        const data = state.installed;
        const busy = state.status && state.status.model.is_loading;
        let html = '<div class="muted small" style="margin-bottom:8px">' + esc(t("modelsDir")) + ' <code>' + esc(data.models_dir) + "</code></div>";
        if (!data.models.length && !data.projectors.length) {
            target.innerHTML = html + '<div class="empty">' + esc(t("noInstalled")) + "</div>";
            return;
        }
        html += '<div class="list">' + data.models.map((m) =>
            '<div class="item"><div class="item-main"><div class="item-title">' + esc(m.filename) + "</div>" +
            '<div class="item-meta"><span>' + esc(fmtBytes(m.size_bytes)) + "</span>" + (m.arch ? "<span>" + esc(m.arch) + "</span>" : "") +
            (m.projector ? '<span class="badge">' + esc(t("badgeVision")) + "</span>" : "") +
            (m.is_active ? '<span class="badge strong">' + esc(t("active")) + "</span>" : "") +
            (!m.valid ? '<span class="badge bad">' + esc(t("invalidFile")) + "</span>" : "") +
            "</div></div>" +
            '<div class="item-actions">' +
            (m.is_active ? "" : '<button class="btn primary" data-load="' + esc(m.filename) + '" data-proj="' + esc(m.projector || "") + '"' + (busy || !m.valid ? " disabled" : "") + ">" + esc(t("load")) + "</button>") +
            '<button class="btn icon-btn" data-del="' + esc(m.filename) + '" title="' + esc(t("delete")) + '">' + ICONS.trash + "</button>" +
            "</div></div>").join("") +
            data.projectors.map((p) =>
                '<div class="item"><div class="item-main"><div class="item-title">' + esc(p.filename) + "</div>" +
                '<div class="item-meta"><span>' + esc(fmtBytes(p.size_bytes)) + "</span>" + fitBadge("projector") +
                (p.is_active ? '<span class="badge strong">' + esc(t("active")) + "</span>" : "") + "</div></div>" +
                '<div class="item-actions"><button class="btn icon-btn" data-del="' + esc(p.filename) + '" title="' + esc(t("delete")) + '">' + ICONS.trash + "</button></div></div>"
            ).join("") + "</div>";
        target.innerHTML = html;
        $$("[data-load]", target).forEach((b) => { b.onclick = () => loadModel(b.dataset.load, b.dataset.proj || null); });
        $$("[data-del]", target).forEach((b) => {
            b.onclick = async () => {
                if (!confirm(t("confirmDelete", { f: b.dataset.del }))) return;
                try { await api("/api/models/" + encodeURIComponent(b.dataset.del), { method: "DELETE" }); } catch (e) { toast(errText(e)); }
                renderInstalled();
            };
        });
    }

    async function startDownload(repoId, files, loadAfter, btn) {
        if (btn) btn.disabled = true;
        try {
            await api("/api/downloads", { method: "POST", body: { repo_id: repoId, files: files, load_after: loadAfter } });
            toast(t("downloadStarted"));
            refreshStatus();
        } catch (e) {
            if (btn) btn.disabled = false;
            if (e.status === 409) toast(t("downloadBusy"));
            else if (e.status === 507) toast(t("diskFull"));
            else toast(errText(e));
        }
    }

    async function loadModel(model, projector) {
        try {
            await api("/api/models/load", { method: "POST", body: { model: model, projector: projector || null } });
            toast(t("loadingStarted"));
            setView("home");
            refreshStatus();
        } catch (e) {
            toast(e.status === 409 ? t("loadBusy") : errText(e));
        }
    }

    function renderDownload() {
        const bar = $("#downloadBar");
        const d = state.status && state.status.download;
        if (!d) { bar.hidden = true; return; }
        bar.hidden = false;
        const stateKey = d.status + ":" + d.repo_id;
        if (stateKey !== state.lastDownloadState) {
            state.lastDownloadState = stateKey;
            if (d.status === "completed") { state.rec = {}; if (state.view === "models" && state.modelsTab === "installed") renderInstalled(); }
        }
        let text;
        if (d.status === "downloading") {
            text = t("downloadingFile", { f: d.current, i: d.index, n: d.count }) + " - " + d.percent + "%" +
                (d.speed_bps ? " - " + fmtBytes(d.speed_bps) + "/" + t("unitSec") : "") + (d.eta_sec ? " - " + fmtEta(d.eta_sec) : "");
        } else if (d.status === "completed") text = t("downloadDone");
        else if (d.status === "cancelled") text = t("downloadCancelled");
        else text = t("downloadFailed", { e: d.error || "" });
        bar.innerHTML = '<div class="inner"><div class="grow"><div class="small">' + esc(text) + "</div>" +
            '<div class="progress"><span style="width:' + (d.percent || 0) + '%"></span></div></div>' +
            (d.status === "downloading" ? '<button class="btn" id="dlCancel">' + esc(t("cancel")) + "</button>" : "") + "</div>";
        const c = $("#dlCancel");
        if (c) c.onclick = () => api("/api/downloads/cancel", { method: "POST" }).catch(() => {});
    }

    // ------------------------------------------------------------------ SYSTEM

    function initSystem() {
        $("#view-system").innerHTML =
            '<div class="grid">' +
            '<div class="card" id="hwCard"></div>' +
            '<div class="card" id="engineCard"></div>' +
            "</div>" +
            '<div class="stack" style="margin-top:16px">' +
            '<div class="card" id="settingsCard"></div>' +
            '<div class="card" id="logsCard"></div>' +
            "</div>";
    }

    async function enterSystem() {
        renderEngine();
        renderLogsCard();
        refreshLogs();
        $("#hwCard").innerHTML = "<h2>" + esc(t("hwTitle")) + '</h2><div class="empty">' + esc(t("loading")) + "</div>";
        try { state.hw = await api("/api/hardware"); } catch (e) { state.hw = null; }
        renderHardware();
        try { state.settings = await api("/api/settings"); } catch (e) { state.settings = null; }
        renderSettings();
    }

    function renderHardware() {
        const card = $("#hwCard");
        if (!state.hw) { card.innerHTML = "<h2>" + esc(t("hwTitle")) + '</h2><div class="note warn">' + esc(t("error")) + "</div>"; return; }
        const hw = state.hw.hardware;
        const p = state.hw.profile;
        const gib = 1073741824;
        card.innerHTML = "<h2>" + esc(t("hwTitle")) + '</h2><dl class="kv">' +
            "<dt>" + esc(t("os")) + "</dt><dd>" + esc(hw.os) + "</dd>" +
            "<dt>CPU</dt><dd>" + esc((hw.cpu.name ? hw.cpu.name + ", " : "") + t("cores", { c: hw.cpu.cores, t: hw.cpu.threads })) + "</dd>" +
            "<dt>RAM</dt><dd>" + (hw.ram_total / gib).toFixed(1) + " " + esc(t("unitGb")) + " (" + esc(t("free")) + " " + (hw.ram_available / gib).toFixed(1) + ")</dd>" +
            "<dt>GPU</dt><dd>" + (hw.gpu.has_gpu ? esc(hw.gpu.name) + ", " + (hw.gpu.vram_total / gib).toFixed(1) + " " + esc(t("unitGb")) : esc(t("none"))) + "</dd>" +
            "<dt>" + esc(t("tier")) + "</dt><dd>" + esc(t("tier_" + p.tier)) + "</dd>" +
            "</dl>";
    }

    function renderEngine() {
        const card = $("#engineCard");
        const s = state.status;
        if (!card || !s) return;
        const e = s.engine;
        const attempts = (s.engine_setup && s.engine_setup.attempts) || [];
        card.innerHTML = "<h2>" + esc(t("engineTitle")) + '</h2><dl class="kv">' +
            "<dt>" + esc(t("status")) + "</dt><dd>" + esc(e.available ? t("engineOk") : t("engineMissing")) + "</dd>" +
            (e.version ? "<dt>" + esc(t("version")) + "</dt><dd>llama-cpp-python " + esc(e.version) + "</dd>" : "") +
            "<dt>" + esc(t("backend")) + "</dt><dd>" + esc(e.gpu_offload ? t("backendGpu") : t("backendCpu")) + "</dd>" +
            "<dt>" + esc(t("hubVersion")) + "</dt><dd>" + esc(s.version) + "</dd>" +
            "<dt>" + esc(t("port")) + "</dt><dd>" + esc(s.port) + "</dd>" +
            "</dl>" +
            (e.error ? '<div class="note warn">' + esc(e.error) + "</div>" : "") +
            (attempts.length ? "<h3>" + esc(t("setupTrace")) + '</h3><div class="small muted">' + attempts.slice(-6).map((a) =>
                esc((a.label || a.name || "") + ": " + (a.result || "") + (a.reason ? " (" + a.reason + ")" : ""))).join("<br>") + "</div>" : "") +
            '<div class="note">' + esc(t("repairHint")) + "</div>";
    }

    function renderSettings() {
        const card = $("#settingsCard");
        const st = state.settings;
        if (!st) { card.innerHTML = "<h2>" + esc(t("settingsTitle")) + '</h2><div class="note warn">' + esc(t("error")) + "</div>"; return; }
        const ctxOptions = ["auto", "4096", "8192", "16384", "32768", "65536"];
        card.innerHTML = "<h2>" + esc(t("settingsTitle")) + "</h2>" +
            '<div class="grid">' +
            '<div class="field"><span class="field-label">' + esc(t("setCtx")) + '</span><select id="setCtx">' +
            ctxOptions.map((o) => '<option value="' + o + '"' + (String(st.ctx_mode) === o ? " selected" : "") + ">" + esc(o === "auto" ? t("auto") : fmtNum(o)) + "</option>").join("") +
            (ctxOptions.includes(String(st.ctx_mode)) ? "" : '<option value="' + esc(st.ctx_mode) + '" selected>' + esc(st.ctx_mode) + "</option>") +
            "</select></div>" +
            '<div class="field"><span class="field-label">' + esc(t("setLayers")) + '</span><input type="text" id="setLayers" value="' + esc(st.gpu_layers_mode) + '" placeholder="auto"></div>' +
            '<div class="field"><span class="field-label">' + esc(t("setCtxCap")) + '</span><input type="number" id="setCtxCap" min="2048" max="131072" step="1024" value="' + esc(st.ctx_cap) + '"></div>' +
            "</div>" +
            '<div class="stack" style="gap:8px">' +
            '<label class="check"><input type="checkbox" id="setKv"' + (st.kv_quant ? " checked" : "") + "><span>" + esc(t("setKv")) + "</span></label>" +
            '<label class="check"><input type="checkbox" id="setAuto"' + (st.auto_load_last ? " checked" : "") + "><span>" + esc(t("setAutoLoad")) + "</span></label>" +
            "</div>" +
            '<div class="row" style="margin-top:14px"><button class="btn primary" id="saveSettings">' + esc(t("save")) + '</button><span class="muted small" id="settingsMsg"></span></div>' +
            '<div class="note">' + esc(t("settingsHint")) + "</div>";
        $("#saveSettings").onclick = async () => {
            const layers = $("#setLayers").value.trim();
            const body = {
                ctx_mode: $("#setCtx").value,
                gpu_layers_mode: layers === "" ? "auto" : layers,
                ctx_cap: Number($("#setCtxCap").value) || 32768,
                kv_quant: $("#setKv").checked,
                auto_load_last: $("#setAuto").checked,
            };
            try {
                state.settings = await api("/api/settings", { method: "POST", body: body });
                $("#settingsMsg").textContent = t("saved");
            } catch (e) {
                $("#settingsMsg").textContent = errText(e);
            }
        };
    }

    function renderLogsCard() {
        const card = $("#logsCard");
        if (card.dataset.ready) return;
        card.dataset.ready = "1";
        card.innerHTML = '<div class="row"><h2 style="margin:0">' + esc(t("logsTitle")) + '</h2><span class="spacer"></span>' +
            '<button class="btn ghost" id="logsRefresh">' + ICONS.refresh + esc(t("refresh")) + "</button>" +
            '<button class="btn ghost" id="logsClear">' + esc(t("clear")) + "</button>" +
            '<a class="btn" href="/api/logs/download">' + esc(t("downloadReport")) + "</a></div>" +
            '<pre class="logs" id="logsBox" style="margin-top:12px"></pre>';
        $("#logsRefresh").onclick = refreshLogs;
        $("#logsClear").onclick = async () => { await api("/api/logs/clear", { method: "POST" }).catch(() => {}); refreshLogs(); };
    }

    async function refreshLogs() {
        try {
            const res = await api("/api/logs");
            state.logs = res.logs || [];
        } catch (e) { return; }
        const box = $("#logsBox");
        if (!box) return;
        const atBottom = box.scrollTop + box.clientHeight >= box.scrollHeight - 20;
        box.textContent = state.logs.length ? state.logs.join("\n") : t("logsEmpty");
        if (atBottom) box.scrollTop = box.scrollHeight;
    }

    // ------------------------------------------------------------------ polling and bootstrap

    async function refreshStatus() {
        try {
            state.status = await api("/api/status");
        } catch (e) {
            renderPill();
            return;
        }
        renderAll();
    }

    function renderAll() {
        renderPill();
        renderDownload();
        if (state.view === "home") renderHome(false);
        if (state.view === "system") renderEngine();
        if (state.view === "models" && state.modelsTab === "installed" && !state.inspect && state.installed) drawInstalled();
    }

    function bindGlobal() {
        $$(".nav-btn").forEach((b) => { b.onclick = () => setView(b.dataset.view); });
        $$("#lang button").forEach((b) => {
            b.onclick = () => {
                state.lang = b.dataset.lang;
                localStorage.setItem("silksocial.lang", state.lang);
                applyStaticText();
                initHome();
                initModels();
                initSystem();
                setView(state.view);
                renderAll();
            };
        });
    }

    function start() {
        applyStaticText();
        initHome();
        initModels();
        initSystem();
        bindGlobal();
        renderPill();
        const initial = (location.hash || "").replace("#", "");
        if (initial && initial !== "home") setView(initial);
        refreshStatus();
        setInterval(refreshStatus, 2000);
        setInterval(() => { if (state.view === "system") refreshLogs(); }, 5000);
    }

    if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start);
    else start();
})();
