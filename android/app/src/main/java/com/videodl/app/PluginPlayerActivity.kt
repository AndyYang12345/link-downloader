package com.videodl.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

data class PluginStreamItem(
    val label: String,
    val height: Int,
    val url: String,
    val headers: Map<String, String>,
    val isLocal: Boolean = false,
)

data class PluginQueueEntry(
    val id: String,
    val title: String,
    val cover: String,
    val watchUrl: String,
    val localUri: String = "",
    val quality: String = "",
    val resumePos: Double = 0.0,
)

/**
 * 通用插件内置视频播放器（Media3 ExoPlayer：支持本地 content:///file:// 离线直播与 OkHttp 在线播放）：
 * - 手动起播居中播放三角，单击显示/隐藏控制栏（未起播时单击直接开播），双击左侧 -10s / 右侧 +10s / 中间切换横竖屏全屏；
 * - 长按 2.0x 临时倍速，左右横滑拖进度，左半屏上下滑调亮度，右半屏上下滑调音量；
 * - 支持锁屏防误触、队列抽屉切集、本地离线队列免网连播、清晰度与倍速切换及外部播放器打开。
 */
@OptIn(UnstableApi::class)
class PluginPlayerActivity : ComponentActivity() {
    companion object {
        fun intent(
            ctx: Context,
            pluginId: String,
            sourceKey: String,
            mediaId: String,
            title: String,
            cover: String,
            watchUrl: String,
            streamsJson: String,
            resumePos: Double = 0.0,
            queueJson: String = "[]",
            queueIndex: Int = 0,
            queueMode: String = "sequential",
            autoPlay: Boolean = true,
        ): Intent = Intent(ctx, PluginPlayerActivity::class.java)
            .putExtra("plugin_id", pluginId)
            .putExtra("source_key", sourceKey)
            .putExtra("media_id", mediaId)
            .putExtra("title", title)
            .putExtra("cover", cover)
            .putExtra("watch_url", watchUrl)
            .putExtra("streams_json", streamsJson)
            .putExtra("resume_pos", resumePos)
            .putExtra("queue_json", queueJson)
            .putExtra("queue_index", queueIndex)
            .putExtra("queue_mode", queueMode)
            .putExtra("auto_play", autoPlay)
    }

    private var pluginId = ""
    private var sourceKey = ""
    private var exoPlayer: ExoPlayer? = null
    private var currentMediaId = ""
    private var currentTitle = ""
    private var currentCover = ""
    private var currentWatchUrl = ""

    private val okHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        pluginId = intent.getStringExtra("plugin_id").orEmpty()
        sourceKey = intent.getStringExtra("source_key").orEmpty()
        currentMediaId = intent.getStringExtra("media_id").orEmpty()
        currentTitle = intent.getStringExtra("title").orEmpty()
        currentCover = intent.getStringExtra("cover").orEmpty()
        currentWatchUrl = intent.getStringExtra("watch_url").orEmpty()
        val initialStreams = parseStreams(intent.getStringExtra("streams_json").orEmpty())
        val initialResume = intent.getDoubleExtra("resume_pos", 0.0)
        val initialQueue = parseQueue(intent.getStringExtra("queue_json").orEmpty())
        val initialQueueIdx = intent.getIntExtra("queue_index", 0)
        val initialQueueMode = intent.getStringExtra("queue_mode").orEmpty().ifBlank { "sequential" }
        val initialAutoPlay = intent.getBooleanExtra("auto_play", true)

        setContent {
            PlayerScreen(
                initialId = currentMediaId,
                initialTitle = currentTitle,
                initialCover = currentCover,
                initialWatchUrl = currentWatchUrl,
                initialStreams = initialStreams,
                initialResume = initialResume,
                initialQueue = initialQueue,
                initialQueueIdx = initialQueueIdx,
                initialQueueMode = initialQueueMode,
                initialAutoPlay = initialAutoPlay,
            )
        }
    }

    private fun isLocalUrl(u: String): Boolean {
        val low = u.trim().lowercase()
        return low.startsWith("content://") || low.startsWith("file://") || low.startsWith("/")
    }

    private fun parseStreams(raw: String): List<PluginStreamItem> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url").trim()
                if (u.isEmpty()) continue
                val local = o.optBoolean("is_local", false) || isLocalUrl(u)
                val hdrs = linkedMapOf<String, String>()
                if (!local) {
                    o.optJSONObject("headers")?.let { hObj ->
                        val ks = hObj.keys()
                        while (ks.hasNext()) {
                            val k = ks.next()
                            val v = hObj.optString(k, "")
                            if (k.isNotBlank() && v.isNotBlank()) hdrs[k] = v
                        }
                    }
                }
                add(
                    PluginStreamItem(
                        label = o.optString("label").ifBlank { if (local) "本地离线" else "${o.optInt("height", 0)}p" },
                        height = o.optInt("height", 0),
                        url = u,
                        headers = hdrs,
                        isLocal = local,
                    )
                )
            }
        }
    }

    private fun parseQueue(raw: String): List<PluginQueueEntry> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                add(
                    PluginQueueEntry(
                        id = id,
                        title = o.optString("title"),
                        cover = o.optString("cover"),
                        watchUrl = o.optString("watch_url"),
                        localUri = o.optString("local_uri"),
                        quality = o.optString("quality"),
                        resumePos = o.optDouble("resume_pos", 0.0),
                    )
                )
            }
        }
    }

    private fun buildMediaSourceFactory(stream: PluginStreamItem): DefaultMediaSourceFactory {
        if (stream.isLocal) {
            return DefaultMediaSourceFactory(this)
        }
        val hdrs = LinkedHashMap(stream.headers)
        if (hdrs.keys.none { it.equals("Cookie", true) }) {
            val cmCookie = CookieManager.getInstance().getCookie(stream.url).orEmpty()
            if (cmCookie.isNotBlank()) hdrs["Cookie"] = cmCookie
        }
        val dsFactory = OkHttpDataSource.Factory(okHttp).apply {
            if (hdrs.isNotEmpty()) setDefaultRequestProperties(hdrs)
        }
        return DefaultMediaSourceFactory(this).setDataSourceFactory(dsFactory)
    }

    private fun toPlayableUri(url: String): Uri =
        if (url.startsWith("/")) Uri.fromFile(File(url)) else Uri.parse(url)

    private fun openExternalStream(stream: PluginStreamItem) {
        if (stream.isLocal) {
            Storage.openExternal(this, stream.url, "video/*")
        } else {
            PluginHostBridge.open_external(pluginId, stream.url)
        }
    }

    private fun saveProgressAsync(posSec: Double, durSec: Double) {
        if (pluginId.isEmpty() || sourceKey.isEmpty() || currentMediaId.isEmpty()) return
        if (posSec < 1.0) return
        Thread {
            runCatching {
                PyBridge.pluginsMediaCall(
                    pluginId,
                    sourceKey,
                    "library_action",
                    JSONObject()
                        .put("action", "history_record")
                        .put(
                            "payload",
                            JSONObject()
                                .put("id", currentMediaId)
                                .put("title", currentTitle)
                                .put("cover", currentCover)
                                .put("watch_url", currentWatchUrl)
                                .put("position", posSec)
                                .put("duration", durSec),
                        ),
                )
            }
        }.start()
    }

    private fun applyFullscreen(landscape: Boolean) {
        requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (landscape) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    @Composable
    private fun PlayerScreen(
        initialId: String,
        initialTitle: String,
        initialCover: String,
        initialWatchUrl: String,
        initialStreams: List<PluginStreamItem>,
        initialResume: Double,
        initialQueue: List<PluginQueueEntry>,
        initialQueueIdx: Int,
        initialQueueMode: String,
        initialAutoPlay: Boolean,
    ) {
        val scope = rememberCoroutineScope()
        var mediaId by remember { mutableStateOf(initialId) }
        var title by remember { mutableStateOf(initialTitle) }
        var cover by remember { mutableStateOf(initialCover) }
        var watchUrl by remember { mutableStateOf(initialWatchUrl) }
        var streams by remember { mutableStateOf(initialStreams) }
        var streamIndex by remember { mutableIntStateOf(0) }
        var queue by remember { mutableStateOf(initialQueue) }
        var queueIndex by remember { mutableIntStateOf(initialQueueIdx) }
        var queueMode by remember { mutableStateOf(initialQueueMode) }

        var started by remember { mutableStateOf(initialAutoPlay) }
        var playing by remember { mutableStateOf(false) }
        var buffering by remember { mutableStateOf(false) }
        var errorMsg by remember { mutableStateOf("") }
        var showControls by remember { mutableStateOf(true) }
        var isLandscape by remember { mutableStateOf(false) }
        var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
        var speed by remember { mutableFloatStateOf(1.0f) }
        var posMs by remember { mutableLongStateOf((initialResume * 1000).toLong().coerceAtLeast(0L)) }
        var durMs by remember { mutableLongStateOf(0L) }
        var seeking by remember { mutableStateOf(false) }
        var seekDraft by remember { mutableFloatStateOf(0f) }
        var showQualityMenu by remember { mutableStateOf(false) }
        var showSpeedMenu by remember { mutableStateOf(false) }
        var showQueueDrawer by remember { mutableStateOf(false) }
        var locked by remember { mutableStateOf(false) }
        var boostActive by remember { mutableStateOf(false) }
        var hudText by remember { mutableStateOf("") }
        var hudRatio by remember { mutableFloatStateOf(-1f) }
        var hudSeq by remember { mutableIntStateOf(0) }
        var resumeBannerMs by remember { mutableLongStateOf(if (initialResume >= 3.0) (initialResume * 1000).toLong() else 0L) }
        var boxSize by remember { mutableStateOf(IntSize.Zero) }
        val audioMgr = remember { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

        fun flashHud(text: String, ratio: Float = -1f) {
            hudText = text
            hudRatio = ratio
            hudSeq++
        }

        val player = remember {
            val attrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            ExoPlayer.Builder(this@PluginPlayerActivity)
                .setAudioAttributes(attrs, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .also { exoPlayer = it }
        }

        fun loadStream(stream: PluginStreamItem, startMs: Long, autoPlay: Boolean) {
            errorMsg = ""
            val factory = buildMediaSourceFactory(stream)
            val mediaSource = factory.createMediaSource(MediaItem.fromUri(toPlayableUri(stream.url)))
            player.setMediaSource(mediaSource, startMs.coerceAtLeast(0L))
            player.playbackParameters = PlaybackParameters(speed)
            player.playWhenReady = autoPlay
            player.prepare()
            if (autoPlay) started = true
        }

        fun loadQueueItem(newIdx: Int) {
            if (queue.isEmpty()) return
            val safeIdx = ((newIdx % queue.size) + queue.size) % queue.size
            val entry = queue[safeIdx]
            queueIndex = safeIdx
            showQueueDrawer = false
            errorMsg = ""
            // 若该队列项已有本地文件且可读，直接离线起播（无需联网或 Cloudflare 验证）
            if (entry.localUri.isNotEmpty() && Storage.uriExists(this@PluginPlayerActivity, entry.localUri)) {
                val label = if (entry.quality.isNotBlank()) "本地离线 (${entry.quality})" else "本地离线"
                val localStream = PluginStreamItem(label, 9999, entry.localUri, emptyMap(), isLocal = true)
                mediaId = entry.id
                title = entry.title
                cover = entry.cover
                watchUrl = entry.watchUrl
                currentMediaId = mediaId
                currentTitle = title
                currentCover = cover
                currentWatchUrl = watchUrl
                streams = listOf(localStream)
                streamIndex = 0
                val startMs = if (entry.resumePos >= 3.0) (entry.resumePos * 1000).toLong() else 0L
                posMs = startMs
                resumeBannerMs = startMs
                loadStream(localStream, startMs, autoPlay = true)
                return
            }
            buffering = true
            scope.launch(Dispatchers.IO) {
                val res = runCatching {
                    PyBridge.pluginsMediaCall(
                        pluginId,
                        sourceKey,
                        "detail",
                        JSONObject().put("media_id", entry.id),
                    )
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    buffering = false
                    if (res == null || !res.optBoolean("ok")) {
                        errorMsg = res?.optString("error").orEmpty().ifBlank { "加载下一集失败" }
                        return@withContext
                    }
                    val d = res.optJSONObject("data") ?: return@withContext
                    val newStreams = parseStreams(d.optJSONArray("streams")?.toString().orEmpty())
                    if (newStreams.isEmpty()) {
                        errorMsg = "该视频没有可播放源"
                        return@withContext
                    }
                    mediaId = d.optString("id").ifBlank { entry.id }
                    title = d.optString("title").ifBlank { entry.title }
                    cover = d.optString("cover").ifBlank { entry.cover }
                    watchUrl = d.optString("watch_url").ifBlank { entry.watchUrl }
                    currentMediaId = mediaId
                    currentTitle = title
                    currentCover = cover
                    currentWatchUrl = watchUrl
                    streams = newStreams
                    streamIndex = 0
                    val resume = d.optDouble("resume_pos", 0.0)
                    posMs = (resume * 1000).toLong().coerceAtLeast(0L)
                    loadStream(newStreams[0], posMs, autoPlay = true)
                }
            }
        }

        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playing = isPlaying
                    if (isPlaying) started = true
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_ENDED) {
                        saveProgressAsync(0.0, (player.duration.coerceAtLeast(0L)) / 1000.0)
                        if (queue.size > 1) {
                            val nextIdx = if (queueMode == "shuffle") {
                                (queue.indices - queueIndex).randomOrNull() ?: ((queueIndex + 1) % queue.size)
                            } else {
                                queueIndex + 1
                            }
                            if (queueMode == "shuffle" || nextIdx < queue.size) {
                                loadQueueItem(nextIdx)
                            }
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    errorMsg = "播放失败：${error.errorCodeName}"
                    buffering = false
                }
            }
            player.addListener(listener)
            if (streams.isNotEmpty()) {
                loadStream(streams[0], posMs, autoPlay = initialAutoPlay)
            }
            onDispose {
                saveProgressAsync(
                    player.currentPosition.coerceAtLeast(0L) / 1000.0,
                    player.duration.coerceAtLeast(0L) / 1000.0,
                )
                player.removeListener(listener)
                player.release()
                exoPlayer = null
            }
        }

        // 定期刷新进度条并保存观看进度
        LaunchedEffect(player) {
            var tick = 0
            while (true) {
                delay(500)
                if (!seeking) {
                    posMs = player.currentPosition.coerceAtLeast(0L)
                    durMs = player.duration.coerceAtLeast(0L)
                }
                tick++
                if (tick % 16 == 0 && player.isPlaying) {
                    saveProgressAsync(posMs / 1000.0, durMs / 1000.0)
                }
            }
        }

        // 播放中自动隐藏控制层
        LaunchedEffect(showControls, playing, showQualityMenu, showSpeedMenu, showQueueDrawer, locked) {
            if (showControls && playing && !showQualityMenu && !showSpeedMenu && !showQueueDrawer) {
                delay(if (locked) 2000 else 3500)
                showControls = false
            }
        }

        // 手势提示自动消失
        LaunchedEffect(hudSeq) {
            if (hudText.isNotEmpty()) {
                delay(1200)
                hudText = ""
                hudRatio = -1f
            }
        }

        // 续播提示 5 秒后自动收起
        LaunchedEffect(resumeBannerMs) {
            if (resumeBannerMs > 0L) {
                delay(5000)
                resumeBannerMs = 0L
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { boxSize = it }
                .pointerInput(locked) {
                    detectTapGestures(
                        onPress = {
                            tryAwaitRelease()
                            if (boostActive) {
                                boostActive = false
                                player.playbackParameters = PlaybackParameters(speed)
                            }
                        },
                        onLongPress = {
                            if (!locked && player.isPlaying) {
                                boostActive = true
                                player.playbackParameters = PlaybackParameters(2.0f)
                            }
                        },
                        onTap = {
                            if (locked) {
                                showControls = !showControls
                            } else if (!started) {
                                player.playWhenReady = true
                                player.play()
                                started = true
                                showControls = true
                            } else if (showQueueDrawer) {
                                showQueueDrawer = false
                            } else {
                                showControls = !showControls
                            }
                        },
                        onDoubleTap = { offset ->
                            if (locked) return@detectTapGestures
                            val w = boxSize.width.coerceAtLeast(1).toFloat()
                            val safeDur = player.duration.coerceAtLeast(1L)
                            when {
                                offset.x < w * 0.30f -> {
                                    val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                    player.seekTo(target)
                                    posMs = target
                                    val ratio = if (safeDur > 1L) (target.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) else -1f
                                    flashHud("⏪ 快退 10 秒 · ${fmtClock(target)}", ratio)
                                }
                                offset.x > w * 0.70f -> {
                                    val target = (player.currentPosition + 10_000L).coerceAtMost(safeDur)
                                    player.seekTo(target)
                                    posMs = target
                                    val ratio = if (safeDur > 1L) (target.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) else -1f
                                    flashHud("⏩ 快进 10 秒 · ${fmtClock(target)}", ratio)
                                }
                                else -> {
                                    if (player.isPlaying) {
                                        player.pause()
                                        showControls = true
                                        flashHud("已暂停")
                                    } else {
                                        player.playWhenReady = true
                                        player.play()
                                        started = true
                                        flashHud("继续播放")
                                    }
                                }
                            }
                        },
                    )
                }
                .pointerInput(locked) {
                    if (locked) return@pointerInput
                    var mode = "" // seek / brightness / volume
                    var startX = 0f
                    var accumX = 0f
                    var accumY = 0f
                    var startPos = 0L
                    var startBright = 0.5f
                    var startVol = 0f
                    var pendingSeek = -1L
                    detectDragGestures(
                        onDragStart = { offset ->
                            mode = ""
                            startX = offset.x
                            accumX = 0f
                            accumY = 0f
                            startPos = player.currentPosition.coerceAtLeast(0L)
                            val curBright = window.attributes.screenBrightness
                            startBright = if (curBright in 0f..1f) curBright else 0.5f
                            val maxVol = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            startVol = audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
                            pendingSeek = -1L
                        },
                        onDragEnd = {
                            if (mode == "seek" && pendingSeek >= 0L) {
                                player.seekTo(pendingSeek)
                                posMs = pendingSeek
                            }
                            seeking = false
                            mode = ""
                        },
                        onDragCancel = {
                            seeking = false
                            mode = ""
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accumX += dragAmount.x
                            accumY += dragAmount.y
                            val w = boxSize.width.coerceAtLeast(1).toFloat()
                            val h = boxSize.height.coerceAtLeast(1).toFloat()
                            if (mode.isEmpty()) {
                                if (abs(accumX) < 18f && abs(accumY) < 18f) return@detectDragGestures
                                mode = when {
                                    abs(accumX) > abs(accumY) -> "seek"
                                    startX < w * 0.5f -> "brightness"
                                    else -> "volume"
                                }
                            }
                            when (mode) {
                                "seek" -> {
                                    val dur = player.duration.coerceAtLeast(0L)
                                    if (dur > 0L) {
                                        val deltaMs = ((accumX / w) * 90_000f).toLong()
                                        val target = (startPos + deltaMs).coerceIn(0L, dur)
                                        pendingSeek = target
                                        seeking = true
                                        seekDraft = (target.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                                        val sign = if (deltaMs >= 0) "+" else "-"
                                        flashHud("${fmtClock(target)} / ${fmtClock(dur)} ($sign${fmtClock(abs(deltaMs))})", seekDraft)
                                    }
                                }
                                "brightness" -> {
                                    val nb = (startBright - accumY / (h * 0.75f)).coerceIn(0.05f, 1.0f)
                                    val lp = window.attributes
                                    lp.screenBrightness = nb
                                    window.attributes = lp
                                    flashHud("亮度 ${(nb * 100f).roundToInt()}%", nb)
                                }
                                "volume" -> {
                                    val maxVol = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                    val nv = (startVol - accumY / (h * 0.75f)).coerceIn(0f, 1f)
                                    audioMgr.setStreamVolume(AudioManager.STREAM_MUSIC, (nv * maxVol).roundToInt(), 0)
                                    flashHud("音量 ${(nv * 100f).roundToInt()}%", nv)
                                }
                            }
                        },
                    )
                },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                        useController = false
                        this.resizeMode = resizeMode
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                update = { view ->
                    if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
                },
            )

            // 居中播放控制群（暂停时或显示控制层时出现：-10s / 播放暂停 / +10s）
            if (!locked && (showControls || !started || !playing) && !buffering && errorMsg.isEmpty() && hudText.isEmpty()) {
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(26.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.48f))
                            .clickable {
                                val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                player.seekTo(target)
                                posMs = target
                                flashHud("⏪ -10s")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("-10s", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(
                        Modifier
                            .size(66.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f))
                            .clickable {
                                if (player.isPlaying) {
                                    player.pause()
                                } else {
                                    player.playWhenReady = true
                                    player.play()
                                    started = true
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        LIcon(if (playing) LineIcons.Pause else LineIcons.Play, Color.White, 32.dp)
                    }
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.48f))
                            .clickable {
                                val safeDur = player.duration.coerceAtLeast(1L)
                                val target = (player.currentPosition + 10_000L).coerceAtMost(safeDur)
                                player.seekTo(target)
                                posMs = target
                                flashHud("⏩ +10s")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+10s", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (buffering) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color.White,
                )
            }

            // 长按 2.0x 倍速浮标
            if (boostActive) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .systemBarsPadding()
                        .padding(top = 56.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("▶▶ 2.0x 倍速播放中", color = Color(0xFFFCA5A5), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }

            // 手势反馈中心浮窗（快进退 / 亮度 / 音量，带可视化进度条）
            if (hudText.isNotEmpty()) {
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.78f))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(hudText, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    if (hudRatio >= 0f) {
                        Spacer(Modifier.height(8.dp))
                        Box(
                            Modifier
                                .width(140.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.25f)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(hudRatio.coerceIn(0f, 1f))
                                    .clip(CircleShape)
                                    .background(Color(0xFFD97757)),
                            )
                        }
                    }
                }
            }

            // 续播提示浮条（可一键重头播放）
            if (resumeBannerMs > 0L && !locked) {
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .systemBarsPadding()
                        .padding(start = 14.dp, bottom = 104.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.Black.copy(alpha = 0.78f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("已续播至 ${fmtClock(resumeBannerMs)}", color = Color.White, fontSize = 12.sp)
                    Text(
                        "从头播放",
                        color = Color(0xFFFCA5A5),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            player.seekTo(0L)
                            posMs = 0L
                            resumeBannerMs = 0L
                            flashHud("已从头播放")
                        },
                    )
                }
            }

            if (errorMsg.isNotEmpty()) {
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.78f))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(errorMsg, color = Color.White, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "重试",
                            color = Color(0xFF93C5FD),
                            fontSize = 14.sp,
                            modifier = Modifier.clickable {
                                streams.getOrNull(streamIndex)?.let { loadStream(it, posMs, true) }
                            },
                        )
                        Text(
                            "外部播放",
                            color = Color(0xFFFCA5A5),
                            fontSize = 14.sp,
                            modifier = Modifier.clickable {
                                streams.getOrNull(streamIndex)?.let(::openExternalStream)
                            },
                        )
                    }
                }
            }

            // 锁屏模式下仅显示左侧解锁按钮
            if (locked && showControls) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .systemBarsPadding()
                        .padding(start = 16.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .clickable {
                            locked = false
                            showControls = true
                            flashHud("已解锁触控")
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("已锁屏 · 点击解锁", color = Color.White, fontSize = 13.sp)
                }
            }

            if (!locked && (showControls || !started)) {
                val activeStream = streams.getOrNull(streamIndex)
                // 顶部栏
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.52f))
                        .systemBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundIcon(LineIcons.ArrowLeft, onClick = { finish() }, tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (activeStream?.isLocal == true) {
                                Text(
                                    "本地离线",
                                    color = Color(0xFF86EFAC),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xFF14532D).copy(alpha = 0.85f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                title.ifBlank { "视频播放" },
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (queue.size > 1) {
                            Text(
                                "队列 ${queueIndex + 1}/${queue.size} · ${if (queueMode == "shuffle") "随机" else "顺序"}（点击选集）",
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { showQueueDrawer = true },
                            )
                        }
                    }
                    Text(
                        "锁屏",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable {
                                locked = true
                                showControls = true
                                flashHud("已锁屏")
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    RoundIcon(
                        LineIcons.External,
                        onClick = { activeStream?.let(::openExternalStream) },
                        tint = Color.White,
                    )
                }

                // 底部控制条
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .systemBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    val safeDur = durMs.coerceAtLeast(1L)
                    val sliderVal = if (seeking) seekDraft else (posMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(fmtClock(if (seeking) (seekDraft * safeDur).toLong() else posMs), color = Color.White, fontSize = 12.sp)
                        Slider(
                            value = sliderVal,
                            onValueChange = {
                                seeking = true
                                seekDraft = it
                            },
                            onValueChangeFinished = {
                                val target = (seekDraft * safeDur).toLong()
                                player.seekTo(target)
                                posMs = target
                                seeking = false
                            },
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color(0xFFD97757),
                                inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                            ),
                        )
                        Text(fmtClock(durMs), color = Color.White, fontSize = 12.sp)
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            RoundIcon(
                                if (playing) LineIcons.Pause else LineIcons.Play,
                                onClick = {
                                    if (player.isPlaying) player.pause() else {
                                        player.playWhenReady = true
                                        player.play()
                                        started = true
                                    }
                                },
                                tint = Color.White,
                            )
                            if (queue.size > 1) {
                                Text(
                                    "上一集",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            loadQueueItem((queueIndex - 1 + queue.size) % queue.size)
                                        }
                                        .padding(horizontal = 7.dp, vertical = 6.dp),
                                )
                                Text(
                                    "下一集",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            val nextIdx = if (queueMode == "shuffle") {
                                                (queue.indices - queueIndex).randomOrNull() ?: ((queueIndex + 1) % queue.size)
                                            } else {
                                                (queueIndex + 1) % queue.size
                                            }
                                            loadQueueItem(nextIdx)
                                        }
                                        .padding(horizontal = 7.dp, vertical = 6.dp),
                                )
                                Text(
                                    "选集",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { showQueueDrawer = true }
                                        .padding(horizontal = 7.dp, vertical = 6.dp),
                                )
                                Text(
                                    if (queueMode == "shuffle") "随机" else "顺序",
                                    color = if (queueMode == "shuffle") Color(0xFFFCA5A5) else Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            queueMode = if (queueMode == "shuffle") "sequential" else "shuffle"
                                            flashHud(if (queueMode == "shuffle") "已切换为随机连播" else "已切换为顺序连播")
                                        }
                                        .padding(horizontal = 7.dp, vertical = 6.dp),
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val resizeLabel = when (resizeMode) {
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "铺满"
                                AspectRatioFrameLayout.RESIZE_MODE_FILL -> "拉伸"
                                else -> "适应"
                            }
                            Text(
                                resizeLabel,
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.16f))
                                    .clickable {
                                        resizeMode = when (resizeMode) {
                                            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        }
                                        val nextLbl = when (resizeMode) {
                                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "画面：铺满裁剪"
                                            AspectRatioFrameLayout.RESIZE_MODE_FILL -> "画面：全屏拉伸"
                                            else -> "画面：原始适应"
                                        }
                                        flashHud(nextLbl)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                            Box {
                                Text(
                                    "${speed}x",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.16f))
                                        .clickable { showSpeedMenu = true }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                )
                                DropdownMenu(showSpeedMenu, { showSpeedMenu = false }) {
                                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f).forEach { sp ->
                                        DropdownMenuItem(
                                            text = { Text("${sp}x") },
                                            onClick = {
                                                speed = sp
                                                player.playbackParameters = PlaybackParameters(sp)
                                                showSpeedMenu = false
                                            },
                                        )
                                    }
                                }
                            }

                            if (streams.size > 1) {
                                Box {
                                    Text(
                                        streams.getOrNull(streamIndex)?.label ?: "画质",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color.White.copy(alpha = 0.16f))
                                            .clickable { showQualityMenu = true }
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                    )
                                    DropdownMenu(showQualityMenu, { showQualityMenu = false }) {
                                        streams.forEachIndexed { i, st ->
                                            DropdownMenuItem(
                                                text = { Text(st.label + if (i == streamIndex) " ✓" else "") },
                                                onClick = {
                                                    showQualityMenu = false
                                                    if (i != streamIndex) {
                                                        val cur = player.currentPosition.coerceAtLeast(0L)
                                                        val wasPlaying = player.isPlaying
                                                        streamIndex = i
                                                        loadStream(st, cur, wasPlaying)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            RoundIcon(
                                LineIcons.Rotate,
                                onClick = {
                                    isLandscape = !isLandscape
                                    applyFullscreen(isLandscape)
                                },
                                tint = Color.White,
                            )
                        }
                    }
                }
            }

            // 播放队列选集侧栏
            if (showQueueDrawer && queue.isNotEmpty()) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(290.dp)
                        .background(Color(0xE6141414))
                        .systemBarsPadding()
                        .padding(14.dp),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("播放队列（${queue.size}）", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "关闭",
                                color = Color(0xFF93C5FD),
                                fontSize = 13.sp,
                                modifier = Modifier.clickable { showQueueDrawer = false },
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            itemsIndexed(queue) { idx, item ->
                                val active = idx == queueIndex
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) Color(0x44D97757) else Color.White.copy(alpha = 0.06f))
                                        .clickable { loadQueueItem(idx) }
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "${idx + 1}",
                                        color = if (active) Color(0xFFFCA5A5) else Color.White.copy(alpha = 0.6f),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.title.ifBlank { item.id },
                                            color = if (active) Color(0xFFFCA5A5) else Color.White,
                                            fontSize = 13.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (item.localUri.isNotEmpty()) {
                                            Text("本地离线", color = Color(0xFF86EFAC), fontSize = 10.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun fmtClock(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }
}
