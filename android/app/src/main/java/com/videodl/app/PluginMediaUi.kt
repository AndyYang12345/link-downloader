package com.videodl.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private object PluginThumbCache {
    private val cache = object : LruCache<String, ImageBitmap>(120) {}
    fun get(key: String): ImageBitmap? = synchronized(cache) { cache.get(key) }
    fun put(key: String, bmp: ImageBitmap) = synchronized(cache) { cache.put(key, bmp) }
    fun clear() = synchronized(cache) { cache.evictAll() }
}

private data class MediaCardItem(
    val id: String,
    val title: String,
    val cover: String,
    val subtitle: String,
    val duration: String,
    val watchUrl: String,
    val progressText: String = "",
    val localUri: String = "",
    val localQuality: String = "",
    val localSize: Long = 0L,
    val recordId: Long = 0L,
    val downloaded: Boolean = false,
    val exists: Boolean = true,
    val group: String = "",
    val resumePos: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("cover", cover)
        .put("subtitle", subtitle)
        .put("duration", duration)
        .put("watch_url", watchUrl)
        .put("local_uri", localUri)
        .put("quality", localQuality)
        .put("resume_pos", resumePos)
}

private data class LocalGroupItem(val name: String, val count: Int, val size: Long)

private data class PluginDownloadTaskItem(
    val id: String,
    val title: String,
    val url: String,
    val quality: String,
    val status: String,
    val progress: Float,
    val speed: Long,
    val done: Long,
    val total: Long,
    val stage: String,
    val error: String,
    val savedUri: String,
    val savedWhere: String,
) {
    val isActive get() = status in setOf("queued", "running", "merging", "converting", "burning", "saving", "finishing")
}

private data class MediaSection(val title: String, val items: List<MediaCardItem>)
private data class MediaCategory(val label: String, val genre: String, val sort: String, val query: String)
private data class MediaFavFolder(
    val id: String, val name: String, val items: List<MediaCardItem>,
    val subfolder: String = "", val privateMode: Boolean? = null,
)

private fun parseCard(o: JSONObject): MediaCardItem {
    val localUri = o.optString("local_uri")
    val recId = o.optLong("record_id", 0L)
    return MediaCardItem(
        id = o.optString("id"),
        title = o.optString("title").ifBlank { o.optString("id") },
        cover = o.optString("cover"),
        subtitle = o.optString("subtitle"),
        duration = o.optString("duration"),
        watchUrl = o.optString("watch_url"),
        progressText = o.optString("progress_text"),
        localUri = localUri,
        localQuality = o.optString("local_quality").ifBlank { o.optString("quality") },
        localSize = o.optLong("local_size", o.optLong("size", 0L)),
        recordId = recId,
        downloaded = o.optBoolean("downloaded", localUri.isNotEmpty()),
        exists = o.optBoolean("exists", if (recId > 0L) localUri.isNotEmpty() else true),
        group = o.optString("group"),
        resumePos = o.optDouble("resume_pos", 0.0),
    )
}

private fun parseLocalGroups(arr: JSONArray?): List<LocalGroupItem> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val n = o.optString("name").trim()
            if (n.isNotEmpty()) add(LocalGroupItem(n, o.optInt("count", 0), o.optLong("size", 0L)))
        }
    }
}

private fun parseTaskArray(arr: JSONArray?): List<PluginDownloadTaskItem> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                PluginDownloadTaskItem(
                    id = o.optString("id"),
                    title = o.optString("title").ifBlank { o.optString("url") },
                    url = o.optString("url"),
                    quality = o.optString("quality"),
                    status = o.optString("status"),
                    progress = o.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
                    speed = o.optLong("speed", 0L),
                    done = o.optLong("done", 0L),
                    total = o.optLong("total", 0L),
                    stage = o.optString("stage"),
                    error = o.optString("error"),
                    savedUri = o.optString("saved_uri"),
                    savedWhere = o.optString("saved_where"),
                )
            )
        }
    }
}

private fun fmtBytesShort(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / 1_048_576.0
    return if (mb >= 1024.0) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb)
}

private fun parseCardArray(arr: JSONArray?): List<MediaCardItem> {
    if (arr == null) return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { add(parseCard(it)) }
        }
    }
}

/**
 * 通用插件媒体源原生界面（Jetpack Compose + Media3）：
 * 完全由 Python 侧 media_call JSON 协议驱动，零站点专用逻辑，未来鸿蒙 ArkUI 可 1:1 对照复用同一协议。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PluginMediaScreen(vm: MainViewModel, source: PluginMediaSource, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf("home") }
    var librarySubTab by remember { mutableStateOf("favorites") } // favorites / watchlist / history
    var scanningLocal by remember { mutableStateOf(false) }
    var scanDirs by remember(source.pluginId) { mutableStateOf(Storage.listPluginScanDirs(ctx, source.pluginId)) }
    var pluginDlTreeLabel by remember(source.pluginId) { mutableStateOf(Storage.pluginDownloadTreeLabel(ctx, source.pluginId)) }
    var showFavMoreMenu by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    var needVerify by remember { mutableStateOf(false) }
    var needAgeConfirm by remember { mutableStateOf(false) }
    var verified by remember { mutableStateOf(false) }
    var statusDesc by remember { mutableStateOf("") }

    // 首页数据
    var homeSections by remember { mutableStateOf(listOf<MediaSection>()) }
    var homeCategories by remember { mutableStateOf(listOf<MediaCategory>()) }

    // 搜索数据
    var searchQuery by remember { mutableStateOf("") }
    var searchGenre by remember { mutableStateOf("") }
    var searchSort by remember { mutableStateOf("") }
    var searchPage by remember { mutableIntStateOf(1) }
    var searchTotalPages by remember { mutableIntStateOf(1) }
    var searchHasNext by remember { mutableStateOf(false) }
    var searchItems by remember { mutableStateOf(listOf<MediaCardItem>()) }
    var genreChoices by remember { mutableStateOf(listOf<String>()) }
    var sortChoices by remember { mutableStateOf(listOf<String>()) }
    var showPageJump by remember { mutableStateOf(false) }
    var pageJumpInput by remember { mutableStateOf("") }

    // 详情页状态
    var detailId by remember { mutableStateOf<String?>(null) }
    var detailData by remember { mutableStateOf<JSONObject?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf("") }

    // 本地库（列表 / 收藏夹 / 历史 / 管理设置）
    var watchlist by remember { mutableStateOf(listOf<MediaCardItem>()) }
    var favorites by remember { mutableStateOf(listOf<MediaFavFolder>()) }
    var activeFavId by remember { mutableStateOf("") }
    var historyList by remember { mutableStateOf(listOf<MediaCardItem>()) }
    var downloadSubfolder by remember { mutableStateOf("") }
    var perFavSubfolder by remember { mutableStateOf(false) }
    var privateSave by remember { mutableStateOf(false) }
    var useAppPrivate by remember { mutableStateOf(false) }
    var nomediaNotice by remember { mutableStateOf("") }
    var favLocalOnly by remember { mutableStateOf(false) }
    var downloadTasks by remember { mutableStateOf(listOf<PluginDownloadTaskItem>()) }
    var downloadedItems by remember { mutableStateOf(listOf<MediaCardItem>()) }
    var localGroups by remember { mutableStateOf(listOf<LocalGroupItem>()) }
    var activeDlGroup by remember { mutableStateOf("") }      // ""=全部, "__root__"=未分组, 其余=分组名
    var missingDownloadsCount by remember { mutableIntStateOf(0) }
    var deleteDownloadTarget by remember { mutableStateOf<List<MediaCardItem>?>(null) }
    var deleteWithFile by remember { mutableStateOf(false) }
    var showCreateGroup by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }
    var renameGroupTarget by remember { mutableStateOf<String?>(null) }
    var renameGroupInput by remember { mutableStateOf("") }
    var deleteGroupTarget by remember { mutableStateOf<String?>(null) }
    var deleteGroupWithFiles by remember { mutableStateOf(false) }
    var moveDownloadTargets by remember { mutableStateOf<List<MediaCardItem>?>(null) }
    var favDirTarget by remember { mutableStateOf<MediaFavFolder?>(null) }
    var favDirInput by remember { mutableStateOf("") }
    var favPrivateMode by remember { mutableStateOf("follow") }

    // 多选模式与悬浮批量栏
    var multiSelect by remember { mutableStateOf(false) }
    val selectedMap = remember { mutableStateMapOf<String, MediaCardItem>() }
    var showBatchDownloadMenu by remember { mutableStateOf(false) }
    var favPickerItems by remember { mutableStateOf<List<MediaCardItem>?>(null) }
    var showCreateFav by remember { mutableStateOf(false) }
    var newFavName by remember { mutableStateOf("") }
    var renameFavTarget by remember { mutableStateOf<MediaFavFolder?>(null) }
    var renameFavInput by remember { mutableStateOf("") }

    fun callApi(action: String, args: JSONObject = JSONObject(), onResult: (JSONObject) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val res = runCatching {
                PyBridge.pluginsMediaCall(source.pluginId, source.key, action, args)
            }.getOrElse {
                JSONObject().put("ok", false).put("code", "error").put("error", it.message ?: "调用失败")
            }
            withContext(Dispatchers.Main) { onResult(res) }
        }
    }

    fun applyLibrary(d: JSONObject) {
        watchlist = parseCardArray(d.optJSONArray("watchlist"))
        historyList = parseCardArray(d.optJSONArray("history"))
        val favArr = d.optJSONArray("favorites")
        val parsedFavs = buildList {
            if (favArr != null) {
                for (i in 0 until favArr.length()) {
                    val f = favArr.optJSONObject(i) ?: continue
                    val priv = if (f.isNull("private")) null else f.optBoolean("private")
                    add(
                        MediaFavFolder(
                            f.optString("id"), f.optString("name"), parseCardArray(f.optJSONArray("items")),
                            f.optString("subfolder"), priv,
                        )
                    )
                }
            }
        }
        favorites = parsedFavs
        if (activeFavId.isEmpty() || parsedFavs.none { it.id == activeFavId }) {
            activeFavId = parsedFavs.firstOrNull()?.id.orEmpty()
        }
        d.optJSONObject("settings")?.let { st ->
            downloadSubfolder = st.optString("download_subfolder")
            perFavSubfolder = st.optBoolean("per_favorite_subfolder")
            privateSave = st.optBoolean("private_save")
            useAppPrivate = st.optBoolean("use_app_private")
            val notice = st.optString("nomedia_message")
            if (notice.isNotBlank()) nomediaNotice = notice
        }
    }

    fun loadDownloads() {
        callApi("downloads_snapshot") { r ->
            if (r.optBoolean("ok")) {
                r.optJSONObject("data")?.let { d ->
                    downloadTasks = parseTaskArray(d.optJSONArray("tasks"))
                    downloadedItems = parseCardArray(d.optJSONArray("downloads"))
                    localGroups = parseLocalGroups(d.optJSONArray("groups"))
                    missingDownloadsCount = d.optInt("missing_count", downloadedItems.count { !it.exists })
                    if (activeDlGroup.isNotEmpty() && activeDlGroup != "__root__" && localGroups.none { it.name == activeDlGroup }) {
                        activeDlGroup = ""
                    }
                }
            }
        }
    }

    fun loadLibrary() {
        callApi("library_snapshot") { r ->
            if (r.optBoolean("ok")) {
                r.optJSONObject("data")?.let(::applyLibrary)
            }
        }
    }

    fun loadHome(force: Boolean = false) {
        loading = true
        errorMsg = ""
        needVerify = false
        callApi("home", JSONObject().put("force", force)) { r ->
            loading = false
            if (!r.optBoolean("ok")) {
                val code = r.optString("code")
                if (code == "verification_required") {
                    needVerify = true
                    verified = false
                }
                errorMsg = r.optString("error", "加载首页失败")
                return@callApi
            }
            val d = r.optJSONObject("data") ?: return@callApi
            verified = true
            val secArr = d.optJSONArray("sections")
            homeSections = buildList {
                if (secArr != null) {
                    for (i in 0 until secArr.length()) {
                        val s = secArr.optJSONObject(i) ?: continue
                        val its = parseCardArray(s.optJSONArray("items"))
                        if (its.isNotEmpty()) add(MediaSection(s.optString("title"), its))
                    }
                }
            }
            val catArr = d.optJSONArray("categories")
            homeCategories = buildList {
                if (catArr != null) {
                    for (i in 0 until catArr.length()) {
                        val c = catArr.optJSONObject(i) ?: continue
                        add(
                            MediaCategory(
                                label = c.optString("label"),
                                genre = c.optString("genre"),
                                sort = c.optString("sort"),
                                query = c.optString("query"),
                            )
                        )
                    }
                }
            }
        }
    }

    fun loadSearch(page: Int = 1, force: Boolean = false) {
        loading = true
        errorMsg = ""
        needVerify = false
        val filters = JSONObject().put("genre", searchGenre).put("sort", searchSort)
        callApi(
            "search",
            JSONObject()
                .put("query", searchQuery)
                .put("page", page)
                .put("filters", filters)
                .put("force", force),
        ) { r ->
            loading = false
            if (!r.optBoolean("ok")) {
                if (r.optString("code") == "verification_required") {
                    needVerify = true
                    verified = false
                }
                errorMsg = r.optString("error", "搜索失败")
                return@callApi
            }
            val d = r.optJSONObject("data") ?: return@callApi
            searchItems = parseCardArray(d.optJSONArray("items"))
            searchPage = d.optInt("page", page).coerceAtLeast(1)
            searchTotalPages = d.optInt("total_pages", searchPage).coerceAtLeast(searchPage)
            searchHasNext = d.optBoolean("has_next", searchPage < searchTotalPages)
            d.optJSONObject("filters_schema")?.let { schema ->
                schema.optJSONArray("genres")?.let { g ->
                    genreChoices = List(g.length()) { g.optString(it) }.filter { it.isNotEmpty() }
                }
                schema.optJSONArray("sorts")?.let { s ->
                    sortChoices = List(s.length()) { s.optString(it) }.filter { it.isNotEmpty() }
                }
            }
        }
    }

    fun openDetail(id: String, queueOverride: List<MediaCardItem>? = null, queueMode: String = "sequential", autoLaunchPlayer: Boolean = false) {
        detailId = id
        detailData = null
        detailError = ""
        detailLoading = true
        callApi("detail", JSONObject().put("media_id", id)) { r ->
            detailLoading = false
            if (!r.optBoolean("ok")) {
                if (r.optString("code") == "verification_required") {
                    needVerify = true
                    verified = false
                }
                detailError = r.optString("error", "加载详情失败")
                return@callApi
            }
            val d = r.optJSONObject("data")
            detailData = d
            if (autoLaunchPlayer && d != null) {
                val streamsArr = d.optJSONArray("streams") ?: JSONArray()
                if (streamsArr.length() == 0) {
                    vm.toast("没有找到可播放的视频流")
                    return@callApi
                }
                val qArr = JSONArray()
                val qList = queueOverride ?: emptyList()
                qList.forEach { qArr.put(it.toJson()) }
                val qIdx = qList.indexOfFirst { it.id == id }.coerceAtLeast(0)
                ctx.startActivity(
                    PluginPlayerActivity.intent(
                        ctx = ctx,
                        pluginId = source.pluginId,
                        sourceKey = source.key,
                        mediaId = d.optString("id", id),
                        title = d.optString("title"),
                        cover = d.optString("cover"),
                        watchUrl = d.optString("watch_url"),
                        streamsJson = streamsArr.toString(),
                        resumePos = d.optDouble("resume_pos", 0.0),
                        queueJson = qArr.toString(),
                        queueIndex = qIdx,
                        queueMode = queueMode,
                    )
                )
            }
        }
    }

    fun startVerify() {
        loading = true
        errorMsg = ""
        callApi("verify") { r ->
            loading = false
            if (r.optBoolean("ok")) {
                val d = r.optJSONObject("data")
                if (d?.optBoolean("verified") == true) {
                    verified = true
                    needVerify = false
                    vm.toast("验证已保存")
                    loadHome(force = true)
                } else if (d?.optBoolean("cancelled") == true) {
                    vm.toast("已取消验证")
                }
            } else {
                errorMsg = r.optString("error", "验证失败")
                vm.toast(errorMsg)
            }
        }
    }

    fun refreshStatusAndInit() {
        loading = true
        callApi("status") { r ->
            loading = false
            if (r.optBoolean("ok")) {
                val d = r.optJSONObject("data") ?: JSONObject()
                needAgeConfirm = d.optBoolean("adult") && !d.optBoolean("age_confirmed")
                verified = d.optBoolean("verified")
                statusDesc = d.optString("message")
                loadLibrary()
                loadDownloads()
                if (!needAgeConfirm) {
                    if (verified) loadHome() else needVerify = true
                }
            } else {
                errorMsg = r.optString("error", "初始化插件页面失败")
            }
        }
    }

    fun submitDownload(items: List<MediaCardItem>, preferHeight: Int?, autoDownload: Boolean,
                       favName: String = "", favId: String = "") {
        if (items.isEmpty()) return
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        val args = JSONObject()
            .put("items", arr)
            .put("auto_download", autoDownload)
        if (preferHeight != null && preferHeight > 0) args.put("prefer_height", preferHeight)
        if (favName.isNotEmpty()) args.put("favorite_name", favName)
        if (favId.isNotEmpty()) args.put("favorite_id", favId)
        callApi("download", args) { r ->
            if (r.optBoolean("ok")) {
                val n = r.optJSONObject("data")?.optInt("submitted", items.size) ?: items.size
                vm.toast(if (autoDownload) "已提交 $n 个视频到下载队列，可在「下载」页查看进度" else "已加入 $n 个视频到解析页")
                multiSelect = false
                selectedMap.clear()
                if (autoDownload) loadDownloads()
            } else {
                vm.toast(r.optString("error", "提交下载失败"))
            }
        }
    }

    fun playLocalCards(startCard: MediaCardItem, queueList: List<MediaCardItem>, mode: String = "sequential") {
        val uri = startCard.localUri
        if (uri.isEmpty() || !Storage.uriExists(ctx, uri)) {
            vm.toast("本地文件不存在或已被移动，改用在线详情")
            openDetail(startCard.id, queueOverride = queueList, queueMode = mode)
            return
        }
        val label = if (startCard.localQuality.isNotBlank()) "本地离线 (${startCard.localQuality})" else "本地离线"
        val streamsArr = JSONArray().put(
            JSONObject()
                .put("label", label)
                .put("height", 9999)
                .put("url", uri)
                .put("is_local", true)
                .put("headers", JSONObject()),
        )
        val qArr = JSONArray()
        queueList.forEach { qArr.put(it.toJson()) }
        val qIdx = queueList.indexOfFirst { it.id == startCard.id }.coerceAtLeast(0)
        ctx.startActivity(
            PluginPlayerActivity.intent(
                ctx = ctx,
                pluginId = source.pluginId,
                sourceKey = source.key,
                mediaId = startCard.id,
                title = startCard.title,
                cover = startCard.cover,
                watchUrl = startCard.watchUrl,
                streamsJson = streamsArr.toString(),
                resumePos = startCard.resumePos,
                queueJson = qArr.toString(),
                queueIndex = qIdx,
                queueMode = mode,
                autoPlay = true,
            )
        )
    }

    fun playList(sourceType: String, mode: String, favId: String = "", localOnly: Boolean = false) {
        val args = JSONObject().put("source", sourceType).put("mode", mode).put("local_only", localOnly)
        if (favId.isNotEmpty()) args.put("favorite_id", favId)
        callApi("queue_build", args) { r ->
            if (!r.optBoolean("ok")) {
                vm.toast(r.optString("error", "生成播放队列失败"))
                return@callApi
            }
            val d = r.optJSONObject("data") ?: return@callApi
            val qItems = parseCardArray(d.optJSONArray("items"))
            if (qItems.isEmpty()) {
                vm.toast(if (localOnly) "当前列表还没有本地已下载的视频" else "当前列表为空")
                return@callApi
            }
            val first = qItems[0]
            if (localOnly || (first.localUri.isNotEmpty() && Storage.uriExists(ctx, first.localUri))) {
                playLocalCards(first, qItems, mode)
            } else {
                openDetail(first.id, queueOverride = qItems, queueMode = mode, autoLaunchPlayer = true)
            }
        }
    }

    fun triggerLocalScan() {
        if (scanningLocal) return
        scanningLocal = true
        callApi("download_action", JSONObject().put("action", "scan_local").put("payload", JSONObject())) { r ->
            scanningLocal = false
            val d = r.optJSONObject("data")
            val msg = d?.optString("message").orEmpty()
            vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "扫描完成" } else r.optString("error", "扫描失败"))
            loadDownloads()
            loadLibrary()
        }
    }

    // 在「下载」页且有进行中任务时自动轮询进度；任务结束后再刷新一次确保新完成视频立刻进入本地库
    LaunchedEffect(tab, downloadTasks.any { it.isActive }) {
        if (tab == "downloads" && downloadTasks.any { it.isActive }) {
            while (tab == "downloads") {
                delay(2000)
                loadDownloads()
            }
        }
    }

    val addScanDirLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val (_, label) = Storage.addPluginScanDir(ctx, source.pluginId, uri)
        scanDirs = Storage.listPluginScanDirs(ctx, source.pluginId)
        vm.toast("已添加扫描目录「$label」，正在扫描…")
        triggerLocalScan()
    }

    val pickPluginDlTreeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val label = Storage.setPluginDownloadTree(ctx, source.pluginId, uri)
        pluginDlTreeLabel = label
        scanDirs = Storage.listPluginScanDirs(ctx, source.pluginId)
        vm.toast("已设置插件专属外部目录「$label」，正在扫描已有视频…")
        triggerLocalScan()
    }

    val exportFavLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        callApi("library_action", JSONObject().put("action", "fav_export").put("payload", JSONObject())) { r ->
            if (!r.optBoolean("ok")) {
                vm.toast(r.optString("error", "导出失败"))
                return@callApi
            }
            val text = r.optJSONObject("data")?.optString("json_text").orEmpty()
            scope.launch(Dispatchers.IO) {
                val ok = runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    true
                }.getOrDefault(false)
                withContext(Dispatchers.Main) { vm.toast(if (ok) "收藏夹已导出" else "写入导出文件失败") }
            }
        }
    }

    val importFavLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val text = runCatching {
                ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            }.getOrDefault("")
            withContext(Dispatchers.Main) {
                if (text.isBlank()) {
                    vm.toast("无法读取备份文件")
                    return@withContext
                }
                callApi(
                    "library_action",
                    JSONObject().put("action", "fav_import").put("payload", JSONObject().put("json_text", text)),
                ) { r ->
                    if (r.optBoolean("ok")) {
                        r.optJSONObject("data")?.let(::applyLibrary)
                        vm.toast("已导入收藏夹备份")
                    } else {
                        vm.toast(r.optString("error", "导入失败"))
                    }
                }
            }
        }
    }

    LaunchedEffect(source.pluginId, source.key) {
        refreshStatusAndInit()
    }

    BackHandler(enabled = multiSelect || detailId != null) {
        when {
            multiSelect -> {
                multiSelect = false
                selectedMap.clear()
            }
            detailId != null -> {
                detailId = null
                detailData = null
                loadLibrary()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(P.bg).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            // 顶部栏
            TopBar(
                title = if (detailId != null) "视频详情" else source.title,
                onBack = {
                    when {
                        multiSelect -> {
                            multiSelect = false
                            selectedMap.clear()
                        }
                        detailId != null -> {
                            detailId = null
                            detailData = null
                            loadLibrary()
                        }
                        else -> onBack()
                    }
                },
            ) {
                if (detailId == null && !needAgeConfirm) {
                    if (tab in setOf("home", "search", "downloads", "library")) {
                        TextButton(onClick = {
                            multiSelect = !multiSelect
                            if (!multiSelect) selectedMap.clear()
                        }) {
                            Text(if (multiSelect) "完成" else "多选", color = P.accent, fontSize = 14.sp)
                        }
                    }
                    RoundIcon(LineIcons.Refresh, onClick = {
                        when (tab) {
                            "home" -> loadHome(force = true)
                            "search" -> loadSearch(searchPage, force = true)
                            "downloads" -> { loadDownloads(); loadLibrary() }
                            else -> loadLibrary()
                        }
                    })
                }
            }

            // 年龄确认闸门 / 详情子视图 / 主分页内容（避免在 @Composable lambda 里使用非局部 return）
            if (needAgeConfirm) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CardBox {
                        Text("18+ 成人内容提示", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "本插件访问的站点包含成人内容。请确认你已年满 18 周岁，并遵守当地法律法规与目标站点规则。",
                            fontSize = 14.sp,
                            color = P.text2,
                            lineHeight = 20.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryButton("我已满 18 岁，继续") {
                                callApi("confirm_age") { r ->
                                    if (r.optBoolean("ok")) {
                                        needAgeConfirm = false
                                        if (verified) loadHome() else needVerify = true
                                    }
                                }
                            }
                            OutlineButton("返回") { onBack() }
                        }
                    }
                }
            } else if (detailId != null) {
                DetailContent(
                    pluginId = source.pluginId,
                    sourceKey = source.key,
                    loading = detailLoading,
                    error = detailError,
                    data = detailData,
                    onRetry = { openDetail(detailId!!) },
                    onVerify = { startVerify() },
                    onPlay = { d ->
                        val streamsArr = d.optJSONArray("streams") ?: JSONArray()
                        if (streamsArr.length() == 0) {
                            vm.toast("未找到可播放视频流")
                        } else {
                            ctx.startActivity(
                                PluginPlayerActivity.intent(
                                    ctx = ctx,
                                    pluginId = source.pluginId,
                                    sourceKey = source.key,
                                    mediaId = d.optString("id"),
                                    title = d.optString("title"),
                                    cover = d.optString("cover"),
                                    watchUrl = d.optString("watch_url"),
                                    streamsJson = streamsArr.toString(),
                                    resumePos = d.optDouble("resume_pos", 0.0),
                                    autoPlay = true,
                                )
                            )
                        }
                    },
                    onExternal = { url ->
                        val low = url.trim().lowercase()
                        if (low.startsWith("content://") || low.startsWith("file://") || low.startsWith("/")) {
                            Storage.openExternal(ctx, url, "video/*")
                        } else {
                            PluginHostBridge.open_external(source.pluginId, url)
                        }
                    },
                    onDownload = { card, height, auto -> submitDownload(listOf(card), height, auto) },
                    onToggleWatchlist = { card, inList ->
                        val act = if (inList) "watchlist_remove" else "watchlist_add"
                        val payload = if (inList) JSONObject().put("ids", JSONArray().put(card.id))
                        else JSONObject().put("items", JSONArray().put(card.toJson()))
                        callApi("library_action", JSONObject().put("action", act).put("payload", payload)) { r ->
                            if (r.optBoolean("ok")) {
                                r.optJSONObject("data")?.let(::applyLibrary)
                                detailData?.put("in_watchlist", !inList)
                                vm.toast(if (inList) "已移出观看列表" else "已加入观看列表")
                            }
                        }
                    },
                    onPickFavorites = { card -> favPickerItems = listOf(card) },
                    onTagClick = { tag ->
                        detailId = null
                        detailData = null
                        searchQuery = tag
                        searchGenre = ""
                        tab = "search"
                        loadSearch(1)
                    },
                    onOpenRelated = { relId -> openDetail(relId) },
                )
            } else {
            // 主内容区域（底部固定 5 标签导航栏，所有功能一屏直达、无需左右滑动）
            val activeTabKey = if (tab == "library") librarySubTab else tab
            Box(Modifier.weight(1f).fillMaxWidth()) {
            // 需要验证引导卡片 / 主内容区
            if (needVerify && tab in setOf("home", "search")) {
                Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    CardBox {
                        Text("需要先完成站点验证", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            errorMsg.ifBlank { "请点击下方按钮在内置浏览器中通过站点人机验证，看到页面内容后点右上角「完成」。" },
                            fontSize = 13.sp,
                            color = P.text2,
                            lineHeight = 19.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        PrimaryButton("打开验证页面", icon = LineIcons.Globe, onClick = { startVerify() })
                    }
                }
            } else {
            // 主内容区
            val contentBottomPad = if (multiSelect) 112.dp else 16.dp
            when (tab) {
                "home" -> {
                    if (loading && homeSections.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = P.brand) }
                    } else if (errorMsg.isNotEmpty() && homeSections.isEmpty()) {
                        ErrorCard(errorMsg, onRetry = { loadHome(true) }, onVerify = { startVerify() })
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = contentBottomPad),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (homeCategories.isNotEmpty()) {
                                item {
                                    Row(
                                        Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        homeCategories.forEach { cat ->
                                            Text(
                                                cat.label,
                                                fontSize = 12.sp,
                                                color = P.text,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(P.surface)
                                                    .border(1.dp, P.border, RoundedCornerShape(10.dp))
                                                    .clickable {
                                                        searchQuery = cat.query
                                                        searchGenre = cat.genre
                                                        searchSort = cat.sort
                                                        tab = "search"
                                                        loadSearch(1)
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            homeSections.forEach { sec ->
                                item(key = "sec-${sec.title}") {
                                    Text(sec.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                                }
                                items(sec.items.chunked(2), key = { row -> "h-${sec.title}-${row.joinToString("-") { it.id }}" }) { pair ->
                                    CardPairRow(
                                        pair = pair,
                                        pluginId = source.pluginId,
                                        sourceKey = source.key,
                                        multiSelect = multiSelect,
                                        selectedIds = selectedMap.keys,
                                        onCardClick = { c ->
                                            if (multiSelect) toggleSelect(selectedMap, c) else openDetail(c.id)
                                        },
                                        onCardLongClick = { c ->
                                            multiSelect = true
                                            selectedMap[c.id] = c
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                "search" -> {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("输入关键词或标签", fontSize = 14.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { loadSearch(1) }),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            PrimaryButton("搜索") { loadSearch(1) }
                        }
                        if (genreChoices.isNotEmpty() || sortChoices.isNotEmpty()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (searchGenre.isNotEmpty()) {
                                    FilterChipTag("类型：$searchGenre ×", active = true) {
                                        searchGenre = ""
                                        loadSearch(1)
                                    }
                                }
                                genreChoices.take(8).forEach { g ->
                                    if (g != searchGenre) {
                                        FilterChipTag(g, active = false) {
                                            searchGenre = g
                                            loadSearch(1)
                                        }
                                    }
                                }
                                sortChoices.forEach { s ->
                                    FilterChipTag(s, active = s == searchSort) {
                                        searchSort = if (searchSort == s) "" else s
                                        loadSearch(1)
                                    }
                                }
                            }
                        }
                        if (loading) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = P.brand)
                            }
                        } else if (errorMsg.isNotEmpty() && searchItems.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                ErrorCard(errorMsg, onRetry = { loadSearch(searchPage, true) }, onVerify = { startVerify() })
                            }
                        } else {
                            LazyColumn(
                                Modifier.weight(1f).fillMaxWidth(),
                                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = contentBottomPad),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(searchItems.chunked(2), key = { row -> "s-${row.joinToString("-") { it.id }}" }) { pair ->
                                    CardPairRow(
                                        pair = pair,
                                        pluginId = source.pluginId,
                                        sourceKey = source.key,
                                        multiSelect = multiSelect,
                                        selectedIds = selectedMap.keys,
                                        onCardClick = { c ->
                                            if (multiSelect) toggleSelect(selectedMap, c) else openDetail(c.id)
                                        },
                                        onCardLongClick = { c ->
                                            multiSelect = true
                                            selectedMap[c.id] = c
                                        },
                                    )
                                }
                                // 翻页与指定页跳转条
                                item {
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlineButton("上一页", onClick = { if (searchPage > 1) loadSearch(searchPage - 1) })
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            "第 $searchPage / $searchTotalPages 页（点此跳转）",
                                            fontSize = 13.sp,
                                            color = P.accent,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable {
                                                    pageJumpInput = searchPage.toString()
                                                    showPageJump = true
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        OutlineButton("下一页", onClick = { if (searchHasNext || searchPage < searchTotalPages) loadSearch(searchPage + 1) })
                                    }
                                }
                            }
                        }
                    }
                }

                "downloads" -> {
                    val filteredDownloads = when (activeDlGroup) {
                        "" -> downloadedItems
                        "__root__" -> downloadedItems.filter { it.group.isEmpty() }
                        else -> downloadedItems.filter { it.group == activeDlGroup }
                    }
                    val playableLocal = filteredDownloads.filter { it.exists && it.localUri.isNotEmpty() }
                    // 已完成的任务直接归入下方「本地已下载」，不再留在队列挤占屏幕
                    val shownTasks = downloadTasks.filter { it.status != "done" }
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = contentBottomPad),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "dl-bar") {
                            CardBox {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    PrimaryButton(
                                        "顺序播放 (${playableLocal.size})",
                                        icon = LineIcons.Play,
                                        enabled = playableLocal.isNotEmpty(),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        playLocalCards(playableLocal[0], playableLocal, "sequential")
                                    }
                                    OutlineButton(
                                        "随机播放",
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (playableLocal.isEmpty()) vm.toast("当前分组没有可播放的本地视频")
                                        else {
                                            val shuffled = playableLocal.shuffled()
                                            playLocalCards(shuffled[0], shuffled, "shuffle")
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CompactToolChip(
                                        label = if (scanningLocal) "扫描中…" else "扫描本地",
                                        icon = LineIcons.Search,
                                        tint = P.accent,
                                        modifier = Modifier.weight(1f),
                                    ) { triggerLocalScan() }
                                    CompactToolChip(
                                        label = "+ 扫描目录",
                                        icon = LineIcons.Folder,
                                        tint = P.accent,
                                        modifier = Modifier.weight(1f),
                                    ) { addScanDirLauncher.launch(null) }
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CompactToolChip(
                                        label = "新建分组",
                                        icon = LineIcons.FolderPlus,
                                        tint = P.text,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        newGroupName = ""
                                        showCreateGroup = true
                                    }
                                    CompactToolChip(
                                        label = if (missingDownloadsCount > 0) "清理失效($missingDownloadsCount)" else "清理失效",
                                        icon = LineIcons.Trash,
                                        tint = if (missingDownloadsCount > 0) P.err else P.text2,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        callApi("download_action", JSONObject().put("action", "purge_missing").put("payload", JSONObject())) { r ->
                                            if (r.optBoolean("ok")) {
                                                val n = r.optJSONObject("data")?.optInt("purged", 0) ?: 0
                                                vm.toast(if (n > 0) "已清理 $n 条失效下载记录" else "所有本地文件均有效，无需清理")
                                                loadDownloads()
                                                loadLibrary()
                                            } else {
                                                vm.toast(r.optString("error", "清理失败"))
                                            }
                                        }
                                    }
                                }
                                if (scanDirs.isNotEmpty()) {
                                    Spacer(Modifier.height(8.dp))
                                    Text("已授权扫描目录（点 × 移除）：", fontSize = 11.sp, color = P.text3)
                                    Spacer(Modifier.height(4.dp))
                                    FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        scanDirs.forEach { (uriStr, label) ->
                                            val shortLbl = label.substringAfterLast('/').ifBlank { label }
                                            Row(
                                                Modifier
                                                    .clip(CircleShape)
                                                    .background(P.subtle)
                                                    .border(1.dp, P.border, CircleShape)
                                                    .clickable {
                                                        Storage.removePluginScanDir(ctx, source.pluginId, uriStr)
                                                        scanDirs = Storage.listPluginScanDirs(ctx, source.pluginId)
                                                        vm.toast("已移除扫描目录「$shortLbl」")
                                                    }
                                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                LIcon(LineIcons.Folder, P.text2, 12.dp)
                                                Text(shortLbl, fontSize = 11.sp, color = P.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("×", fontSize = 12.sp, color = P.text3)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "dl-groups") {
                            FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilterChipTag("全部(${downloadedItems.size})", activeDlGroup == "") { activeDlGroup = "" }
                                val rootCnt = downloadedItems.count { it.group.isEmpty() }
                                FilterChipTag("未分组($rootCnt)", activeDlGroup == "__root__") { activeDlGroup = "__root__" }
                                localGroups.forEach { g ->
                                    FilterChipTag("${g.name}(${g.count})", activeDlGroup == g.name) { activeDlGroup = g.name }
                                }
                                if (activeDlGroup.isNotEmpty() && activeDlGroup != "__root__") {
                                    Text(
                                        "重命名",
                                        fontSize = 12.sp,
                                        color = P.text2,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .border(1.dp, P.border, CircleShape)
                                            .clickable {
                                                renameGroupTarget = activeDlGroup
                                                renameGroupInput = activeDlGroup
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                    Text(
                                        "删除分组",
                                        fontSize = 12.sp,
                                        color = P.err,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .border(1.dp, P.err.copy(alpha = 0.6f), CircleShape)
                                            .clickable {
                                                deleteGroupWithFiles = false
                                                deleteGroupTarget = activeDlGroup
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                        if (shownTasks.isNotEmpty()) {
                            item(key = "dl-queue-head") {
                                Text("下载队列（${shownTasks.size}）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                            }
                            items(shownTasks, key = { "task-${it.id}" }) { t ->
                                CardBox {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            Modifier
                                                .width(96.dp)
                                                .aspectRatio(16f / 10f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(P.subtle),
                                        ) {
                                            PluginThumb(source.pluginId, source.key, "", Modifier.fillMaxSize(), localUri = t.savedUri)
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Text(t.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = P.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            Spacer(Modifier.height(4.dp))
                                            val statusLabel = when (t.status) {
                                                "queued" -> "排队中"
                                                "running" -> "下载中 ${(t.progress * 100).toInt()}%"
                                                "merging", "converting", "saving", "finishing" -> t.stage.ifBlank { "处理保存中" }
                                                "paused" -> "已暂停"
                                                "done" -> "已完成"
                                                "failed" -> "失败：${t.error.ifBlank { "下载出错" }}"
                                                "cancelled" -> "已取消"
                                                else -> t.status
                                            }
                                            val speedTxt = if (t.speed > 0 && t.status == "running") " · ${fmtBytesShort(t.speed)}/s" else ""
                                            val sizeTxt = if (t.total > 0) " · ${fmtBytesShort(t.done)}/${fmtBytesShort(t.total)}" else ""
                                            Text(
                                                "${t.quality.ifBlank { "视频" }} · $statusLabel$speedTxt$sizeTxt",
                                                fontSize = 12.sp,
                                                color = if (t.status == "failed") P.err else P.text3,
                                            )
                                        }
                                    }
                                    if (t.isActive || t.status == "paused") {
                                        Spacer(Modifier.height(8.dp))
                                        LinearProgressIndicator(
                                            progress = { t.progress.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                                            color = P.brand,
                                            trackColor = P.border,
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (t.status == "running" || t.status == "queued") {
                                            OutlineButton("暂停") {
                                                callApi("download_action", JSONObject().put("action", "task_pause").put("payload", JSONObject().put("task_id", t.id))) { loadDownloads() }
                                            }
                                            OutlineButton("取消", color = P.err) {
                                                callApi("download_action", JSONObject().put("action", "task_cancel").put("payload", JSONObject().put("task_id", t.id))) { loadDownloads() }
                                            }
                                        } else if (t.status == "paused") {
                                            PrimaryButton("继续") {
                                                callApi("download_action", JSONObject().put("action", "task_resume").put("payload", JSONObject().put("task_id", t.id))) { loadDownloads() }
                                            }
                                            OutlineButton("取消", color = P.err) {
                                                callApi("download_action", JSONObject().put("action", "task_cancel").put("payload", JSONObject().put("task_id", t.id))) { loadDownloads() }
                                            }
                                        } else if (t.status == "failed" || t.status == "cancelled") {
                                            PrimaryButton("重试") {
                                                callApi("download_action", JSONObject().put("action", "task_retry").put("payload", JSONObject().put("task_id", t.id))) { loadDownloads() }
                                            }
                                            OutlineButton("移除") {
                                                callApi("download_action", JSONObject().put("action", "task_remove").put("payload", JSONObject().put("task_id", t.id))) { loadDownloads() }
                                            }
                                        } else if (t.status == "done" && t.savedUri.isNotEmpty()) {
                                            PrimaryButton("本地播放", icon = LineIcons.Play) {
                                                playLocalCards(
                                                    MediaCardItem(
                                                        id = t.id,
                                                        title = t.title,
                                                        cover = "",
                                                        subtitle = t.quality,
                                                        duration = "",
                                                        watchUrl = t.url,
                                                        localUri = t.savedUri,
                                                        localQuality = t.quality,
                                                        downloaded = true,
                                                    ),
                                                    playableLocal,
                                                    "sequential",
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "dl-local-head") {
                            val titleSuffix = when (activeDlGroup) {
                                "" -> "全部"
                                "__root__" -> "未分组"
                                else -> "分组「$activeDlGroup」"
                            }
                            Text("本地已下载 · $titleSuffix（${filteredDownloads.size}）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                        }
                        if (filteredDownloads.isEmpty()) {
                            item(key = "dl-local-empty") {
                                CardBox {
                                    Text(
                                        if (activeDlGroup.isEmpty()) "暂无已登记的本地视频。若已在手机其它目录（如点号隐藏文件夹）存放了视频，请点上方「+ 扫描目录」选中该文件夹即可立即导入。"
                                        else "当前分组下还没有视频；点击任意视频卡片右下角「⋮」或长按多选即可移入该分组。",
                                        fontSize = 13.sp,
                                        color = P.text3,
                                        lineHeight = 19.sp,
                                    )
                                }
                            }
                        } else {
                            items(filteredDownloads.chunked(2), key = { row -> "dl-${row.joinToString("-") { "${it.id}_${it.recordId}" }}" }) { pair ->
                                CardPairRow(
                                    pair = pair,
                                    pluginId = source.pluginId,
                                    sourceKey = source.key,
                                    multiSelect = multiSelect,
                                    selectedIds = selectedMap.keys,
                                    onCardClick = { c ->
                                        if (multiSelect) toggleSelect(selectedMap, c)
                                        else if (!c.exists || c.localUri.isEmpty()) {
                                            vm.toast("该视频本地文件已丢失或被移动，可点上方「清理失效」清除无效记录")
                                        } else {
                                            playLocalCards(c, playableLocal, "sequential")
                                        }
                                    },
                                    onCardLongClick = { multiSelect = true; selectedMap[it.id] = it },
                                    cardMenuBuilder = { c, dismiss ->
                                        if (c.exists && c.localUri.isNotEmpty()) {
                                            DropdownMenuItem(
                                                text = { Text("立即本地播放") },
                                                onClick = { dismiss(); playLocalCards(c, playableLocal, "sequential") },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("移至本地分组…") },
                                                onClick = { dismiss(); moveDownloadTargets = listOf(c) },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("加入收藏夹…") },
                                                onClick = { dismiss(); favPickerItems = listOf(c) },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("外部播放器打开") },
                                                onClick = { dismiss(); Storage.openExternal(ctx, c.localUri, "video/*") },
                                            )
                                            if (c.localUri.startsWith("file://")) {
                                                DropdownMenuItem(
                                                    text = { Text("导出到系统下载") },
                                                    onClick = {
                                                        dismiss()
                                                        callApi(
                                                            "download_action",
                                                            JSONObject().put("action", "export_local").put(
                                                                "payload",
                                                                JSONObject().put("uri", c.localUri).put("name", c.title),
                                                            ),
                                                        ) { r ->
                                                            val msg = r.optJSONObject("data")?.optString("message").orEmpty()
                                                            vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "已导出到下载目录" } else r.optString("error", "导出失败"))
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                        DropdownMenuItem(
                                            text = { Text("删除记录 / 文件", color = P.err) },
                                            onClick = {
                                                dismiss()
                                                deleteWithFile = true
                                                deleteDownloadTarget = listOf(c)
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                "library" -> {
                    Column(Modifier.fillMaxSize()) {
                        // 等宽三段式切换（收藏夹 / 列表 / 历史，一屏直达、无需滑动）
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(P.chip)
                                .padding(3.dp),
                        ) {
                            listOf(
                                "favorites" to "收藏夹(${favorites.size})",
                                "watchlist" to "观看列表(${watchlist.size})",
                                "history" to "历史(${historyList.size})",
                            ).forEach { (k, lbl) ->
                                val active = librarySubTab == k
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (active) P.surface else Color.Transparent)
                                        .clickable {
                                            librarySubTab = k
                                            multiSelect = false
                                            selectedMap.clear()
                                            loadLibrary()
                                            if (k == "favorites") loadDownloads()
                                        }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        lbl,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) P.text else P.text3,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        when (librarySubTab) {
                            "watchlist" -> {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PrimaryButton("顺序播放", icon = LineIcons.Play, enabled = watchlist.isNotEmpty(), modifier = Modifier.weight(1f)) {
                                        playList("watchlist", "sequential")
                                    }
                                    OutlineButton("随机播放", modifier = Modifier.weight(1f)) { playList("watchlist", "shuffle") }
                                    if (watchlist.isNotEmpty()) {
                                        TextButton(onClick = {
                                            callApi("library_action", JSONObject().put("action", "watchlist_clear").put("payload", JSONObject())) { r ->
                                                if (r.optBoolean("ok")) r.optJSONObject("data")?.let(::applyLibrary)
                                            }
                                        }) { Text("清空", color = P.err, fontSize = 13.sp) }
                                    }
                                }
                                LibraryGrid(
                                    items = watchlist,
                                    emptyText = "观看列表为空，可在详情页或长按多选添加视频。",
                                    pluginId = source.pluginId,
                                    sourceKey = source.key,
                                    multiSelect = multiSelect,
                                    selectedMap = selectedMap,
                                    bottomPad = contentBottomPad,
                                    onOpen = {
                                        if (it.localUri.isNotEmpty() && Storage.uriExists(ctx, it.localUri)) {
                                            playLocalCards(it, watchlist, "sequential")
                                        } else {
                                            openDetail(it.id, queueOverride = watchlist, queueMode = "sequential")
                                        }
                                    },
                                    onLongPress = { multiSelect = true; selectedMap[it.id] = it },
                                )
                            }

                            "favorites" -> {
                                val activeFav = favorites.firstOrNull { it.id == activeFavId } ?: favorites.firstOrNull()
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    favorites.forEach { f ->
                                        val sel = f.id == activeFav?.id
                                        Text(
                                            "${f.name} (${f.items.size})",
                                            fontSize = 12.sp,
                                            color = if (sel) P.onAccent else P.text,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (sel) P.accent else P.surface)
                                                .border(1.dp, if (sel) P.accent else P.border, CircleShape)
                                                .clickable { activeFavId = f.id }
                                                .padding(horizontal = 11.dp, vertical = 5.dp),
                                        )
                                    }
                                    Text(
                                        "+ 新建",
                                        fontSize = 12.sp,
                                        color = P.accent,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .border(1.dp, P.accent, CircleShape)
                                            .clickable { newFavName = ""; showCreateFav = true }
                                            .padding(horizontal = 11.dp, vertical = 5.dp),
                                    )
                                }
                                if (activeFav != null) {
                                    val shownFavItems = if (favLocalOnly) activeFav.items.filter { it.downloaded || it.localUri.isNotEmpty() } else activeFav.items
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        PrimaryButton(
                                            if (favLocalOnly) "离线连播" else "顺序播放",
                                            icon = LineIcons.Play,
                                            enabled = shownFavItems.isNotEmpty(),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            playList("favorite", "sequential", activeFav.id, localOnly = favLocalOnly)
                                        }
                                        OutlineButton(if (favLocalOnly) "随机离线" else "随机") {
                                            playList("favorite", "shuffle", activeFav.id, localOnly = favLocalOnly)
                                        }
                                        FilterChipTag("仅本地", favLocalOnly) { favLocalOnly = !favLocalOnly }
                                        Box {
                                            RoundIcon(LineIcons.More, onClick = { showFavMoreMenu = true })
                                            DropdownMenu(showFavMoreMenu, { showFavMoreMenu = false }) {
                                                DropdownMenuItem(
                                                    text = { Text("目录与私密设置") },
                                                    onClick = {
                                                        showFavMoreMenu = false
                                                        favDirTarget = activeFav
                                                        favDirInput = activeFav.subfolder
                                                        favPrivateMode = when (activeFav.privateMode) {
                                                            null -> "follow"
                                                            true -> "private"
                                                            false -> "normal"
                                                        }
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("重命名收藏夹") },
                                                    onClick = {
                                                        showFavMoreMenu = false
                                                        renameFavTarget = activeFav
                                                        renameFavInput = activeFav.name
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("导出收藏夹备份") },
                                                    onClick = { showFavMoreMenu = false; exportFavLauncher.launch("plugin-favorites.json") },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("导入收藏夹备份") },
                                                    onClick = { showFavMoreMenu = false; importFavLauncher.launch(arrayOf("application/json", "*/*")) },
                                                )
                                                if (favorites.size > 1) {
                                                    DropdownMenuItem(
                                                        text = { Text("删除该收藏夹", color = P.err) },
                                                        onClick = {
                                                            showFavMoreMenu = false
                                                            callApi(
                                                                "library_action",
                                                                JSONObject().put("action", "fav_delete")
                                                                    .put("payload", JSONObject().put("favorite_id", activeFav.id)),
                                                            ) { r ->
                                                                if (r.optBoolean("ok")) {
                                                                    r.optJSONObject("data")?.let(::applyLibrary)
                                                                    vm.toast("已删除收藏夹")
                                                                }
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    LibraryGrid(
                                        items = shownFavItems,
                                        emptyText = if (favLocalOnly) "收藏夹「${activeFav.name}」还没有本地已下载视频。" else "收藏夹「${activeFav.name}」还没有视频。",
                                        pluginId = source.pluginId,
                                        sourceKey = source.key,
                                        multiSelect = multiSelect,
                                        selectedMap = selectedMap,
                                        bottomPad = contentBottomPad,
                                        onOpen = {
                                            if (it.localUri.isNotEmpty() && Storage.uriExists(ctx, it.localUri)) {
                                                playLocalCards(it, shownFavItems, "sequential")
                                            } else {
                                                openDetail(it.id, queueOverride = shownFavItems, queueMode = "sequential")
                                            }
                                        },
                                        onLongPress = { multiSelect = true; selectedMap[it.id] = it },
                                    )
                                }
                            }

                            else -> {
                                if (historyList.isNotEmpty()) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        TextButton(onClick = {
                                            callApi("library_action", JSONObject().put("action", "history_clear").put("payload", JSONObject())) { r ->
                                                if (r.optBoolean("ok")) r.optJSONObject("data")?.let(::applyLibrary)
                                            }
                                        }) { Text("清空历史", color = P.err, fontSize = 13.sp) }
                                    }
                                }
                                LibraryGrid(
                                    items = historyList,
                                    emptyText = "暂无观看历史，使用内置播放器播放后会自动记录进度。",
                                    pluginId = source.pluginId,
                                    sourceKey = source.key,
                                    multiSelect = multiSelect,
                                    selectedMap = selectedMap,
                                    bottomPad = contentBottomPad,
                                    onOpen = {
                                        if (it.localUri.isNotEmpty() && Storage.uriExists(ctx, it.localUri)) {
                                            playLocalCards(it, historyList.filter { x -> x.localUri.isNotEmpty() }, "sequential")
                                        } else {
                                            openDetail(it.id)
                                        }
                                    },
                                    onLongPress = { multiSelect = true; selectedMap[it.id] = it },
                                )
                            }
                        }
                    }
                }

                "manage" -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CardBox {
                            Text("插件专属外部目录（卸载不丢 · 推荐）", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (pluginDlTreeLabel.isNotEmpty())
                                    "当前专属外部目录：$pluginDlTreeLabel（独立于宿主保存设置；卸载应用不会丢失视频；若指向手机中已有的点号隐藏文件夹，新下载将直接存入其中，既不被图库扫描也不会生成 _.xxx）"
                                else
                                    "未指定专属外部目录。强烈推荐先在手机文件管理器里建好点号隐藏文件夹，再点下方按钮直接选中它：既能独立保存不被图库扫描、不生成 _.xxx，卸载重装 App 也不会丢失视频，且自动扫描已有视频。",
                                fontSize = 12.sp,
                                color = if (pluginDlTreeLabel.isNotEmpty()) P.ok else P.text3,
                                lineHeight = 18.sp,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryButton(
                                    if (pluginDlTreeLabel.isNotEmpty()) "更换外部目录" else "选择专属外部目录",
                                    icon = LineIcons.Folder,
                                ) { pickPluginDlTreeLauncher.launch(null) }
                                if (pluginDlTreeLabel.isNotEmpty()) {
                                    OutlineButton("取消绑定", color = P.err) {
                                        Storage.setPluginDownloadTree(ctx, source.pluginId, null)
                                        pluginDlTreeLabel = ""
                                        vm.toast("已取消插件专属外部目录绑定")
                                    }
                                }
                            }
                        }

                        CardBox {
                            Text("独立下载存储与私密模式", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                            Spacer(Modifier.height(4.dp))
                            val defaultSub = source.pluginId.trim().trimStart('.').ifEmpty { "plugin" }
                            val cleanSub = downloadSubfolder.trim().trimStart('.').ifEmpty { defaultSub }
                            val locDesc = when {
                                useAppPrivate -> "插件独立私有库（Android/data/.../Movies/$cleanSub）"
                                privateSave && Storage.tree(ctx) == null -> "插件独立私有库（自动规避系统改名 _.${cleanSub}）"
                                privateSave -> "隐藏目录（${Storage.describe(ctx)}/.$cleanSub）"
                                else -> "外部目录（${Storage.describe(ctx)}/$cleanSub）"
                            }
                            Text(
                                "当前保存位置：$locDesc。鸿蒙 / Android 11+ 在公开下载目录会强行把 .nomedia 和 .$cleanSub 改名为 _.nomedia / _.$cleanSub，因此开启私密模式时会自动保存至插件独立私有库（系统图库永不收录，支持完整分组管理与一键导出）。",
                                fontSize = 12.sp,
                                color = P.text3,
                                lineHeight = 18.sp,
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = downloadSubfolder,
                                onValueChange = { downloadSubfolder = it },
                                label = { Text("子目录名称（默认 $defaultSub）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("插件独立私有库（推荐）", fontSize = 14.sp, color = P.text)
                                    Text("独立存于 App 私有目录，图库永不扫描，支持建分组/移动/删文件（卸载应用会清除，可随时导出）", fontSize = 12.sp, color = P.text3)
                                }
                                Switch(checked = useAppPrivate, onCheckedChange = { useAppPrivate = it })
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("私密模式（鸿蒙/安卓防图库收录）", fontSize = 14.sp, color = P.text)
                                    Text("开启后默认存至插件独立私有库（不再向公开目录写入会被系统改名的 _.$cleanSub / _.nomedia）", fontSize = 12.sp, color = P.text3)
                                }
                                Switch(checked = privateSave, onCheckedChange = { privateSave = it })
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("按收藏夹再分一层子目录", fontSize = 14.sp, color = P.text)
                                    Text("从收藏夹批量下载时自动存到 <子目录>/<收藏夹名>/", fontSize = 12.sp, color = P.text3)
                                }
                                Switch(checked = perFavSubfolder, onCheckedChange = { perFavSubfolder = it })
                            }
                            if (nomediaNotice.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(nomediaNotice, fontSize = 12.sp, color = P.accent, lineHeight = 17.sp)
                            }
                            Spacer(Modifier.height(10.dp))
                            PrimaryButton("保存下载目录设置") {
                                callApi(
                                    "library_action",
                                    JSONObject().put("action", "save_settings").put(
                                        "payload",
                                        JSONObject()
                                            .put("download_subfolder", downloadSubfolder.trim())
                                            .put("per_favorite_subfolder", perFavSubfolder)
                                            .put("private_save", privateSave)
                                            .put("use_app_private", useAppPrivate),
                                    ),
                                ) { r ->
                                    if (r.optBoolean("ok")) {
                                        val d = r.optJSONObject("data")
                                        d?.let(::applyLibrary)
                                        val msg = d?.optJSONObject("settings")?.optString("nomedia_message").orEmpty()
                                        if (msg.isNotBlank()) nomediaNotice = msg
                                        vm.toast(msg.ifBlank { "已保存下载目录设置" })
                                    } else {
                                        vm.toast(r.optString("error", "保存失败"))
                                    }
                                }
                            }
                        }

                        CardBox {
                            Text("验证会话与缓存", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                statusDesc.ifBlank { if (verified) "当前验证会话有效" else "尚未验证站点会话" },
                                fontSize = 13.sp,
                                color = if (verified) P.ok else P.text3,
                            )
                            Spacer(Modifier.height(12.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryButton("重新验证站点", icon = LineIcons.Globe) { startVerify() }
                                OutlineButton("清理图片与页面缓存") {
                                    PluginThumbCache.clear()
                                    callApi("library_action", JSONObject().put("action", "clear_cache").put("payload", JSONObject())) {
                                        vm.toast("缓存已清理")
                                    }
                                }
                                OutlineButton("清除验证会话", color = P.err) {
                                    callApi("clear_session") {
                                        verified = false
                                        needVerify = true
                                        vm.toast("已清除本地验证会话")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
            }
            // 固定底部 5 标签导航栏（无需左右滑动，全部核心入口一屏直达）
            if (!multiSelect) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(P.border))
                val activeTaskCount = downloadTasks.count { it.isActive }
                val dlBadge = when {
                    activeTaskCount > 0 -> "$activeTaskCount"
                    downloadedItems.isNotEmpty() -> "${downloadedItems.size}"
                    else -> ""
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(P.surface)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val navItems = listOf(
                        Triple("home", "首页", LineIcons.Home),
                        Triple("search", "搜索", LineIcons.Search),
                        Triple("downloads", "下载", LineIcons.Download),
                        Triple("library", "片单", LineIcons.Star),
                        Triple("manage", "管理", LineIcons.Settings),
                    )
                    navItems.forEach { (key, label, icon) ->
                        val active = tab == key
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    tab = key
                                    multiSelect = false
                                    selectedMap.clear()
                                    if (key == "home" && homeSections.isEmpty() && verified) loadHome()
                                    if (key == "search" && searchItems.isEmpty() && verified) loadSearch(1)
                                    if (key == "downloads") { loadDownloads(); loadLibrary() }
                                    if (key in setOf("library", "manage")) {
                                        loadLibrary()
                                        if (key == "library") loadDownloads()
                                    }
                                }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box {
                                LIcon(icon, if (active) P.accent else P.text3, 20.dp)
                                if (key == "downloads" && dlBadge.isNotEmpty()) {
                                    Text(
                                        dlBadge,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .clip(CircleShape)
                                            .background(if (activeTaskCount > 0) P.accent else P.primary)
                                            .padding(horizontal = 4.dp, vertical = 0.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                label,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) P.accent else P.text3,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            }
        }

        // 底部悬浮多选批量操作栏（不挤压列表布局）
        if (multiSelect && detailId == null) {
            val activeTabKey = if (tab == "library") librarySubTab else tab
            val activeItems = when (activeTabKey) {
                "home" -> homeSections.flatMap { it.items }
                "search" -> searchItems
                "downloads" -> when (activeDlGroup) {
                    "" -> downloadedItems
                    "__root__" -> downloadedItems.filter { it.group.isEmpty() }
                    else -> downloadedItems.filter { it.group == activeDlGroup }
                }
                "watchlist" -> watchlist
                "favorites" -> {
                    val fItems = favorites.firstOrNull { it.id == activeFavId }?.items.orEmpty()
                    if (favLocalOnly) fItems.filter { it.downloaded || it.localUri.isNotEmpty() } else fItems
                }
                "history" -> historyList
                else -> emptyList()
            }
            val picked = selectedMap.values.toList()
            val curFav = if (activeTabKey == "favorites") favorites.firstOrNull { it.id == activeFavId } else null
            val curFavName = curFav?.name.orEmpty()
            val curFavId = curFav?.id.orEmpty()

            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(18.dp),
                color = P.surface,
                border = BorderStroke(1.dp, P.borderStrong),
                shadowElevation = 8.dp,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("已选 ${picked.size} 项", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.text, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            if (selectedMap.size >= activeItems.size) selectedMap.clear()
                            else activeItems.forEach { selectedMap[it.id] = it }
                        }) {
                            Text(if (selectedMap.size >= activeItems.size && activeItems.isNotEmpty()) "全不选" else "全选", fontSize = 13.sp, color = P.accent)
                        }
                        TextButton(onClick = { multiSelect = false; selectedMap.clear() }) {
                            Text("取消", fontSize = 13.sp, color = P.text3)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box {
                            PrimaryButton("批量下载", enabled = picked.isNotEmpty()) { showBatchDownloadMenu = true }
                            DropdownMenu(showBatchDownloadMenu, { showBatchDownloadMenu = false }) {
                                listOf("最高画质" to 0, "1080p" to 1080, "720p" to 720, "480p" to 480).forEach { (label, h) ->
                                    DropdownMenuItem(
                                        text = { Text("下载 $label") },
                                        onClick = {
                                            showBatchDownloadMenu = false
                                            submitDownload(picked, if (h > 0) h else null, autoDownload = true, favName = curFavName, favId = curFavId)
                                        },
                                    )
                                }
                            }
                        }
                        OutlineButton("加入解析") { submitDownload(picked, null, autoDownload = false, favName = curFavName, favId = curFavId) }
                        OutlineButton("加入列表") {
                            val arr = JSONArray()
                            picked.forEach { arr.put(it.toJson()) }
                            callApi("library_action", JSONObject().put("action", "watchlist_add").put("payload", JSONObject().put("items", arr))) { r ->
                                if (r.optBoolean("ok")) {
                                    r.optJSONObject("data")?.let(::applyLibrary)
                                    vm.toast("已加入 ${picked.size} 项到观看列表")
                                    multiSelect = false
                                    selectedMap.clear()
                                }
                            }
                        }
                        OutlineButton("收藏夹") { if (picked.isNotEmpty()) favPickerItems = picked }
                        if (tab == "downloads" && picked.isNotEmpty()) {
                            OutlineButton("移至分组") { moveDownloadTargets = picked }
                        }
                        if (tab == "downloads" && picked.size == 1 && picked[0].exists && picked[0].localUri.isNotEmpty()) {
                            OutlineButton("外部播放") { Storage.openExternal(ctx, picked[0].localUri, "video/*") }
                            if (picked[0].localUri.startsWith("file://")) {
                                OutlineButton("导出到下载") {
                                    val one = picked[0]
                                    callApi(
                                        "download_action",
                                        JSONObject().put("action", "export_local").put(
                                            "payload",
                                            JSONObject().put("uri", one.localUri).put("name", one.title),
                                        ),
                                    ) { r ->
                                        val msg = r.optJSONObject("data")?.optString("message").orEmpty()
                                        vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "已导出到下载目录" } else r.optString("error", "导出失败"))
                                    }
                                }
                            }
                        }
                        if (tab == "downloads" && picked.isNotEmpty()) {
                            OutlineButton("删除", color = P.err) {
                                deleteWithFile = true
                                deleteDownloadTarget = picked
                            }
                        }
                        if (activeTabKey in setOf("watchlist", "favorites", "history") && picked.isNotEmpty()) {
                            OutlineButton("移除", color = P.err) {
                                val ids = JSONArray()
                                picked.forEach { ids.put(it.id) }
                                val act = when (activeTabKey) {
                                    "watchlist" -> "watchlist_remove"
                                    "favorites" -> "fav_remove"
                                    else -> "history_remove"
                                }
                                val payload = JSONObject().put("ids", ids)
                                if (activeTabKey == "favorites") payload.put("favorite_id", activeFavId)
                                callApi("library_action", JSONObject().put("action", act).put("payload", payload)) { r ->
                                    if (r.optBoolean("ok")) {
                                        r.optJSONObject("data")?.let(::applyLibrary)
                                        multiSelect = false
                                        selectedMap.clear()
                                        vm.toast("已移除 ${picked.size} 项")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 指定页跳转弹窗
    if (showPageJump) {
        PluginAlertDialog(
            title = "跳转到指定页",
            body = "请输入页码（1 ~ $searchTotalPages）：",
            confirm = "跳转",
            dismiss = "取消",
            extra = {
                OutlinedTextField(
                    value = pageJumpInput,
                    onValueChange = { pageJumpInput = it.filter(Char::isDigit) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            },
            onConfirm = {
                val p = pageJumpInput.toIntOrNull()?.coerceIn(1, searchTotalPages.coerceAtLeast(1)) ?: searchPage
                showPageJump = false
                loadSearch(p)
            },
            onDismiss = { showPageJump = false },
        )
    }

    // 新建收藏夹弹窗
    if (showCreateFav) {
        PluginAlertDialog(
            title = "新建收藏夹",
            body = "请输入收藏夹名称：",
            confirm = "创建",
            dismiss = "取消",
            extra = {
                OutlinedTextField(
                    value = newFavName,
                    onValueChange = { newFavName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            },
            onConfirm = {
                val n = newFavName.trim()
                showCreateFav = false
                if (n.isNotEmpty()) {
                    callApi("library_action", JSONObject().put("action", "fav_create").put("payload", JSONObject().put("name", n))) { r ->
                        if (r.optBoolean("ok")) {
                            r.optJSONObject("data")?.let(::applyLibrary)
                            vm.toast("已新建收藏夹「$n」")
                        }
                    }
                }
            },
            onDismiss = { showCreateFav = false },
        )
    }

    // 重命名收藏夹弹窗
    renameFavTarget?.let { target ->
        PluginAlertDialog(
            title = "重命名收藏夹",
            body = "输入新的名称：",
            confirm = "保存",
            dismiss = "取消",
            extra = {
                OutlinedTextField(
                    value = renameFavInput,
                    onValueChange = { renameFavInput = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            },
            onConfirm = {
                val n = renameFavInput.trim()
                val fid = target.id
                renameFavTarget = null
                if (n.isNotEmpty()) {
                    callApi(
                        "library_action",
                        JSONObject().put("action", "fav_rename").put("payload", JSONObject().put("favorite_id", fid).put("name", n)),
                    ) { r ->
                        if (r.optBoolean("ok")) {
                            r.optJSONObject("data")?.let(::applyLibrary)
                            vm.toast("已重命名为「$n」")
                        }
                    }
                }
            },
            onDismiss = { renameFavTarget = null },
        )
    }

    // 收藏夹目录设置弹窗
    favDirTarget?.let { target ->
        PluginAlertDialog(
            title = "收藏夹目录设置",
            body = "目录名留空时使用全局设置；未开启独立私有库时，「私密」会存为点号隐藏目录（如 .精选），以适配鸿蒙/安卓相册隐藏。",
            confirm = "保存",
            dismiss = "取消",
            extra = {
                Column {
                    OutlinedTextField(
                        value = favDirInput,
                        onValueChange = { favDirInput = it },
                        label = { Text("自定义目录名（留空用全局设置）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChipTag("跟随全局", favPrivateMode == "follow") { favPrivateMode = "follow" }
                        FilterChipTag("私密隐藏", favPrivateMode == "private") { favPrivateMode = "private" }
                        FilterChipTag("普通", favPrivateMode == "normal") { favPrivateMode = "normal" }
                    }
                }
            },
            onConfirm = {
                val fid = target.id
                val dir = favDirInput.trim()
                val priv: Any = when (favPrivateMode) {
                    "private" -> true
                    "normal" -> false
                    else -> JSONObject.NULL
                }
                favDirTarget = null
                callApi(
                    "library_action",
                    JSONObject().put("action", "fav_settings").put(
                        "payload",
                        JSONObject()
                            .put("favorite_id", fid)
                            .put("subfolder", dir)
                            .put("private", priv),
                    ),
                ) { r ->
                    if (r.optBoolean("ok")) {
                        r.optJSONObject("data")?.let(::applyLibrary)
                        vm.toast("已保存收藏夹目录设置")
                    } else {
                        vm.toast(r.optString("error", "保存失败"))
                    }
                }
            },
            onDismiss = { favDirTarget = null },
        )
    }

    // 加入收藏夹选择弹窗
    favPickerItems?.let { targetItems ->
        val checked = remember(targetItems) { mutableStateListOf<String>() }
        LaunchedEffect(targetItems) {
            if (targetItems.size == 1) {
                val id = targetItems[0].id
                favorites.forEach { f -> if (f.items.any { it.id == id }) checked.add(f.id) }
            } else if (favorites.isNotEmpty()) {
                checked.add(favorites[0].id)
            }
        }
        PluginAlertDialog(
            title = "选择收藏夹（${targetItems.size} 项）",
            body = "勾选要加入的收藏夹：",
            confirm = "确定",
            dismiss = "取消",
            extra = {
                Column(Modifier.padding(top = 6.dp)) {
                    favorites.forEach { f ->
                        val isOn = f.id in checked
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { if (isOn) checked.remove(f.id) else checked.add(f.id) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = isOn, onCheckedChange = { if (it) checked.add(f.id) else checked.remove(f.id) })
                            Text("${f.name} (${f.items.size})", fontSize = 14.sp, color = P.text)
                        }
                    }
                }
            },
            onConfirm = {
                val itemsArr = JSONArray()
                targetItems.forEach { itemsArr.put(it.toJson()) }
                val favIdsArr = JSONArray()
                checked.forEach { favIdsArr.put(it) }
                favPickerItems = null
                callApi(
                    "library_action",
                    JSONObject().put("action", "fav_add").put(
                        "payload",
                        JSONObject().put("favorite_ids", favIdsArr).put("items", itemsArr),
                    ),
                ) { r ->
                    if (r.optBoolean("ok")) {
                        r.optJSONObject("data")?.let(::applyLibrary)
                        vm.toast("已更新收藏夹")
                        multiSelect = false
                        selectedMap.clear()
                    }
                }
            },
            onDismiss = { favPickerItems = null },
        )
    }

    // 删除本地下载记录 / 文件确认弹窗
    deleteDownloadTarget?.let { targets ->
        PluginAlertDialog(
            title = "删除下载记录（${targets.size} 项）",
            body = "确定从下载记录中移除所选视频？",
            confirm = "删除",
            dismiss = "取消",
            danger = true,
            extra = {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { deleteWithFile = !deleteWithFile }
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = deleteWithFile, onCheckedChange = { deleteWithFile = it })
                    Text("同时删除手机上的本地视频文件", fontSize = 13.sp, color = P.err)
                }
            },
            onConfirm = {
                val ids = JSONArray()
                targets.forEach { if (it.recordId > 0L) ids.put(it.recordId) }
                val withFile = deleteWithFile
                deleteDownloadTarget = null
                callApi(
                    "download_action",
                    JSONObject()
                        .put("action", "delete_downloads")
                        .put("payload", JSONObject().put("record_ids", ids).put("delete_file", withFile)),
                ) { r ->
                    if (r.optBoolean("ok")) {
                        vm.toast(if (withFile) "已删除记录与本地文件" else "已移除下载记录")
                        multiSelect = false
                        selectedMap.clear()
                        loadDownloads()
                        loadLibrary()
                    } else {
                        vm.toast(r.optString("error", "删除失败"))
                    }
                }
            },
            onDismiss = { deleteDownloadTarget = null },
        )
    }

    // 新建本地分组弹窗
    if (showCreateGroup) {
        PluginAlertDialog(
            title = "新建本地下载分组",
            body = "输入分组文件夹名称（将在插件独立私有库中创建对应子目录）：",
            confirm = "创建",
            dismiss = "取消",
            extra = {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            },
            onConfirm = {
                val n = newGroupName.trim()
                showCreateGroup = false
                if (n.isNotEmpty()) {
                    callApi(
                        "download_action",
                        JSONObject().put("action", "group_create").put("payload", JSONObject().put("name", n)),
                    ) { r ->
                        val msg = r.optJSONObject("data")?.optString("message").orEmpty()
                        vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "已创建分组「$n」" } else r.optString("error", "创建失败"))
                        loadDownloads()
                    }
                }
            },
            onDismiss = { showCreateGroup = false },
        )
    }

    // 重命名本地分组弹窗
    renameGroupTarget?.let { oldName ->
        PluginAlertDialog(
            title = "重命名分组「$oldName」",
            body = "重命名后分组内所有视频记录会自动更新路径：",
            confirm = "保存",
            dismiss = "取消",
            extra = {
                OutlinedTextField(
                    value = renameGroupInput,
                    onValueChange = { renameGroupInput = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            },
            onConfirm = {
                val nn = renameGroupInput.trim()
                renameGroupTarget = null
                if (nn.isNotEmpty() && nn != oldName) {
                    callApi(
                        "download_action",
                        JSONObject().put("action", "group_rename").put(
                            "payload",
                            JSONObject().put("name", oldName).put("new_name", nn),
                        ),
                    ) { r ->
                        val msg = r.optJSONObject("data")?.optString("message").orEmpty()
                        vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "已重命名为「$nn」" } else r.optString("error", "重命名失败"))
                        if (r.optBoolean("ok")) activeDlGroup = nn
                        loadDownloads()
                    }
                }
            },
            onDismiss = { renameGroupTarget = null },
        )
    }

    // 删除本地分组弹窗
    deleteGroupTarget?.let { gName ->
        PluginAlertDialog(
            title = "删除分组「$gName」",
            body = "默认会将该分组中的视频安全移回根目录；勾选下方选项可连同视频文件一起删除。",
            confirm = "删除",
            dismiss = "取消",
            danger = true,
            extra = {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { deleteGroupWithFiles = !deleteGroupWithFiles }
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = deleteGroupWithFiles, onCheckedChange = { deleteGroupWithFiles = it })
                    Text("同时删除该分组内的全部本地视频文件", fontSize = 13.sp, color = P.err)
                }
            },
            onConfirm = {
                val withFiles = deleteGroupWithFiles
                deleteGroupTarget = null
                callApi(
                    "download_action",
                    JSONObject().put("action", "group_delete").put(
                        "payload",
                        JSONObject().put("name", gName).put("delete_files", withFiles),
                    ),
                ) { r ->
                    val msg = r.optJSONObject("data")?.optString("message").orEmpty()
                    vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "已删除分组" } else r.optString("error", "删除失败"))
                    activeDlGroup = ""
                    loadDownloads()
                }
            },
            onDismiss = { deleteGroupTarget = null },
        )
    }

    // 移动已下载视频到分组弹窗
    moveDownloadTargets?.let { targets ->
        var chosenGroup by remember(targets) { mutableStateOf("") }
        PluginAlertDialog(
            title = "移至本地分组（${targets.size} 项）",
            body = "选择目标分组（支持直接将公开目录视频迁入私有库分组）：",
            confirm = "移动",
            dismiss = "取消",
            extra = {
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChipTag("未分组（根目录）", chosenGroup == "") { chosenGroup = "" }
                        localGroups.forEach { g ->
                            FilterChipTag(g.name, chosenGroup == g.name) { chosenGroup = g.name }
                        }
                    }
                }
            },
            onConfirm = {
                val ids = JSONArray()
                targets.forEach { if (it.recordId > 0L) ids.put(it.recordId) }
                val dest = chosenGroup
                moveDownloadTargets = null
                callApi(
                    "download_action",
                    JSONObject().put("action", "move_downloads").put(
                        "payload",
                        JSONObject().put("record_ids", ids).put("group", dest),
                    ),
                ) { r ->
                    val msg = r.optJSONObject("data")?.optString("message").orEmpty()
                    vm.toast(if (r.optBoolean("ok")) msg.ifBlank { "已移动所选视频" } else r.optString("error", "移动失败"))
                    multiSelect = false
                    selectedMap.clear()
                    loadDownloads()
                }
            },
            onDismiss = { moveDownloadTargets = null },
        )
    }
}

private fun toggleSelect(map: MutableMap<String, MediaCardItem>, item: MediaCardItem) {
    if (item.id in map) map.remove(item.id) else map[item.id] = item
}

@Composable
private fun CompactToolChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(P.chip)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(icon, tint, 14.dp)
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FilterChipTag(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 12.sp,
        color = if (active) P.onAccent else P.text2,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) P.accent else P.chip)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun ErrorCard(msg: String, onRetry: () -> Unit, onVerify: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        CardBox {
            Text("加载失败", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = P.err)
            Spacer(Modifier.height(6.dp))
            Text(msg, fontSize = 13.sp, color = P.text2, lineHeight = 19.sp)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("重试", onClick = onRetry)
                OutlineButton("重新验证", onClick = onVerify)
            }
        }
    }
}

@Composable
private fun LibraryGrid(
    items: List<MediaCardItem>,
    emptyText: String,
    pluginId: String,
    sourceKey: String,
    multiSelect: Boolean,
    selectedMap: MutableMap<String, MediaCardItem>,
    bottomPad: androidx.compose.ui.unit.Dp,
    onOpen: (MediaCardItem) -> Unit,
    onLongPress: (MediaCardItem) -> Unit,
) {
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(emptyText, fontSize = 14.sp, color = P.text3)
        }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items.chunked(2), key = { row -> "lib-${row.joinToString("-") { it.id }}" }) { pair ->
            CardPairRow(
                pair = pair,
                pluginId = pluginId,
                sourceKey = sourceKey,
                multiSelect = multiSelect,
                selectedIds = selectedMap.keys,
                onCardClick = { c ->
                    if (multiSelect) toggleSelect(selectedMap, c) else onOpen(c)
                },
                onCardLongClick = onLongPress,
            )
        }
    }
}

@Composable
private fun CardPairRow(
    pair: List<MediaCardItem>,
    pluginId: String,
    sourceKey: String,
    multiSelect: Boolean,
    selectedIds: Set<String>,
    onCardClick: (MediaCardItem) -> Unit,
    onCardLongClick: (MediaCardItem) -> Unit,
    cardMenuBuilder: (@Composable (MediaCardItem, () -> Unit) -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        pair.forEach { card ->
            MediaCardView(
                card = card,
                pluginId = pluginId,
                sourceKey = sourceKey,
                multiSelect = multiSelect,
                selected = card.id in selectedIds,
                modifier = Modifier.weight(1f),
                onClick = { onCardClick(card) },
                onLongClick = { onCardLongClick(card) },
                menuBuilder = if (cardMenuBuilder != null) { dismiss -> cardMenuBuilder(card, dismiss) } else null,
            )
        }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaCardView(
    card: MediaCardItem,
    pluginId: String,
    sourceKey: String,
    multiSelect: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    menuBuilder: (@Composable (() -> Unit) -> Unit)? = null,
) {
    var showMenu by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = P.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) P.accent else P.border),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(P.subtle)) {
                PluginThumb(pluginId, sourceKey, card.cover, Modifier.fillMaxSize(), localUri = card.localUri)
                if (card.recordId > 0L && !card.exists) {
                    Text(
                        "文件丢失",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFFEE2E2),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xD9991B1B))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                } else if (card.downloaded || card.localUri.isNotEmpty()) {
                    Text(
                        if (card.localQuality.isNotBlank()) "本地·${card.localQuality}" else "本地",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFDCFCE7),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xD9166534))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                if (card.group.isNotEmpty() && !multiSelect) {
                    Text(
                        card.group,
                        fontSize = 10.sp,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                if (card.duration.isNotEmpty()) {
                    Text(
                        card.duration,
                        fontSize = 10.sp,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.7f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (multiSelect) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(7.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (selected) P.accent else Color.Black.copy(alpha = 0.45f))
                            .border(1.5.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) LIcon(LineIcons.Check, Color.White, 13.dp)
                    }
                }
            }
            Column(Modifier.padding(start = 9.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)) {
                Text(
                    card.title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = P.text,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(3.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val sub = card.progressText.ifBlank { card.subtitle }
                    Text(
                        sub,
                        fontSize = 11.sp,
                        color = P.text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (menuBuilder != null && !multiSelect) {
                        Box {
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .clickable { showMenu = true }
                                    .padding(4.dp),
                            ) {
                                LIcon(LineIcons.More, P.text3, 15.dp)
                            }
                            DropdownMenu(showMenu, { showMenu = false }) {
                                menuBuilder { showMenu = false }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun extractLocalVideoThumb(ctx: android.content.Context, rawUri: String): ImageBitmap? {
    val s = rawUri.trim()
    if (s.isEmpty()) return null
    val mmr = MediaMetadataRetriever()
    return try {
        val u = Uri.parse(s)
        when (u.scheme?.lowercase()) {
            null, "" -> {
                if (!File(s).isFile) return null
                mmr.setDataSource(s)
            }
            "file" -> {
                val p = u.path ?: return null
                if (!File(p).isFile) return null
                mmr.setDataSource(p)
            }
            else -> mmr.setDataSource(ctx, u)
        }
        val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val timeUs = when {
            durMs > 15_000L -> (durMs * 100L).coerceAtMost(30_000_000L) // 约 10% 处，避免黑屏片头
            durMs > 2_000L -> 1_500_000L
            else -> 0L
        }
        val bmp: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            mmr.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 300)
                ?: mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } else {
            mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
        bmp?.let { raw ->
            val scaled = if (raw.width > 540) {
                val h = ((raw.height.toFloat() / raw.width.toFloat()) * 480f).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(raw, 480, h, true).also { if (it !== raw) raw.recycle() }
            } else {
                raw
            }
            scaled.asImageBitmap()
        }
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { mmr.release() }
    }
}

@Composable
private fun PluginThumb(
    pluginId: String,
    sourceKey: String,
    url: String,
    modifier: Modifier = Modifier,
    localUri: String = "",
) {
    val ctx = LocalContext.current
    val cacheKey = "$pluginId:$sourceKey:$url|$localUri"
    var bmp by remember(cacheKey) { mutableStateOf(PluginThumbCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (bmp != null || (url.isBlank() && localUri.isBlank())) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            var img: ImageBitmap? = null
            if (url.isNotBlank()) {
                img = runCatching {
                    val bytes = PyBridge.pluginsMediaImage(pluginId, sourceKey, url)
                    if (bytes.isNotEmpty()) BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() else null
                }.getOrNull()
            }
            if (img == null && localUri.isNotBlank()) {
                img = extractLocalVideoThumb(ctx, localUri)
            }
            img
        }
        if (loaded != null) {
            PluginThumbCache.put(cacheKey, loaded)
            bmp = loaded
        }
    }
    if (bmp != null) {
        Image(
            bitmap = bmp!!,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(modifier.background(P.subtle), contentAlignment = Alignment.Center) {
            LIcon(LineIcons.Film, P.text4, 24.dp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailContent(
    pluginId: String,
    sourceKey: String,
    loading: Boolean,
    error: String,
    data: JSONObject?,
    onRetry: () -> Unit,
    onVerify: () -> Unit,
    onPlay: (JSONObject) -> Unit,
    onExternal: (String) -> Unit,
    onDownload: (MediaCardItem, Int?, Boolean) -> Unit,
    onToggleWatchlist: (MediaCardItem, Boolean) -> Unit,
    onPickFavorites: (MediaCardItem) -> Unit,
    onTagClick: (String) -> Unit,
    onOpenRelated: (String) -> Unit,
) {
    if (loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = P.brand) }
        return
    }
    if (error.isNotEmpty() || data == null) {
        ErrorCard(error.ifBlank { "加载详情失败" }, onRetry = onRetry, onVerify = onVerify)
        return
    }

    val card = MediaCardItem(
        id = data.optString("id"),
        title = data.optString("title"),
        cover = data.optString("cover"),
        subtitle = data.optString("author"),
        duration = data.optString("duration"),
        watchUrl = data.optString("watch_url"),
    )
    val inWatchlist = data.optBoolean("in_watchlist")
    val resumePos = data.optDouble("resume_pos", 0.0)
    val streamsArr = data.optJSONArray("streams") ?: JSONArray()
    val tagsArr = data.optJSONArray("tags") ?: JSONArray()
    val related = parseCardArray(data.optJSONArray("related"))

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 封面 + 居中播放三角（点击进入内置播放器，手动起播）
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black)
                .clickable { onPlay(data) },
        ) {
            PluginThumb(pluginId, sourceKey, card.cover, Modifier.fillMaxSize(), localUri = data.optString("local_uri"))
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.62f)),
                contentAlignment = Alignment.Center,
            ) {
                LIcon(LineIcons.Play, Color.White, 30.dp)
            }
            if (resumePos >= 3.0) {
                val m = (resumePos.toInt()) / 60
                val s = (resumePos.toInt()) % 60
                Text(
                    "上次看到 %02d:%02d".format(m, s),
                    fontSize = 11.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        Text(card.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = P.text, lineHeight = 24.sp)
        val author = data.optString("author")
        if (author.isNotEmpty()) {
            Text(author, fontSize = 13.sp, color = P.text3)
        }

        // 操作按钮
        val hasLocal = (streamsArr.length() > 0 && streamsArr.optJSONObject(0)?.optBoolean("is_local", false) == true) ||
            data.optString("local_uri").isNotEmpty()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(if (hasLocal) "本地离线播放" else "内置播放", icon = LineIcons.Play) { onPlay(data) }
            if (streamsArr.length() > 0) {
                val firstUrl = streamsArr.optJSONObject(0)?.optString("url").orEmpty()
                if (firstUrl.isNotEmpty()) OutlineButton("外部播放", icon = LineIcons.External) { onExternal(firstUrl) }
            }
            OutlineButton(if (inWatchlist) "移出列表" else "加入列表") { onToggleWatchlist(card, inWatchlist) }
            OutlineButton("收藏夹", icon = LineIcons.Star) { onPickFavorites(card) }
        }

        // 清晰度下载区
        CardBox {
            Text("原生下载", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.text)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 0 until streamsArr.length()) {
                    val s = streamsArr.optJSONObject(i) ?: continue
                    val h = s.optInt("height", 0)
                    val label = s.optString("label").ifBlank { if (h > 0) "${h}p" else "默认" }
                    PrimaryButton("下载 $label", icon = LineIcons.Download) {
                        onDownload(card, if (h > 0) h else null, true)
                    }
                }
                OutlineButton("加入解析") { onDownload(card, null, false) }
            }
        }

        val desc = data.optString("description")
        if (desc.isNotEmpty()) {
            CardBox {
                Text("简介", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                Spacer(Modifier.height(4.dp))
                Text(desc, fontSize = 13.sp, color = P.text2, lineHeight = 19.sp)
            }
        }

        if (tagsArr.length() > 0) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0 until tagsArr.length()) {
                    val t = tagsArr.optString(i).trim()
                    if (t.isNotEmpty()) {
                        FilterChipTag(t, active = false) { onTagClick(t) }
                    }
                }
            }
        }

        if (related.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("相关推荐", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = P.text)
            related.chunked(2).forEach { pair ->
                CardPairRow(
                    pair = pair,
                    pluginId = pluginId,
                    sourceKey = sourceKey,
                    multiSelect = false,
                    selectedIds = emptySet(),
                    onCardClick = { onOpenRelated(it.id) },
                    onCardLongClick = {},
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
