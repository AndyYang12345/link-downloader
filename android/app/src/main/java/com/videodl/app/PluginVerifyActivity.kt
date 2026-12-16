package com.videodl.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

/**
 * 通用插件站点验证页：通过系统 Chromium WebView 打开目标页面，让用户手动完成人机验证或登录，
 * 完成后提取当前站点的 Cookie 与真实 User-Agent，回传给 PluginHostBridge（不写死任何具体站点）。
 */
class PluginVerifyActivity : ComponentActivity() {
    companion object {
        fun intent(
            ctx: Context,
            requestId: String,
            url: String,
            title: String,
            message: String,
        ): Intent = Intent(ctx, PluginVerifyActivity::class.java)
            .putExtra("request_id", requestId)
            .putExtra("url", url)
            .putExtra("title", title)
            .putExtra("message", message)
    }

    private var requestId = ""
    private var targetUrl = ""
    private var delivered = false
    private var web: WebView? = null
    private var canGoBack by mutableStateOf(false)
    private var loadProgress by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = intent.getStringExtra("request_id").orEmpty()
        targetUrl = intent.getStringExtra("url").orEmpty()
        val pageTitle = intent.getStringExtra("title").orEmpty().ifBlank { "站点验证" }
        val hintMessage = intent.getStringExtra("message").orEmpty()
            .ifBlank { "请等待页面完成验证并正常显示内容后，点击右上角「完成」。" }

        if (requestId.isEmpty() || targetUrl.isEmpty()) {
            finish()
            return
        }

        CookieManager.getInstance().setAcceptCookie(true)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val mode = prefs.getString("theme", "system") ?: "system"
        setContent {
            val dark = isDarkMode(mode)
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            VdTheme(mode, prefs.getBoolean("dark_oled", false)) {
                Column(Modifier.fillMaxSize().background(P.bg).systemBarsPadding()) {
                    TopBar(pageTitle, { cancelAndFinish() }) {
                        Row {
                            TextButton(onClick = { web?.reload() }) {
                                Text("刷新", color = P.text3, fontSize = 14.sp)
                            }
                            TextButton(onClick = { completeAndFinish() }) {
                                Text("完成", color = P.accent, fontSize = 15.sp)
                            }
                        }
                    }
                    if (loadProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { loadProgress / 100f },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = P.brand,
                            trackColor = P.border,
                        )
                    }
                    Text(
                        hintMessage,
                        fontSize = 12.sp,
                        color = P.text3,
                        modifier = Modifier.padding(16.dp, 6.dp, 16.dp, 8.dp),
                    )
                    Box(Modifier.fillMaxSize()) {
                        VerifyWebView()
                    }
                    BackHandler(enabled = canGoBack) {
                        web?.goBack()
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun VerifyWebView() {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    fillParent()
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.setSupportMultipleWindows(false)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : InAppClient() {
                        override fun onPageFinished(view: WebView, url: String?) {
                            canGoBack = view.canGoBack()
                            CookieManager.getInstance().flush()
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            loadProgress = newProgress
                        }
                    }
                    web = this
                    loadUrl(targetUrl)
                }
            },
        )
    }

    private fun completeAndFinish() {
        if (delivered) return
        delivered = true
        val cm = CookieManager.getInstance()
        cm.flush()
        val currentUrl = web?.url?.takeIf { it.startsWith("http") } ?: targetUrl
        val ua = web?.settings?.userAgentString.orEmpty()
        val urls = linkedSetOf(targetUrl, currentUrl)
        val parsedHost = runCatching { Uri.parse(targetUrl).host.orEmpty() }.getOrDefault("")
        if (parsedHost.isNotEmpty()) {
            urls.add("https://$parsedHost/")
            val parts = parsedHost.split('.')
            if (parts.size >= 2) {
                urls.add("https://${parts.takeLast(2).joinToString(".")}/")
            }
        }
        val cookieMap = linkedMapOf<String, String>()
        for (u in urls) {
            val raw = cm.getCookie(u).orEmpty()
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty()) cookieMap[k] = v
            }
        }
        val cookiesArr = JSONArray()
        val domain = if (parsedHost.isNotEmpty()) ".$parsedHost" else ""
        for ((k, v) in cookieMap) {
            cookiesArr.put(
                JSONObject()
                    .put("name", k)
                    .put("value", v)
                    .put("domain", domain)
                    .put("path", "/")
                    .put("secure", targetUrl.startsWith("https://", ignoreCase = true))
                    .put("httpOnly", false),
            )
        }
        val payload = JSONObject()
            .put("cancelled", false)
            .put("cookies", cookiesArr)
            .put("user_agent", ua)
            .put("browser", "AndroidWebView")
            .put("captured_at", System.currentTimeMillis() / 1000.0)
        PluginHostBridge.updateWebViewUserAgent(ua)
        PluginHostBridge.deliverCapture(requestId, payload.toString())
        finish()
    }

    private fun cancelAndFinish() {
        if (!delivered) {
            delivered = true
            PluginHostBridge.deliverCapture(requestId, JSONObject().put("cancelled", true).toString())
        }
        finish()
    }

    override fun onDestroy() {
        if (!delivered) {
            delivered = true
            PluginHostBridge.deliverCapture(requestId, JSONObject().put("cancelled", true).toString())
        }
        web?.run {
            stopLoading()
            destroy()
        }
        web = null
        super.onDestroy()
    }
}
