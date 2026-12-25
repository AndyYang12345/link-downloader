package com.videodl.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 原生宿主桥接：供 Python 侧 app.plugins.mobile_bridge.MobilePluginHost 回调。
 * 方法名保持 snake_case，与 Python 桥接协议一致（未来鸿蒙端 N-API 实现同一套方法即可无缝复用插件）。
 */
@Suppress("FunctionName")
object PluginHostBridge {
    private const val TAG = "PluginHostBridge"
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context

    @Volatile var onAddUrls: ((List<String>, Int, Boolean, String) -> Int)? = null
    @Volatile var onNotify: ((String, String) -> Unit)? = null
    @Volatile private var cachedUserAgent: String = ""

    private val pendingCaptures = ConcurrentHashMap<String, Pair<CountDownLatch, Array<String?>>>()
    private val fetchLock = Any()
    private var hiddenWeb: WebView? = null
    private var hiddenOrigin: String = ""

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun attach(ctx: Context) {
        app = ctx.applicationContext
    }

    fun updateWebViewUserAgent(ua: String) {
        if (ua.isNotBlank()) cachedUserAgent = ua
    }

    fun deliverCapture(requestId: String, payloadJson: String) {
        val entry = pendingCaptures.remove(requestId) ?: return
        entry.second[0] = payloadJson
        entry.first.countDown()
    }

    fun capture_site(pluginId: String, url: String, title: String, message: String, profile: String): String {
        val reqId = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        val box = arrayOfNulls<String>(1)
        pendingCaptures[reqId] = latch to box
        main.post {
            runCatching {
                val intent = PluginVerifyActivity.intent(app, reqId, url, title, message)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(intent)
            }.onFailure { e ->
                Log.w(TAG, "无法启动插件验证页", e)
                deliverCapture(reqId, JSONObject().put("error", "无法打开验证页面：${e.message}").toString())
            }
        }
        // 等待用户人工完成验证（最长 5 分钟）
        val finished = latch.await(5, TimeUnit.MINUTES)
        pendingCaptures.remove(reqId)
        if (!finished) {
            return JSONObject().put("cancelled", true).toString()
        }
        return box[0] ?: JSONObject().put("cancelled", true).toString()
    }

    fun web_fetch(
        pluginId: String,
        url: String,
        method: String,
        headersJson: String,
        timeoutMs: Int,
        binary: Boolean,
    ): String {
        val headers = parseHeaders(headersJson)
        val timeout = timeoutMs.coerceIn(3_000, 45_000).toLong()
        if (binary) {
            // 封面/缩略图优先走 OkHttp（携带 WebView CookieManager 里的 Cookie 与 UA），速度快且支持并发
            val okRes = fetchBinaryOkHttp(url, headers, timeout)
            if (okRes != null) return okRes
            // 如果图片域名受 Cloudflare 保护（403/503），降级走 WebView 同源 fetch
            return fetchViaWebView(url, headers, timeout, binary = true)
        }
        return fetchViaWebView(url, headers, timeout, binary = false)
    }

    private fun parseHeaders(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun fetchBinaryOkHttp(url: String, headers: Map<String, String>, timeoutMs: Long): String? {
        return runCatching {
            val cookie = CookieManager.getInstance().getCookie(url).orEmpty()
            val reqBuilder = Request.Builder().url(url)
            var hasUa = false
            var hasCookie = false
            for ((k, v) in headers) {
                if (k.equals("User-Agent", true)) hasUa = true
                if (k.equals("Cookie", true)) hasCookie = true
                reqBuilder.header(k, v)
            }
            if (!hasUa && cachedUserAgent.isNotBlank()) reqBuilder.header("User-Agent", cachedUserAgent)
            if (!hasCookie && cookie.isNotBlank()) reqBuilder.header("Cookie", cookie)
            val client = httpClient.newBuilder()
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                if (code == 403 || code == 503) return null
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                JSONObject()
                    .put("status", code)
                    .put("url", resp.request.url.toString())
                    .put("body_b64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .put("user_agent", cachedUserAgent)
                    .toString()
            }
        }.getOrNull()
    }

    /**
     * 使用隐藏系统 Chromium WebView 发起请求：共享与 PluginVerifyActivity 相同的 CookieManager 与真实浏览器 TLS/UA 指纹。
     * - 若隐藏 WebView 已停留在同一源站且不是导航加载，直接执行同源 fetch()（极快，不重建页面）；
     * - 否则导航加载该页面并等待 DOM 就绪后取回 outerHTML。
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun fetchViaWebView(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        binary: Boolean,
    ): String = synchronized(fetchLock) {
        val origin = originOf(url)
        if (origin.isNotEmpty() && origin == hiddenOrigin && hiddenWeb != null) {
            val jsResult = evalInSameOriginFetch(url, timeoutMs, binary)
            if (jsResult != null) return@synchronized jsResult
        }
        if (binary) {
            return@synchronized JSONObject().put("error", "无法获取图片资源").toString()
        }
        val latch = CountDownLatch(1)
        var resultJson = ""
        main.post {
            runCatching {
                val wv = ensureHiddenWebView()
                val ua = wv.settings.userAgentString.orEmpty()
                updateWebViewUserAgent(ua)
                var settled = false
                fun finishWithHtml(view: WebView, finalUrl: String) {
                    if (settled) return
                    settled = true
                    view.evaluateJavascript(
                        "(function(){return JSON.stringify({url:location.href,html:document.documentElement?document.documentElement.outerHTML:''});})()"
                    ) { raw ->
                        val parsed = runCatching {
                            val s = JSONTokener(raw).nextValue() as? String ?: ""
                            JSONObject(s)
                        }.getOrNull()
                        val html = parsed?.optString("html").orEmpty()
                        val u = parsed?.optString("url").orEmpty().ifBlank { finalUrl }
                        hiddenOrigin = originOf(u)
                        CookieManager.getInstance().flush()
                        resultJson = JSONObject()
                            .put("status", if (html.isNotEmpty()) 200 else 0)
                            .put("url", u)
                            .put("text", html)
                            .put("user_agent", ua)
                            .toString()
                        latch.countDown()
                    }
                }
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, finishedUrl: String?) {
                        val u = finishedUrl ?: url
                        // 给极短时间让内联 DOM 稳定，同时避免卡顿
                        main.postDelayed({ finishWithHtml(view, u) }, 220)
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: WebResourceError,
                    ) {
                        if (request.isForMainFrame && !settled) {
                            settled = true
                            resultJson = JSONObject()
                                .put("error", "页面加载失败：${error.description}")
                                .toString()
                            latch.countDown()
                        }
                    }
                }
                val extra = linkedMapOf<String, String>()
                headers["Referer"]?.let { extra["Referer"] = it }
                if (extra.isNotEmpty()) wv.loadUrl(url, extra) else wv.loadUrl(url)
            }.onFailure { e ->
                resultJson = JSONObject().put("error", "网页组件不可用：${e.message}").toString()
                latch.countDown()
            }
        }
        val ok = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        if (!ok || resultJson.isEmpty()) {
            return@synchronized JSONObject().put("error", "请求超时（${timeoutMs / 1000} 秒）").toString()
        }
        resultJson
    }

    private fun evalInSameOriginFetch(url: String, timeoutMs: Long, binary: Boolean): String? {
        val token = "vdFetch_" + UUID.randomUUID().toString().replace("-", "")
        val latch = CountDownLatch(1)
        var out: String? = null
        val quotedUrl = JSONObject.quote(url)
        val js = if (binary) {
            """
            (function(){
              window.$token = null;
              fetch($quotedUrl, {credentials:'include'}).then(async function(r){
                var buf = await r.arrayBuffer();
                var bytes = new Uint8Array(buf);
                var bin = '';
                var chunk = 0x8000;
                for (var i = 0; i < bytes.length; i += chunk) {
                  bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
                }
                window.$token = JSON.stringify({status:r.status, url:r.url, body_b64:btoa(bin)});
              }).catch(function(e){
                window.$token = JSON.stringify({error:String(e)});
              });
            })();
            """.trimIndent()
        } else {
            """
            (function(){
              window.$token = null;
              fetch($quotedUrl, {credentials:'include'}).then(async function(r){
                var txt = await r.text();
                window.$token = JSON.stringify({status:r.status, url:r.url, text:txt});
              }).catch(function(e){
                window.$token = JSON.stringify({error:String(e)});
              });
            })();
            """.trimIndent()
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        main.post {
            val wv = hiddenWeb
            if (wv == null) {
                latch.countDown()
                return@post
            }
            val ua = wv.settings.userAgentString.orEmpty()
            updateWebViewUserAgent(ua)
            wv.evaluateJavascript(js, null)
            val poll = object : Runnable {
                override fun run() {
                    if (System.currentTimeMillis() > deadline) {
                        latch.countDown()
                        return
                    }
                    wv.evaluateJavascript("window.$token") { raw ->
                        val v = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                        if (!v.isNullOrEmpty()) {
                            wv.evaluateJavascript("delete window.$token;", null)
                            val obj = runCatching { JSONObject(v) }.getOrNull()
                            if (obj != null && !obj.has("error") && obj.optInt("status", 0) in 200..399) {
                                obj.put("user_agent", ua)
                                out = obj.toString()
                            }
                            latch.countDown()
                        } else {
                            main.postDelayed(this, 120)
                        }
                    }
                }
            }
            main.postDelayed(poll, 120)
        }
        latch.await(timeoutMs + 1_000, TimeUnit.MILLISECONDS)
        return out
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureHiddenWebView(): WebView {
        hiddenWeb?.let { return it }
        val wv = WebView(app).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = false
            settings.blockNetworkImage = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        }
        hiddenWeb = wv
        return wv
    }

    private fun originOf(url: String): String = runCatching {
        val u = Uri.parse(url)
        val scheme = u.scheme?.lowercase().orEmpty()
        val host = u.host?.lowercase().orEmpty()
        if (scheme.isNotEmpty() && host.isNotEmpty()) "$scheme://$host" else ""
    }.getOrDefault("")

    fun add_urls(pluginId: String, urlsJson: String, preferHeight: Int, autoDownload: Boolean, subfolder: String): Int {
        val arr = runCatching { JSONArray(urlsJson) }.getOrDefault(JSONArray())
        val urls = buildList {
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "").trim()
                if (u.isNotEmpty()) add(u)
            }
        }
        if (urls.isEmpty()) return 0
        val effectiveSub = if (Storage.pluginDownloadTree(app, pluginId) != null) {
            val clean = Storage.safeSubfolder(subfolder).removePrefix("@app").trimStart('/')
            val segs = clean.split('/').map { it.trimStart('.') }.filter { it.isNotEmpty() }
            // 第一层通常是插件根目录名本身，已选专属目录时只保留后续收藏夹/分组名（不带点，避免系统改名）
            val group = if (segs.size >= 2) segs.drop(1).joinToString("/") else ""
            if (group.isEmpty()) "@ptree:$pluginId" else "@ptree:$pluginId/$group"
        } else {
            subfolder
        }
        val cb = onAddUrls
        return if (cb != null) cb(urls, preferHeight, autoDownload, effectiveSub) else 0
    }

    fun open_external(pluginId: String, url: String) {
        main.post {
            runCatching {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(i)
            }.onFailure { e ->
                Log.w(TAG, "无法外部打开链接", e)
                onNotify?.invoke("无法打开外部应用：${e.message}", "error")
            }
        }
    }

    fun notify(pluginId: String, text: String, kind: String) {
        main.post { onNotify?.invoke(text, kind) }
    }

    fun download_dir(): String = Storage.describe(app)

    fun proxy(): String = ""

    fun list_tasks(pluginId: String, platform: String): String {
        val want = platform.trim().lowercase()
        val arr = JSONArray()
        val snapshot = runCatching { DownloadRepo.tasks.toList() }.getOrDefault(emptyList())
        for (t in snapshot) {
            if (want.isNotEmpty() && t.platform.trim().lowercase() != want) continue
            arr.put(
                JSONObject()
                    .put("id", t.id.toString())
                    .put("title", t.title)
                    .put("platform", t.platform)
                    .put("url", t.url)
                    .put("quality", t.savedTag.ifBlank { t.tag })
                    .put("status", t.status)
                    .put("progress", t.progress.toDouble())
                    .put("speed", t.speed)
                    .put("done", t.done)
                    .put("total", t.total)
                    .put("stage", t.stage)
                    .put("error", t.error)
                    .put("saved_uri", t.savedUri?.toString().orEmpty())
                    .put("saved_where", t.savedWhere)
                    .put("subfolder", t.subfolder)
            )
        }
        return arr.toString()
    }

    fun task_action(pluginId: String, taskId: String, action: String): Boolean {
        val idLong = taskId.trim().toLongOrNull() ?: return false
        val target = runCatching { DownloadRepo.tasks.firstOrNull { it.id == idLong } }.getOrNull() ?: return false
        val act = action.trim().lowercase()
        val ok = when (act) {
            "pause", "resume", "retry", "cancel", "remove" -> true
            else -> false
        }
        if (!ok) return false
        main.post {
            runCatching {
                when (act) {
                    "pause" -> DownloadRepo.pause(target)
                    "resume" -> DownloadRepo.resume(target, byUser = true)
                    "retry" -> DownloadRepo.retry(target)
                    "cancel" -> DownloadRepo.cancel(target)
                    "remove" -> {
                        if (target.active) DownloadRepo.cancel(target)
                        DownloadRepo.remove(target)
                    }
                }
            }
        }
        return true
    }

    fun check_files(pluginId: String, urisJson: String): String {
        val arr = runCatching { JSONArray(urisJson) }.getOrDefault(JSONArray())
        val out = JSONObject()
        for (i in 0 until arr.length()) {
            val u = arr.optString(i, "").trim()
            if (u.isNotEmpty()) out.put(u, Storage.uriExists(app, u))
        }
        return out.toString()
    }

    fun delete_file(pluginId: String, uri: String): Boolean = Storage.deleteSaved(app, uri)

    fun open_local(pluginId: String, uri: String, mime: String): Boolean {
        var result = false
        val latch = CountDownLatch(1)
        main.post {
            result = Storage.openExternal(app, uri, mime)
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS)
        return result
    }

    fun ensure_nomedia(pluginId: String, subfolder: String, hide: Boolean): String {
        val (ok, mode, msg) = Storage.ensureSubfolderNomedia(app, subfolder, hide)
        return JSONObject()
            .put("ok", ok)
            .put("mode", mode)
            .put("message", msg)
            .toString()
    }

    fun local_groups(pluginId: String, rootSubfolder: String): String =
        Storage.listLocalGroups(app, rootSubfolder).toString()

    fun manage_local_group(
        pluginId: String,
        rootSubfolder: String,
        action: String,
        name: String,
        newName: String,
        deleteFiles: Boolean,
    ): String = Storage.manageLocalGroup(app, rootSubfolder, action, name, newName, deleteFiles).toString()

    fun move_local_file(pluginId: String, uri: String, targetSubfolder: String): String =
        Storage.moveLocalFile(app, uri, targetSubfolder).toString()

    fun export_local_file(pluginId: String, uri: String, displayName: String): String =
        Storage.exportLocalFile(app, uri, displayName).toString()

    fun scan_local_videos(pluginId: String, subfoldersJson: String): String =
        Storage.scanLocalVideos(app, pluginId, subfoldersJson).toString()
}
