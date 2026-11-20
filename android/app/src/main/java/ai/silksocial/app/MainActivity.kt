package ai.silksocial.app

import ai.silksocial.app.ui.nav.AppNavHost
import ai.silksocial.app.ui.theme.SilkTheme
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf

class MainActivity : AppCompatActivity() {
    private val openTarget = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK),
        )
        super.onCreate(savedInstanceState)
        openTarget.value = intent?.getStringExtra("open")
        val container = (application as SilkSocialApp).container
        setContent {
            SilkTheme {
                AppNavHost(container, openTarget)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openTarget.value = intent.getStringExtra("open")
    }
}
