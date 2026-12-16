package com.beesonic.client

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.beesonic.client.ui.BeeSonicTheme
import com.beesonic.client.ui.C

/** A device's own settings page (a TV's, on the home network); Back goes back through it first.
 *  An activity, not a dialog: a full-screen Compose dialog runs under the navigation bar. */
class DevicePageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: return finish()
        val name = intent.getStringExtra("name").orEmpty()
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
        setContent {
            BeeSonicTheme {
                var view: WebView? = null
                BackHandler { view?.takeIf { it.canGoBack() }?.goBack() ?: finish() }
                Column(Modifier.fillMaxSize().background(C.bg).systemBarsPadding().imePadding()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(::finish) { Icon(Icons.Filled.Close, "Close", tint = C.text) }
                        Text(name, style = MaterialTheme.typography.titleMedium, color = C.text, maxLines = 1)
                    }
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true // the page saves as you change it
                                settings.domStorageEnabled = true
                                webViewClient = WebViewClient() // links stay in here
                                setBackgroundColor(android.graphics.Color.BLACK)
                                loadUrl(url)
                                view = this
                            }
                        },
                        onRelease = { it.destroy() },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }
    }

    companion object {
        fun open(context: Context, name: String, url: String) =
            context.startActivity(Intent(context, DevicePageActivity::class.java).putExtra("name", name).putExtra("url", url))
    }
}
