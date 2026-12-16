package com.videodl.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import java.util.concurrent.TimeUnit

data class PluginStreamItem(
    val label: String,
    val height: Int,
    val url: String,
    val headers: Map<String, String>,
)

data class PluginQueueEntry(
    val id: String,
    val title: String,
    val cover: String,
    val watchUrl: String,
)

/**
 * 通用插件内置视频播放器（Media3 ExoPlayer + OkHttp 自定义请求头）：
 * - 默认手动起播（居中经典播放三角），单击画面播放/暂停，双击切换横竖屏全屏；
 * - 支持清晰度无缝切换、倍速、快进退、断点续播、播放队列顺序/随机切换与播完自动连播。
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
            )
        }
    }

    private fun parseStreams(raw: String): List<PluginStreamItem> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url").trim()
                if (u.isEmpty()) continue
                val hdrs = linkedMapOf<String, String>()
                o.optJSONObject("headers")?.let { hObj ->
                    val ks = hObj.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        val v = hObj.optString(k, "")
                        if (k.isNotBlank() && v.isNotBlank()) hdrs[k] = v
                    }
                }
                add(
                    PluginStreamItem(
                        label = o.optString("label").ifBlank { "${o.optInt("height", 0)}p" },
                        height = o.optInt("height", 0),
                        url = u,
                        headers = hdrs,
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
                    )
                )
            }
        }
    }

    private fun buildMediaSourceFactory(stream: PluginStreamItem): DefaultMediaSourceFactory {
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

        var started by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf(false) }
        var buffering by remember { mutableStateOf(false) }
        var errorMsg by remember { mutableStateOf("") }
        var showControls by remember { mutableStateOf(true) }
        var isLandscape by remember { mutableStateOf(false) }
        var speed by remember { mutableFloatStateOf(1.0f) }
        var posMs by remember { mutableLongStateOf((initialResume * 1000).toLong().coerceAtLeast(0L)) }
        var durMs by remember { mutableLongStateOf(0L) }
        var seeking by remember { mutableStateOf(false) }
        var seekDraft by remember { mutableFloatStateOf(0f) }
        var showQualityMenu by remember { mutableStateOf(false) }
        var showSpeedMenu by remember { mutableStateOf(false) }

        val player = remember {
            ExoPlayer.Builder(this@PluginPlayerActivity).build().also { exoPlayer = it }
        }

        fun loadStream(stream: PluginStreamItem, startMs: Long, autoPlay: Boolean) {
            errorMsg = ""
            val factory = buildMediaSourceFactory(stream)
            val mediaSource = factory.createMediaSource(MediaItem.fromUri(Uri.parse(stream.url)))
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
            buffering = true
            errorMsg = ""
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
                loadStream(streams[0], posMs, autoPlay = false)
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
        LaunchedEffect(showControls, playing, showQualityMenu, showSpeedMenu) {
            if (showControls && playing && !showQualityMenu && !showSpeedMenu) {
                delay(3500)
                showControls = false
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            if (!started) {
                                player.playWhenReady = true
                                player.play()
                                started = true
                                showControls = true
                            } else {
                                if (player.isPlaying) player.pause() else player.play()
                                showControls = true
                            }
                        },
                        onDoubleTap = {
                            isLandscape = !isLandscape
                            applyFullscreen(isLandscape)
                            showControls = true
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
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
            )

            // 居中经典播放三角（未开始播放或已暂停时显示）
            if ((!started || !playing) && !buffering && errorMsg.isEmpty()) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable {
                            player.playWhenReady = true
                            player.play()
                            started = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    LIcon(LineIcons.Play, Color.White, 34.dp)
                }
            }

            if (buffering) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color.White,
                )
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
                                streams.getOrNull(streamIndex)?.let {
                                    PluginHostBridge.open_external(pluginId, it.url)
                                }
                            },
                        )
                    }
                }
            }

            if (showControls || !started) {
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
                        Text(
                            title.ifBlank { "视频播放" },
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (queue.size > 1) {
                            Text(
                                "队列 ${queueIndex + 1}/${queue.size} · ${if (queueMode == "shuffle") "随机" else "顺序"}",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 11.sp,
                            )
                        }
                    }
                    RoundIcon(
                        LineIcons.External,
                        onClick = {
                            streams.getOrNull(streamIndex)?.let { PluginHostBridge.open_external(pluginId, it.url) }
                        },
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
                            Text(
                                "-10s",
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L)) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                            Text(
                                "+10s",
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { player.seekTo((player.currentPosition + 10_000L).coerceAtMost(safeDur)) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                            if (queue.size > 1) {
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
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                                Text(
                                    if (queueMode == "shuffle") "随机" else "顺序",
                                    color = if (queueMode == "shuffle") Color(0xFFFCA5A5) else Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            queueMode = if (queueMode == "shuffle") "sequential" else "shuffle"
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
