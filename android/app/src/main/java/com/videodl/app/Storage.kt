package com.videodl.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/**
 * 保存到手机的「下载/链接解析下载器」文件夹（Android 10+ 不需要存储权限）。网盘文件在里面的「网盘」文件夹。
 *
 * 保存位置（设置 → 下载 →「保存位置」，存在 settings 的 save_location / save_tree / save_hide）：
 *  - download（默认）：「下载/链接解析下载器」，图文在相册「图片/链接解析下载器」；
 *  - movies：视频存「影片/链接解析下载器」（个别手机的相册不显示「下载」里的视频），其余同默认；
 *  - tree：用户自己选的文件夹（系统文件夹授权，可以选「.」开头的隐藏文件夹），视频、字幕、图文、封面都放这里；
 *    save_hide 开着时文件夹里放 .nomedia，相册不显示。
 * 网盘、磁力、Telegram 是 Go 引擎直接写文件，还在「下载/链接解析下载器」里（帮助里写明了）。
 */
object Storage {
    const val FOLDER = "链接解析下载器"
    const val DANMAKU_FOLDER = "弹幕数据"
    const val SUBS_FOLDER = "字幕"          // 主文件夹里只放视频（用户要求）

    /** 存好的文件真正叫什么：重名的时候系统会加「 (1)」。问不到是 null */
    fun nameOf(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** 字幕文件的 (名字, 类型)：「标题.zh-CN.srt」。歌词和歌曲同名，播放器才认。有的网站只给 VTT，类型要跟着扩展名走（见 mimeOf） */
    internal fun subtitleFile(base: String, lang: String, ext: String) =
        (if (ext == "lrc") "$base.lrc" else "$base.$lang.$ext") to mimeOf(ext)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun location(ctx: Context): String = prefs(ctx).getString("save_location", "download") ?: "download"

    /** 自己选的文件夹（选了「自选文件夹」、而且还有写权限时）；否则 null（存到默认位置） */
    fun tree(ctx: Context): Uri? {
        if (location(ctx) != "tree") return null
        val s = prefs(ctx).getString("save_tree", "").orEmpty()
        if (s.isEmpty()) return null
        val u = Uri.parse(s)
        return u.takeIf { ctx.contentResolver.persistedUriPermissions.any { p -> p.uri == u && p.isWritePermission } }
    }

    /** 选好文件夹后：记住授权（重启手机也有效），放掉以前选的那个（保留插件自定义扫描目录授权） */
    fun chooseTree(ctx: Context, uri: Uri) {
        val r = ctx.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        r.takePersistableUriPermission(uri, flags)
        val keepScanUris = allPluginScanUriStrings(ctx)
        r.persistedUriPermissions
            .filter { it.uri != uri && it.uri.toString() !in keepScanUris }
            .forEach { runCatching { r.releasePersistableUriPermission(it.uri, flags) } }
        prefs(ctx).edit().putString("save_tree", uri.toString()).putString("save_location", "tree").apply()
        applyHide(ctx)
    }

    private fun pluginScanPrefs(ctx: Context) = ctx.getSharedPreferences("plugin_scan_dirs", Context.MODE_PRIVATE)
    private fun pluginDlTreePrefs(ctx: Context) = ctx.getSharedPreferences("plugin_download_trees", Context.MODE_PRIVATE)

    private fun allPluginScanUriStrings(ctx: Context): Set<String> {
        val out = HashSet<String>()
        pluginScanPrefs(ctx).all.values.forEach { v ->
            val raw = v as? String ?: return@forEach
            runCatching {
                val arr = org.json.JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val u = arr.optJSONObject(i)?.optString("uri").orEmpty()
                    if (u.isNotEmpty()) out.add(u)
                }
            }
        }
        pluginDlTreePrefs(ctx).all.values.forEach { v ->
            val raw = v as? String ?: return@forEach
            if (raw.isNotEmpty()) out.add(raw)
        }
        return out
    }

    /** 插件专属外部下载目录（经 SAF OpenDocumentTree 授权，如已有 .xxx 隐藏文件夹；卸载应用不丢视频、不生成 _.xxx）。 */
    fun pluginDownloadTree(ctx: Context, pluginId: String): Uri? {
        if (pluginId.isBlank()) return null
        val s = pluginDlTreePrefs(ctx).getString(pluginId, "").orEmpty()
        if (s.isEmpty()) return null
        val u = Uri.parse(s)
        return u.takeIf { ctx.contentResolver.persistedUriPermissions.any { p -> p.uri == u && p.isWritePermission } }
    }

    fun pluginDownloadTreeLabel(ctx: Context, pluginId: String): String =
        pluginDownloadTree(ctx, pluginId)?.let(::treeLabel).orEmpty()

    fun setPluginDownloadTree(ctx: Context, pluginId: String, uri: Uri?): String {
        if (pluginId.isBlank()) return ""
        if (uri == null) {
            pluginDlTreePrefs(ctx).edit().remove(pluginId).apply()
            return ""
        }
        val r = ctx.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        r.takePersistableUriPermission(uri, flags)
        pluginDlTreePrefs(ctx).edit().putString(pluginId, uri.toString()).apply()
        // 同步加入该插件的扫描目录，确保目录内已有视频可立即被扫描导入
        addPluginScanDir(ctx, pluginId, uri)
        return treeLabel(uri)
    }

    /** 列出插件已添加的自定义扫描目录（仅返回仍保有系统读取授权的目录）。 */
    fun listPluginScanDirs(ctx: Context, pluginId: String): List<Pair<String, String>> {
        val raw = pluginScanPrefs(ctx).getString(pluginId, "[]").orEmpty()
        val persisted = ctx.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()
        return buildList {
            runCatching {
                val arr = org.json.JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("uri").trim()
                    val lbl = o.optString("label").trim().ifBlank { treeLabel(Uri.parse(u)) }
                    if (u.isNotEmpty() && u in persisted) add(u to lbl)
                }
            }
        }
    }

    /** 添加一个自定义扫描目录（经 SAF OpenDocumentTree 持久化读写授权，支持点号隐藏目录与文件管理器移入的文件）。 */
    fun addPluginScanDir(ctx: Context, pluginId: String, uri: Uri): Pair<String, String> {
        val r = ctx.contentResolver
        val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { r.takePersistableUriPermission(uri, rwFlags) }
            .onFailure { runCatching { r.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        val uStr = uri.toString()
        val label = treeLabel(uri)
        val existing = listPluginScanDirs(ctx, pluginId).filterNot { it.first == uStr } + (uStr to label)
        val arr = org.json.JSONArray()
        existing.forEach { (u, lbl) -> arr.put(org.json.JSONObject().put("uri", u).put("label", lbl)) }
        pluginScanPrefs(ctx).edit().putString(pluginId, arr.toString()).apply()
        return uStr to label
    }

    /** 移除一个已添加的自定义扫描目录。 */
    fun removePluginScanDir(ctx: Context, pluginId: String, uriStr: String) {
        val keep = listPluginScanDirs(ctx, pluginId).filterNot { it.first == uriStr }
        val arr = org.json.JSONArray()
        keep.forEach { (u, lbl) -> arr.put(org.json.JSONObject().put("uri", u).put("label", lbl)) }
        pluginScanPrefs(ctx).edit().putString(pluginId, arr.toString()).apply()
    }

    /** 给用户看的文件夹名：「内部存储/Movies/.私密」「SD 卡/视频」 */
    fun treeLabel(tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrDefault("")
        val vol = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        val root = when {
            vol == "primary" -> "内部存储"
            vol.isEmpty() || tree.authority != "com.android.externalstorage.documents" -> ""
            else -> "SD 卡"
        }
        return listOf(root, path).filter { it.isNotEmpty() }.joinToString("/").ifEmpty { "选的文件夹" }
    }

    /** 视频现在存在哪（给用户看）：「下载/链接解析下载器」「影片/链接解析下载器」「内部存储/Movies/.私密」 */
    fun describe(ctx: Context, video: Boolean = true): String = tree(ctx)?.let { treeLabel(it) } ?: folder(location(ctx), video)

    /** 选了「影片」的，只有视频放那里，声音还在「下载」（见 saveMedia） */
    internal fun folder(location: String, video: Boolean) = (if (location == "movies" && video) "影片" else "下载") + "/$FOLDER"

    /** 字幕、弹幕数据存在哪（给用户看，见 saveExtra） */
    fun describeExtra(ctx: Context, subfolder: String): String = (tree(ctx)?.let { treeLabel(it) } ?: "下载/$FOLDER") + "/$subfolder"

    /** 图文帖的图片存在哪（给用户看） */
    fun describePictures(ctx: Context): String = tree(ctx)?.let { treeLabel(it) } ?: "相册「$FOLDER」"

    // 同一个文档地址可以换成另一份文件。只认本软件创建且没有变过的空文件。
    private fun markerIdentity(r: ContentResolver, uri: Uri): String? =
        r.openFileDescriptor(uri, "r")?.use {
            val s = Os.fstat(it.fileDescriptor)
            if (!OsConstants.S_ISREG(s.st_mode) || s.st_ino == 0L || s.st_size != 0L) null
            else "$uri/${s.st_dev}/${s.st_ino}/${s.st_ctim.tv_sec}/${s.st_ctim.tv_nsec}"
        }

    internal fun syncMarker(hide: Boolean, mine: String?, exists: Boolean, create: () -> String?,
                            current: () -> String?, remove: () -> Boolean): String? {
        if (!exists) return if (hide) create() else null
        if (mine == null || current() != mine) return null
        return if (!hide && remove()) null else mine
    }

    /** 「不让相册显示」只管理本软件在这个文件夹新建的 .nomedia。 */
    @Synchronized
    fun applyHide(ctx: Context) {
        val tree = tree(ctx) ?: return
        val p = prefs(ctx)
        val key = "created_nomedia:$tree"
        runCatching {
            val r = ctx.contentResolver
            val root = DocumentsContract.getTreeDocumentId(tree)
            fun find() = findChild(r, tree, root, ".nomedia")?.let {
                DocumentsContract.buildDocumentUriUsingTree(tree, it.first)
            }
            val existing = find()
            val mine = syncMarker(p.getBoolean("save_hide", false), p.getString(key, null), existing != null,
                create = {
                    val created = DocumentsContract.createDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, root),
                        "application/octet-stream", ".nomedia")
                    created?.takeIf { it == find() }?.let { markerIdentity(r, it) }
                },
                current = { markerIdentity(r, checkNotNull(existing)) },
                remove = { DocumentsContract.deleteDocument(r, checkNotNull(existing)) })
            p.edit().putString(key, mine).apply()
        }.onFailure { android.util.Log.w("videodl", "设置 .nomedia 失败", it) }
    }

    /** 自选文件夹可能来自远程网盘。写出时顺便计算摘要，不为备份再下载一遍。 */
    data class Written(val uri: Uri, val digest: String = "")

    internal fun writeAndHash(out: java.io.OutputStream, write: (java.io.OutputStream) -> Unit): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        java.security.DigestOutputStream(out, hash).use(write)
        return sha256(hash)
    }

    private fun sha256(hash: java.security.MessageDigest) =
        "sha256:" + hash.digest().joinToString("") { "%02x".format(it) }

    /** 清洗插件传入的相对子目录：拒绝绝对路径、.. 越界、盘符和非法字符；允许 @app 与 @ptree:<pluginId> 前缀，保留开头的点 */
    fun safeSubfolder(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed.startsWith("/")) return ""
        if (trimmed.startsWith("@ptree:")) {
            val rest = trimmed.removePrefix("@ptree:")
            val pid = rest.substringBefore('/').trim()
            if (pid.isEmpty() || !pid.matches(Regex("[A-Za-z0-9._-]+"))) return ""
            val innerRaw = rest.substringAfter('/', "")
            val inner = if (innerRaw.isEmpty()) "" else safeSubfolder(innerRaw)
            return if (inner.isEmpty()) "@ptree:$pid" else "@ptree:$pid/$inner"
        }
        val privateRoot = trimmed == "@app" || trimmed.startsWith("@app/")
        val body = if (trimmed == "@app") "" else if (trimmed.startsWith("@app/")) trimmed.removePrefix("@app/") else trimmed
        val parts = mutableListOf<String>()
        for (seg in body.split('/')) {
            val s = seg.trim()
            if (s.isEmpty() || s == ".") continue
            if (s == ".." || ':' in s) return ""
            val clean = safeDirName(s, 80)
            if (clean.isEmpty() || clean == "." || clean == "..") return ""
            parts.add(clean)
            if (parts.size >= 3) break
        }
        return if (privateRoot) {
            if (parts.isEmpty()) "@app" else "@app/" + parts.joinToString("/")
        } else {
            parts.joinToString("/")
        }
    }

    /** 子目录名：和 safeName 一样清洗，但保留开头的点（如 .private 隐藏目录） */
    private fun safeDirName(name: String, limit: Int = 80): String {
        val clean = name.replace('|', '｜').replace(':', '：').replace('?', '？')
            .replace(Regex("[\\\\/*\"<>\\r\\n\\t]+"), " ").replace(Regex("\\s{2,}"), " ")
            .trim().trimEnd('.', ' ').take(limit).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        return if (clean.isEmpty() || clean.all { it == '.' }) "" else clean
    }

    /** @app/sub 对应的 App 专属外部视频目录（系统相册天生不扫描，免权限、不改目录名） */
    private fun appPrivateDir(ctx: Context, sub: String): File {
        val root = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "Movies")
        val inner = sub.removePrefix("@app").trimStart('/')
        return if (inner.isEmpty()) root else File(root, inner)
    }

    /** 用本次写入时核对过的目录，避免设置中途变化造成提示和实际位置不一致。 */
    fun savedLocation(ctx: Context, tree: Uri?, mime: String, subfolder: String): String {
        val clean = safeSubfolder(subfolder)
        if (clean.startsWith("@ptree:")) {
            val rest = clean.removePrefix("@ptree:")
            val pid = rest.substringBefore('/')
            val inner = rest.substringAfter('/', "")
            val pt = pluginDownloadTree(ctx, pid)
            if (pt != null) {
                val suffix = if (inner.isEmpty()) "" else "/$inner"
                return "「${treeLabel(pt)}$suffix」"
            }
        }
        if (clean == "@app" || clean.startsWith("@app/")) {
            val inner = clean.removePrefix("@app").trimStart('/')
            return if (inner.isEmpty()) "「插件独立私有库」" else "「插件独立私有库/$inner」"
        }
        if (tree == null && clean.startsWith(".")) {
            val inner = clean.trimStart('.')
            return if (inner.isEmpty()) "「插件独立私有库」" else "「插件独立私有库/$inner」"
        }
        val suffix = if (clean.isEmpty()) "" else "/$clean"
        if (tree != null) return "「${treeLabel(tree)}$suffix」"
        if (mime.startsWith("image/")) return "相册「$FOLDER$suffix」"
        return "「${folder(location(ctx), mime.startsWith("video/"))}$suffix」"
    }

    /** 下载好的视频、音频（主文件）：
     *  - 若插件配置了专属 SAF 外部目录（@ptree:<pluginId>），直接写入该文件夹（卸载不丢、不生成 _.xxx）；
     *  - 插件 @app/ 独立私有库不走宿主保存位置；
     *  - 在无 SAF 自选树时，点号隐藏目录（如 .xxx）会被鸿蒙/Android 11+ MediaStore 强制改名为 _.xxx，
     *    因此自动转存至插件独立私有库，杜绝生成 _.xxx 伪隐藏目录。 */
    fun saveMedia(ctx: Context, src: File, displayName: String, mime: String, tree: Uri?,
                  subfolder: String, isCancelled: () -> Boolean): Written {
        val sub = safeSubfolder(subfolder)
        if (sub.startsWith("@ptree:")) {
            val rest = sub.removePrefix("@ptree:")
            val pid = rest.substringBefore('/')
            val inner = rest.substringAfter('/', "")
            val pt = pluginDownloadTree(ctx, pid)
            if (pt != null) {
                return writeToTree(ctx, pt, inner, displayName, mime) { out -> copy(src, out, isCancelled) }
            }
            val fallback = if (inner.isEmpty()) "@app/$pid" else "@app/$pid/$inner"
            return saveToAppPrivate(ctx, src, fallback, displayName, isCancelled)
        }
        if (sub == "@app" || sub.startsWith("@app/")) {
            return saveToAppPrivate(ctx, src, sub, displayName, isCancelled)
        }
        if (tree == null && sub.startsWith(".")) {
            val privSub = "@app/" + sub.trimStart('.')
            return saveToAppPrivate(ctx, src, privSub, displayName, isCancelled)
        }
        if (mime.startsWith("image/")) return saveToPictures(ctx, src, sub, displayName, mime, tree, isCancelled)
        tree?.let { return writeToTree(ctx, it, sub, displayName, mime) { out -> copy(src, out, isCancelled) } }
        if (location(ctx) == "movies" && mime.startsWith("video/")) {
            val dir = "${Environment.DIRECTORY_MOVIES}/$FOLDER" + if (sub.isNotEmpty()) "/$sub" else ""
            return Written(save(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, dir,
                displayName, mime) { out -> copy(src, out, isCancelled) })
        }
        return Written(saveToDownloads(ctx, src, displayName, mime, sub, isCancelled = isCancelled))
    }

    private fun saveToAppPrivate(ctx: Context, src: File, sub: String, displayName: String,
                                 isCancelled: () -> Boolean): Written {
        val dir = appPrivateDir(ctx, sub)
        if (!dir.exists()) check(dir.mkdirs()) { "无法创建 App 私有目录：${dir.name}" }
        runCatching { File(dir, ".nomedia").createNewFile() }
        val safe = safeName(displayName, 140)
        val ext = safe.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val stem = safe.removeSuffix(ext)
        var target = File(dir, safe)
        var idx = 1
        while (target.exists() && idx < 200) {
            target = File(dir, "$stem ($idx)$ext")
            idx++
        }
        try {
            val digest = target.outputStream().use { out ->
                writeAndHash(out) { hOut -> copy(src, hOut, isCancelled) }
            }
            return Written(Uri.fromFile(target), digest)
        } catch (e: Exception) {
            runCatching { target.delete() }
            throw e
        }
    }

    /** 清理鸿蒙 / Android 11+ MediaStore 之前强行改名残留的 _.nomedia 垃圾文件 */
    private fun cleanupBrokenNomedia(ctx: Context, relDir: String) {
        runCatching {
            val r = ctx.contentResolver
            val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?) AND ${MediaStore.MediaColumns.DISPLAY_NAME} IN (?, ?)"
            val args = arrayOf(relDir, "$relDir/", "_.nomedia", ".nomedia")
            r.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), sel, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val u = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0).toString())
                    runCatching { r.delete(u, null, null) }
                }
            }
        }
    }

    /** 私密标记管理：App 私有库使用真 POSIX .nomedia；公开目录绝不留下被系统改名的 _.nomedia。 */
    fun ensureSubfolderNomedia(ctx: Context, subfolder: String, hide: Boolean): Triple<Boolean, String, String> {
        val sub = safeSubfolder(subfolder)
        if (sub == "@app" || sub.startsWith("@app/")) {
            val dir = appPrivateDir(ctx, sub)
            return runCatching {
                dir.mkdirs()
                File(dir, ".nomedia").createNewFile()
                Triple(true, "private", "已启用插件独立私有库（系统图库永不收录，支持完整分组与文件管理）")
            }.getOrElse { Triple(false, "private", "准备 App 私有目录失败：${it.message}") }
        }
        // 清理公开目录下之前残留的 _.nomedia
        val cleanNoDot = sub.trimStart('.')
        if (cleanNoDot.isNotEmpty()) {
            cleanupBrokenNomedia(ctx, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$cleanNoDot")
        }
        if (sub.startsWith(".")) {
            cleanupBrokenNomedia(ctx, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$sub")
            return Triple(true, "dotdir", "已启用点号隐藏目录「$sub」（鸿蒙/安卓相册不收录，不生成 _.nomedia）")
        }
        val t = tree(ctx)
        if (t != null) {
            return runCatching {
                val r = ctx.contentResolver
                var dirId = DocumentsContract.getTreeDocumentId(t)
                for (part in sub.split('/').filter { it.isNotEmpty() }) {
                    val found = findChild(r, t, dirId, part)?.takeIf { it.second == Document.MIME_TYPE_DIR }?.first
                    dirId = found ?: if (hide) {
                        DocumentsContract.createDocument(
                            r, DocumentsContract.buildDocumentUriUsingTree(t, dirId), Document.MIME_TYPE_DIR, part
                        )?.let { DocumentsContract.getDocumentId(it) } ?: error("无法创建子目录「$part」")
                    } else {
                        return@runCatching Triple(true, "saf", "已关闭私密隐藏")
                    }
                }
                val existing = findChild(r, t, dirId, ".nomedia")?.let {
                    DocumentsContract.buildDocumentUriUsingTree(t, it.first)
                }
                val junk = findChild(r, t, dirId, "_.nomedia")?.let {
                    DocumentsContract.buildDocumentUriUsingTree(t, it.first)
                }
                if (junk != null) runCatching { DocumentsContract.deleteDocument(r, junk) }
                if (hide) {
                    if (existing == null) {
                        val created = DocumentsContract.createDocument(
                            r, DocumentsContract.buildDocumentUriUsingTree(t, dirId),
                            "application/octet-stream", ".nomedia"
                        ) ?: return@runCatching Triple(false, "saf_blocked", "系统禁止写入 .nomedia，请使用点号隐藏目录或插件独立私有库")
                        val realName = nameOf(ctx, created)
                        if (realName != ".nomedia") {
                            runCatching { DocumentsContract.deleteDocument(r, created) }
                            return@runCatching Triple(false, "saf_blocked", "系统将 .nomedia 强制改名为「$realName」（已自动清理），请使用点号隐藏目录或插件独立私有库")
                        }
                    }
                    Triple(true, "saf", "已在自选目录写入 .nomedia")
                } else {
                    if (existing != null) DocumentsContract.deleteDocument(r, existing)
                    Triple(true, "saf", "已移除自选目录中的 .nomedia")
                }
            }.getOrElse { Triple(false, "saf", "更新自选目录失败：${it.message}") }
        }
        return if (hide) {
            Triple(false, "mediastore_blocked", "当前系统不支持在公开下载目录写入 .nomedia，已自动改用点号隐藏目录或请开启插件独立私有库")
        } else {
            Triple(true, "normal", "已关闭私密隐藏")
        }
    }

    /** 列出插件独立私有库（@app/<root>）下的分组子文件夹。 */
    fun listLocalGroups(ctx: Context, rootSubfolder: String): org.json.JSONArray {
        val arr = org.json.JSONArray()
        val sub = safeSubfolder(rootSubfolder)
        if (sub != "@app" && !sub.startsWith("@app/")) return arr
        val root = appPrivateDir(ctx, sub)
        if (!root.isDirectory) return arr
        val videoExts = setOf("mp4", "mkv", "webm", "mov", "ts", "m4v", "avi", "flv")
        val children = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() } ?: return arr
        for (dir in children) {
            var cnt = 0
            var sz = 0L
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.extension.lowercase() in videoExts) {
                    cnt++
                    sz += f.length()
                }
            }
            arr.put(
                org.json.JSONObject()
                    .put("name", dir.name)
                    .put("count", cnt)
                    .put("size", sz)
                    .put("path", Uri.fromFile(dir).toString())
            )
        }
        return arr
    }

    /** 在插件独立私有库（@app/<root>）内创建 / 重命名 / 删除分组子文件夹，并返回供 history.db 同步的路径变更表。 */
    fun manageLocalGroup(ctx: Context, rootSubfolder: String, action: String, name: String,
                         newName: String = "", deleteFiles: Boolean = false): org.json.JSONObject {
        val sub = safeSubfolder(rootSubfolder)
        if (sub != "@app" && !sub.startsWith("@app/")) {
            return org.json.JSONObject().put("ok", false).put("message", "分组文件夹管理仅支持「插件独立私有库」模式，请先在管理页开启")
        }
        val cleanName = safeDirName(name.trimStart('.'), 80)
        if (cleanName.isEmpty()) {
            return org.json.JSONObject().put("ok", false).put("message", "分组名称无效")
        }
        val root = appPrivateDir(ctx, sub)
        val target = File(root, cleanName)
        return runCatching {
            when (action.trim().lowercase()) {
                "create" -> {
                    if (!target.exists()) check(target.mkdirs()) { "无法创建分组目录" }
                    runCatching { File(target, ".nomedia").createNewFile() }
                    org.json.JSONObject().put("ok", true).put("name", cleanName).put("message", "已创建分组「$cleanName」")
                }
                "rename" -> {
                    val cleanNew = safeDirName(newName.trimStart('.'), 80)
                    if (cleanNew.isEmpty()) return org.json.JSONObject().put("ok", false).put("message", "新分组名称无效")
                    if (!target.isDirectory) return org.json.JSONObject().put("ok", false).put("message", "分组「$cleanName」不存在")
                    val dst = File(root, cleanNew)
                    if (dst.exists()) return org.json.JSONObject().put("ok", false).put("message", "分组「$cleanNew」已存在")
                    val oldPrefix = Uri.fromFile(target).toString().trimEnd('/') + "/"
                    check(target.renameTo(dst)) { "重命名目录失败" }
                    val newPrefix = Uri.fromFile(dst).toString().trimEnd('/') + "/"
                    org.json.JSONObject()
                        .put("ok", true)
                        .put("name", cleanNew)
                        .put("old_prefix", oldPrefix)
                        .put("new_prefix", newPrefix)
                        .put("message", "已重命名为「$cleanNew」")
                }
                "delete" -> {
                    if (!target.isDirectory) {
                        return org.json.JSONObject().put("ok", true).put("message", "分组已不存在")
                    }
                    val movedMap = org.json.JSONObject()
                    val deletedArr = org.json.JSONArray()
                    if (deleteFiles) {
                        target.listFiles()?.forEach { f ->
                            if (f.isFile && f.name != ".nomedia") deletedArr.put(Uri.fromFile(f).toString())
                        }
                        target.deleteRecursively()
                    } else {
                        root.mkdirs()
                        target.listFiles()?.forEach { f ->
                            if (f.isFile && f.name != ".nomedia") {
                                var dst = File(root, f.name)
                                var idx = 1
                                val ext = f.extension.let { if (it.isEmpty()) "" else ".$it" }
                                val stem = f.name.removeSuffix(ext)
                                while (dst.exists() && idx < 200) {
                                    dst = File(root, "$stem ($idx)$ext")
                                    idx++
                                }
                                val oldUri = Uri.fromFile(f).toString()
                                if (f.renameTo(dst)) {
                                    movedMap.put(oldUri, Uri.fromFile(dst).toString())
                                }
                            }
                        }
                        target.deleteRecursively()
                    }
                    org.json.JSONObject()
                        .put("ok", true)
                        .put("moved_map", movedMap)
                        .put("deleted_uris", deletedArr)
                        .put("message", if (deleteFiles) "已删除分组「$cleanName」及其中文件" else "已删除分组「$cleanName」，视频已移回根目录")
                }
                else -> org.json.JSONObject().put("ok", false).put("message", "不支持的操作：$action")
            }
        }.getOrElse {
            org.json.JSONObject().put("ok", false).put("message", "分组操作失败：${it.message}")
        }
    }

    /** 将本地视频移动到插件独立私有库（@app/...）的目标分组（支持从 file:// 直接移动或从 content:// 迁入私有库）。 */
    fun moveLocalFile(ctx: Context, rawUri: String, targetSubfolder: String): org.json.JSONObject {
        val sub = safeSubfolder(targetSubfolder)
        if (sub != "@app" && !sub.startsWith("@app/")) {
            return org.json.JSONObject().put("ok", false).put("message", "移动分组仅支持「插件独立私有库」模式")
        }
        val s = rawUri.trim()
        if (s.isEmpty() || !uriExists(ctx, s)) {
            return org.json.JSONObject().put("ok", false).put("message", "原本地文件已丢失，无法移动")
        }
        val dstDir = appPrivateDir(ctx, sub)
        return runCatching {
            if (!dstDir.exists()) check(dstDir.mkdirs()) { "无法创建目标分组目录" }
            runCatching { File(dstDir, ".nomedia").createNewFile() }
            val u = Uri.parse(s)
            if (u.scheme == "file" || u.scheme.isNullOrEmpty()) {
                val srcFile = File(if (u.scheme == "file") checkNotNull(u.path) else s)
                if (srcFile.parentFile?.canonicalPath == dstDir.canonicalPath) {
                    return org.json.JSONObject().put("ok", true).put("new_uri", Uri.fromFile(srcFile).toString()).put("message", "文件已在目标分组中")
                }
                var dstFile = File(dstDir, srcFile.name)
                val ext = srcFile.extension.let { if (it.isEmpty()) "" else ".$it" }
                val stem = srcFile.name.removeSuffix(ext)
                var idx = 1
                while (dstFile.exists() && idx < 200) {
                    dstFile = File(dstDir, "$stem ($idx)$ext")
                    idx++
                }
                if (!srcFile.renameTo(dstFile)) {
                    srcFile.inputStream().use { inp -> dstFile.outputStream().use { out -> inp.copyTo(out) } }
                    srcFile.delete()
                }
                org.json.JSONObject().put("ok", true).put("new_uri", Uri.fromFile(dstFile).toString()).put("message", "已移动到目标分组")
            } else {
                // 从 MediaStore / SAF content:// 迁入 App 私有库分组，并清理原文件
                val display = safeName(nameOf(ctx, u) ?: "video.mp4", 140)
                var dstFile = File(dstDir, display)
                val ext = dstFile.extension.let { if (it.isEmpty()) "" else ".$it" }
                val stem = dstFile.name.removeSuffix(ext)
                var idx = 1
                while (dstFile.exists() && idx < 200) {
                    dstFile = File(dstDir, "$stem ($idx)$ext")
                    idx++
                }
                ctx.contentResolver.openInputStream(u)!!.use { inp ->
                    dstFile.outputStream().use { out -> inp.copyTo(out) }
                }
                runCatching { deleteSaved(ctx, s) }
                org.json.JSONObject().put("ok", true).put("new_uri", Uri.fromFile(dstFile).toString()).put("message", "已迁入插件私有库分组")
            }
        }.getOrElse {
            org.json.JSONObject().put("ok", false).put("message", "移动文件失败：${it.message}")
        }
    }

    /** 将插件私有库中的视频导出一份到系统公开「下载/链接解析下载器」目录，便于分享。 */
    fun exportLocalFile(ctx: Context, rawUri: String, displayName: String = ""): org.json.JSONObject {
        val s = rawUri.trim()
        if (s.isEmpty() || !uriExists(ctx, s)) {
            return org.json.JSONObject().put("ok", false).put("message", "本地文件不存在，无法导出")
        }
        return runCatching {
            val u = Uri.parse(s)
            val srcFile = when (u.scheme?.lowercase()) {
                null, "" -> File(s)
                "file" -> File(checkNotNull(u.path))
                else -> return org.json.JSONObject().put("ok", true).put("uri", s).put("message", "该文件已位于系统存储中")
            }
            val name = safeName(displayName.ifBlank { srcFile.name }, 140)
            val mime = mimeOf(srcFile.extension.ifBlank { "mp4" })
            val exported = saveToDownloads(ctx, srcFile, name, mime, "")
            org.json.JSONObject()
                .put("ok", true)
                .put("uri", exported.toString())
                .put("message", "已导出到「下载/$FOLDER/$name」")
        }.getOrElse {
            org.json.JSONObject().put("ok", false).put("message", "导出失败：${it.message}")
        }
    }

    /** 扫描插件所有候选目录：
     *  1) 用户手动添加的自定义扫描目录（SAF OpenDocumentTree，可完整读取 .xxx 隐藏目录与文件管理器移入的视频）
     *  2) 插件独立私有库（@app/<subpath> 及其分组子目录）
     *  3) 公开 Downloads/Movies 对应子目录（含点号与被系统改名的 _.xxx 残留目录）及宿主 SAF 自选目录 */
    fun scanLocalVideos(ctx: Context, pluginId: String, subfoldersJson: String): org.json.JSONArray {
        val out = org.json.JSONArray()
        val videoExts = setOf("mp4", "mkv", "webm", "mov", "ts", "m4v", "avi", "flv")
        val seen = HashSet<String>()
        val subs = buildList {
            runCatching {
                val arr = org.json.JSONArray(subfoldersJson)
                for (i in 0 until arr.length()) {
                    val s = safeSubfolder(arr.optString(i))
                    if (s.isNotEmpty() && s !in this) add(s)
                }
            }
        }
        fun addItem(uri: String, name: String, size: Long, mtime: Long, group: String) {
            if (uri.isEmpty() || !seen.add(uri)) return
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext !in videoExts) return
            val stem = name.substringBeforeLast('.').ifBlank { name }
            out.put(
                org.json.JSONObject()
                    .put("uri", uri)
                    .put("name", name)
                    .put("title", stem)
                    .put("size", size)
                    .put("mtime", mtime)
                    .put("group", group)
            )
        }
        val r = ctx.contentResolver
        fun scanSafTreeDir(treeUri: Uri, dirId: String, groupName: String, depth: Int, includeDotDirs: Boolean) {
            runCatching {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
                val dCols = arrayOf(
                    Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE,
                    Document.COLUMN_SIZE,
                    Document.COLUMN_LAST_MODIFIED,
                )
                r.query(childrenUri, dCols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val cid = c.getString(0) ?: continue
                        val cname = c.getString(1) ?: continue
                        val cmime = c.getString(2) ?: ""
                        val csize = c.getLong(3)
                        val cmtime = c.getLong(4) / 1000L
                        if (cmime == Document.MIME_TYPE_DIR) {
                            if (depth < 2 && (includeDotDirs || !cname.startsWith("."))) {
                                val nextGroup = if (depth == 0 && !cname.startsWith(".")) cname else groupName
                                scanSafTreeDir(treeUri, cid, nextGroup, depth + 1, includeDotDirs)
                            }
                        } else {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cid).toString()
                            addItem(docUri, cname, csize, cmtime, groupName)
                        }
                    }
                }
            }
        }
        // 0. 扫描用户手动添加的所有自定义扫描目录（SAF 持久化目录，支持点号隐藏文件夹及任意移入文件）
        for ((treeUriStr, _) in listPluginScanDirs(ctx, pluginId)) {
            runCatching {
                val tUri = Uri.parse(treeUriStr)
                val rootId = DocumentsContract.getTreeDocumentId(tUri)
                scanSafTreeDir(tUri, rootId, "", 0, includeDotDirs = true)
            }
        }
        // 1. 扫描 App 私有库目录（根目录 + 一级分组子目录）
        for (sub in subs.filter { it == "@app" || it.startsWith("@app/") }) {
            val root = appPrivateDir(ctx, sub)
            if (!root.isDirectory) continue
            root.listFiles()?.forEach { f ->
                if (f.isFile) {
                    addItem(Uri.fromFile(f).toString(), f.name, f.length(), f.lastModified() / 1000L, "")
                } else if (f.isDirectory && !f.name.startsWith(".")) {
                    f.listFiles()?.forEach { child ->
                        if (child.isFile) {
                            addItem(Uri.fromFile(child).toString(), child.name, child.length(), child.lastModified() / 1000L, f.name)
                        }
                    }
                }
            }
        }
        // 2. 扫描 MediaStore（Downloads 与 Video 中的对应子目录，含原名、点号与系统曾改名的 _.xxx）
        val extSubs = buildList {
            for (s in subs.filter { it != "@app" && !it.startsWith("@app/") }) {
                if (s !in this) add(s)
                if (s.startsWith(".")) {
                    val underscored = "_" + s
                    if (underscored !in this) add(underscored)
                }
            }
        }
        if (extSubs.isNotEmpty()) {
            val cols = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.RELATIVE_PATH,
            )
            val collections = listOf(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES,
            )
            for ((collection, baseDir) in collections) {
                for (sub in extSubs) {
                    val prefix = "$baseDir/$FOLDER/$sub"
                    runCatching {
                        val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                        r.query(collection, cols, sel, arrayOf("$prefix%"), "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                            while (c.moveToNext()) {
                                val id = c.getLong(0)
                                val name = c.getString(1) ?: continue
                                val size = c.getLong(2)
                                val mtime = c.getLong(3)
                                val rel = (c.getString(4) ?: "").trimEnd('/')
                                val tail = rel.removePrefix(prefix).trim('/')
                                val grp = tail.substringBefore('/', "")
                                val u = Uri.withAppendedPath(collection, id.toString()).toString()
                                addItem(u, name, size, mtime, grp)
                            }
                        }
                    }
                }
            }
            // 3. 若宿主配置了 SAF 自选文件夹，一并扫描对应子目录（含一级分组）
            val t = tree(ctx)
            if (t != null) {
                for (sub in extSubs) {
                    runCatching {
                        var dirId = DocumentsContract.getTreeDocumentId(t)
                        var ok = true
                        for (part in sub.split('/').filter { it.isNotEmpty() }) {
                            val found = findChild(r, t, dirId, part)?.takeIf { it.second == Document.MIME_TYPE_DIR }?.first
                            if (found == null) { ok = false; break }
                            dirId = found
                        }
                        if (ok) scanSafTreeDir(t, dirId, "", 0, includeDotDirs = false)
                    }
                }
            }
        }
        return out
    }

    /** 检查已保存的文件（file:// 或 content://）是否仍然可读存在。 */
    fun uriExists(ctx: Context, raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        return runCatching {
            val u = Uri.parse(s)
            when (u.scheme?.lowercase()) {
                null, "" -> File(s).isFile
                "file" -> u.path?.let { File(it).isFile } == true
                else -> ctx.contentResolver.openAssetFileDescriptor(u, "r")?.use { true } == true
            }
        }.getOrDefault(false)
    }

    /** 删除已保存的本地视频文件（支持 App 私有目录 file:// 与 MediaStore/SAF content://）。 */
    fun deleteSaved(ctx: Context, raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        return runCatching {
            val u = Uri.parse(s)
            when (u.scheme?.lowercase()) {
                null, "" -> File(s).let { !it.exists() || it.delete() }
                "file" -> u.path?.let { f -> File(f).let { !it.exists() || it.delete() } } == true
                else -> {
                    val deleted = runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, u) }.getOrDefault(false)
                    if (deleted) true else ctx.contentResolver.delete(u, null, null) > 0 || !uriExists(ctx, s)
                }
            }
        }.getOrDefault(false)
    }

    /** 用系统外部播放器打开本地视频（file:// 自动经 FileProvider 授权）。 */
    fun openExternal(ctx: Context, raw: String, mime: String = "video/*"): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        return runCatching {
            val u = Uri.parse(s)
            val shareUri = when (u.scheme?.lowercase()) {
                null, "" -> FileProvider.getUriForFile(ctx, "${ctx.packageName}.update", File(s))
                "file" -> FileProvider.getUriForFile(ctx, "${ctx.packageName}.update", File(checkNotNull(u.path)))
                else -> u
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(shareUri, mime.ifBlank { "video/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "选择外部播放器").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    // 写入前才判断实际目标。未获授权而回落到本机的文件不需要访问云端。
    private fun extraTree(ctx: Context, allowWrite: (Boolean) -> Boolean): Uri? {
        val target = tree(ctx)
        if (!allowWrite(target != null)) throw java.util.concurrent.CancellationException("已跳过附件")
        return target
    }

    /** 字幕、弹幕数据这些附属文件：自选文件夹时放在它里面的子文件夹，否则在「下载/链接解析下载器/<子文件夹>」 */
    fun saveExtra(ctx: Context, src: File, displayName: String, mime: String, subfolder: String,
                  isCancelled: () -> Boolean, allowWrite: (Boolean) -> Boolean): Written {
        extraTree(ctx, allowWrite)?.let { return writeToTree(ctx, it, subfolder, displayName, mime) { out -> copy(src, out, isCancelled) } }
        return Written(saveToDownloads(ctx, src, displayName, mime, subfolder, isCancelled))
    }

    internal fun copy(src: File, out: java.io.OutputStream, isCancelled: () -> Boolean) {
        src.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("已取消")
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
    }

    /** 按 [name] 新建文件。重名的系统会自己加「 (1)」，但是只肯加到 31，第 33 个起报错，下好的存不进去：接着从 32 起编号。
     *  [taken]：这个名字用过了。别的 App 的、卸载重装以前的看不见，碰上了再换下一个号 */
    internal fun <T> numbered(name: String, taken: (String) -> Boolean, create: (String) -> T): T {
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) it else ".$it" }
        val more = generateSequence(32) { it + 1 }.map { "${name.removeSuffix(ext)} ($it)$ext" }.filterNot(taken).take(10)
        var full: Exception? = null
        for (one in sequenceOf(name) + more) {
            try {
                return create(one)
            } catch (e: Exception) {
                if (e.message?.contains("unique file") != true) throw e        // Failed to build（自选文件夹是 create）unique file
                full = e
            }
        }
        throw checkNotNull(full)
    }

    /** 在自选文件夹（下面的 subPath 子文件夹，没有就建）里新建文件并写入 */
    private fun writeToTree(ctx: Context, tree: Uri, subPath: String, displayName: String, mime: String,
                            write: (java.io.OutputStream) -> Unit): Written {
        val r = ctx.contentResolver
        var dirId = DocumentsContract.getTreeDocumentId(tree)
        for (part in subPath.split('/').filter { it.isNotEmpty() }) {
            dirId = findChild(r, tree, dirId, part)?.takeIf { it.second == Document.MIME_TYPE_DIR }?.first
                ?: DocumentsContract.createDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, dirId), Document.MIME_TYPE_DIR, part)
                    ?.let { DocumentsContract.getDocumentId(it) }
                ?: error("没法在保存位置建文件夹「$part」")
        }
        val uri = numbered(displayName, { findChild(r, tree, dirId, it) != null }) {
            DocumentsContract.createDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, dirId), mime, it)
                ?: error("没法在保存位置「${treeLabel(tree)}」新建文件")
        }
        try {
            return Written(uri, writeAndHash(checkNotNull(r.openOutputStream(uri, "w")), write))
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(r, uri) }
            throw e
        }
    }

    /** 文件夹里叫 name 的文件：(documentId, mime)；没有返回 null */
    private fun findChild(r: ContentResolver, tree: Uri, parentId: String, name: String): Pair<String, String>? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        r.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
            null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name) return c.getString(0) to (c.getString(2) ?: "")
        }
        return null
    }

    /** 自选文件夹里的文件读不到真实路径（云盘上传要路径）：复制一份到缓存，传完删掉 */
    suspend fun cacheCopy(ctx: Context, uri: Uri, name: String, beforeRead: suspend () -> Unit): String? = runCatching {
        beforeRead()
        ctx.contentResolver.openInputStream(uri)!!.use { input ->
            copyUpload(ctx.cacheDir, input, name) { beforeRead() }.path
        }
    }.getOrNull()

    internal inline fun copyUpload(cache: File, input: java.io.InputStream, name: String,
                                  beforeRead: () -> Unit = {}): File {
        // 单独目录保留原文件名。创建不成功就停，不能复用同名的旧文件。
        val dir = File(File(cache, "cloud_upload"), java.util.UUID.randomUUID().toString())
        check(dir.mkdirs())
        val f = File(dir, safeName(name, 120, 255))
        check(f.createNewFile())
        try {
            f.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    beforeRead()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            return f
        } catch (e: Exception) {
            f.delete()
            dir.delete()
            throw e
        }
    }

    internal inline fun digest(input: java.io.InputStream, beforeRead: () -> Unit = {}): String {
        val hasher = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(65536)
        while (true) {
            beforeRead()
            val n = input.read(bytes)
            if (n < 0) break
            hasher.update(bytes, 0, n)
        }
        return sha256(hasher)
    }

    internal fun dropUpload(cache: File, file: File): Boolean {
        val dir = file.parentFile ?: return false
        if (dir.parentFile != File(cache, "cloud_upload") || dir.canonicalFile != dir.absoluteFile ||
            runCatching { java.util.UUID.fromString(dir.name) }.isFailure) return false
        if (!file.delete()) return false
        dir.delete()              // 仅空目录
        return true
    }

    /** [bytes]：文件名一共只能有 255 个字节，一个汉字占 3 个。标题最多用 150，别的留给清晰度、「弹幕版」、片段的时间、语言，
     *  重名时系统加的「 (1)」，还有写的时候系统临时加在前面的「.pending-10 位数字-」：放不下的话，到最后存文件那一步才报错，前面白下 */
    fun safeName(name: String, limit: Int = 80, bytes: Int = 150): String {
        fun cut(text: String, limit: Int, bytes: Int): String {
            var s = text.take(limit)
            while (s.toByteArray().size > bytes) s = s.dropLast(1)
            if (s.lastOrNull()?.isHighSurrogate() == true) s = s.dropLast(1)          // 表情别切成半个
            return s.trimEnd()
        }
        val s = name.replace('|', '｜').replace(':', '：').replace('?', '？')      // 和电脑版一致：换成全角
            .replace(Regex("[\\\\/*\"<>\\r\\n\\t]+"), " ").replace(Regex("\\s{2,}"), " ")
            .trim().trim('.')
        val all = cut(s, limit, bytes)
        // B站 分P 的标题是「主标题 p12 分P名」：号会被截掉的话，改成缩主标题。不然一套课全叫一个名字，系统最多还只许 32 个重名
        val (title, part) = PART.matchEntire(s)?.destructured ?: return all.ifBlank { "video" }
        if (title.length + 1 + part.substringBefore(' ').length <= all.length) return all
        val tail = " " + cut(part, limit / 4, bytes / 4)
        return cut(title, limit - tail.length, bytes - tail.toByteArray().size) + tail
    }
    private val PART = Regex("(.+) (p\\d{2,}(?: .*)?)")

    /** content:// 地址对应的真实文件路径（App 自己保存的文件可以按路径读，上传谷歌云盘用）；找不到返回 null */
    fun pathOf(ctx: Context, uri: Uri): String? = runCatching {
        if (uri.scheme == "file") return uri.path
        if (uri.authority == "com.android.externalstorage.documents") {      // 自选文件夹里的文件
            val id = DocumentsContract.getDocumentId(uri)
            return if (id.startsWith("primary:")) "${Environment.getExternalStorageDirectory().path}/${id.removePrefix("primary:")}"
                .takeIf { File(it).canRead() } else null
        }
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()?.takeIf { java.io.File(it).isFile }

    /** [subfolder]：在「下载/链接解析下载器」下再建一层（如「弹幕数据」）。
     *  [isCancelled]：大文件复制中途点了「取消」就停下，写了一半的文件删掉（抛 CancellationException） */
    fun saveToDownloads(ctx: Context, src: File, displayName: String, mime: String, subfolder: String = "",
                        isCancelled: () -> Boolean = { false }): Uri {
        val dir = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER" + if (subfolder.isNotEmpty()) "/$subfolder" else ""
        return save(ctx, MediaStore.Downloads.EXTERNAL_CONTENT_URI, dir, displayName, mime) { out -> copy(src, out, isCancelled) }
    }

    /** 图文帖的图片（和实况视频）存到相册：「图片/链接解析下载器/<标题>/」。视频走视频库（同一个文件夹，相册里一起显示）。 */
    fun saveToPictures(ctx: Context, src: File, folder: String, displayName: String, mime: String,
                       tree: Uri?, isCancelled: () -> Boolean): Written {
        tree?.let { return writeToTree(ctx, it, folder, displayName, mime) { out -> copy(src, out, isCancelled) } }
        val dir = "${Environment.DIRECTORY_PICTURES}/$FOLDER" + if (folder.isNotEmpty()) "/$folder" else ""
        val collection = if (mime.startsWith("video/")) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                         else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return Written(save(ctx, collection, dir, displayName, mime) { out -> copy(src, out, isCancelled) })
    }

    /** 封面存到相册（「图片/链接解析下载器」），统一转成 JPG，相册和各种 App 都能直接看。 */
    fun saveCover(ctx: Context, src: File, displayName: String, allowWrite: (Boolean) -> Boolean,
                  isCancelled: () -> Boolean): Written {
        if (isCancelled()) throw java.util.concurrent.CancellationException("已跳过封面")
        val dir = "${Environment.DIRECTORY_PICTURES}/$FOLDER"
        val isJpeg = src.extension.lowercase() in setOf("jpg", "jpeg")
        val bmp = if (isJpeg) null else BitmapFactory.decodeFile(src.absolutePath)
        val write: (java.io.OutputStream) -> Unit = { out ->
            if (bmp != null) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("已跳过封面")
                check(bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "封面转换失败" }
                if (isCancelled()) throw java.util.concurrent.CancellationException("已跳过封面")
            } else {
                copy(src, out, isCancelled)
            }
        }
        try {
            extraTree(ctx, allowWrite)?.let { return writeToTree(ctx, it, "", "$displayName.jpg", "image/jpeg", write) }
            return Written(save(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, dir, "$displayName.jpg", "image/jpeg", write))
        } finally {
            bmp?.recycle()
        }
    }

    private fun save(ctx: Context, collection: Uri, relativePath: String, displayName: String, mime: String,
                     write: (java.io.OutputStream) -> Unit): Uri {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val taken = { name: String ->
            resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf("$relativePath/", name), null)
                ?.use { it.moveToFirst() } == true
        }
        // 重名太多，安卓 10 在新建时报错。11 起写的时候用的是「.pending-」开头的临时名字，最后换成正式名字时才报：两处都要接着编号
        var used = displayName
        val uri = numbered(displayName, taken) { name ->
            used = name
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            resolver.insert(collection, values) ?: error("无法在「$relativePath」创建文件")
        }
        publishPending(
            write = { resolver.openOutputStream(uri)!!.use(write) },
            publish = {
                numbered(used, taken) { name ->
                    values.clear()
                    if (name != used) values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            },
            discard = { resolver.delete(uri, "${MediaStore.MediaColumns.IS_PENDING} = 1", null) })
        return uri
    }

    internal fun publishPending(write: () -> Unit, publish: () -> Int, discard: () -> Unit) {
        try {
            write()
            check(publish() == 1) { "未能完成文件保存" }
        } catch (e: Exception) {
            // 只清本次新建、且尚未发布的那一行。清理失败也要把原来的错误报给用户。
            runCatching(discard)
            throw e
        }
    }

    /**
     * 扩展名 → 类型。要和系统认的一样，对不上的话系统会改文件名：重名时把「 (1)」加在扩展名后面（「歌名.lrc (1)」，播放器就不认了），
     * 或者再补一个扩展名（「标题.ts.m2ts」「标题.vtt.srt」）。2026-12-22 在真机上逐个试过
     */
    fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "ts" -> systemMime(ext) ?: "video/mp2t"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "heic" -> "image/heic"
        "avif" -> "image/avif"
        "mov" -> "video/quicktime"
        "xml" -> "text/xml"
        "srt" -> "application/x-subrip"
        else -> systemMime(ext) ?: "application/octet-stream"
    }

    private fun systemMime(ext: String): String? = MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext.lowercase())
}
