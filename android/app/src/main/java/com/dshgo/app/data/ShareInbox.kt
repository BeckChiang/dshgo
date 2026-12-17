package com.dshgo.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import java.io.File

/**
 * 从别的应用分享过来的东西，暂存在这里等 DSH 取。
 *
 * ## 两种东西走两条完全不同的路
 *
 * **文字**（链接、选中片段）直接写进输入框 —— 这是用户分享时的心智模型：
 * "把这段丢进去"。
 *
 * **图片**不能直接写进输入框（DSH 的附件走的是页面自己的 file input），
 * 所以先落到应用私有的 cache 目录，等用户在 DSH 里点「附件」时**直接把它交出去**
 * —— 见 [pendingImages]，由 `onShowFileChooser` 转成 content:// 交给页面。
 *
 * 支持一次分享多张图（ACTION_SEND_MULTIPLE），也兼容只给 ClipData 的应用。
 * 文件放在 cache 里而不是 files 里，系统清缓存时不会心疼；下一次分享进来时覆盖上一批。
 */
object ShareInbox {

    private const val PREFS = "dshgo_share"
    private const val PENDING_TEXT = "pending_text"
    private const val PENDING_IMAGES = "pending_images"
    private const val DIR = "share_inbox"

    private fun inboxDir(ctx: Context) = File(ctx.cacheDir, DIR)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun clearText(ctx: Context) {
        prefs(ctx).edit().remove(PENDING_TEXT).apply()
    }

    private fun clearLegacyImage(ctx: Context) {
        runCatching { File(ctx.filesDir, "pending_share.img").delete() }
    }

    /** 清掉上一批待处理的分享图片。 */
    fun clearPendingImages(ctx: Context) {
        prefs(ctx).edit().remove(PENDING_IMAGES).apply()
        runCatching { inboxDir(ctx).deleteRecursively() }
        clearLegacyImage(ctx)
    }

    /**
     * 收下一个分享 Intent。返回收下的类型；null 表示没有可处理的内容。
     *
     * 可能做磁盘 IO（复制图片），调用方要放到后台线程。
     */
    fun accept(ctx: Context, intent: Intent): Kind? {
        val type = intent.type.orEmpty()
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val uris = extractUris(intent)

        // 新的分享顶掉旧的分享：无论这次是文字还是图片，都先清掉上一批
        clearPendingImages(ctx)
        clearText(ctx)

        val wantsImage = uris.isNotEmpty() &&
            (type.startsWith("image/") || type == "*/*" || type.isEmpty())
        if (wantsImage) {
            val saved = runCatching { saveImages(ctx, uris) }.getOrDefault(emptyList())
            if (saved.isNotEmpty()) return Kind.Image
            // 图片全都读不出来时，不要伪装成图片成功；如果还带了文字就退到文字
            if (text.isNullOrBlank()) return null
        }

        if (!text.isNullOrBlank()) {
            // 有些应用把链接放在 EXTRA_TEXT 里，也带一份标题
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
            val body = if (subject.isNullOrBlank()) text else "$subject\n$text"
            prefs(ctx).edit().putString(PENDING_TEXT, body).apply()
            return Kind.Text
        }
        return null
    }

    /** 取出暂存的文字（取出即清）。 */
    fun consumePendingText(ctx: Context): String? {
        val sp = prefs(ctx)
        val v = sp.getString(PENDING_TEXT, null)
        if (v != null) sp.edit().remove(PENDING_TEXT).apply()
        return v
    }

    /**
     * 当前待交给 file input 的分享图片（可能有多个文件）。
     * 文件保留到下一批分享覆盖为止：页面读取是异步的，这里不能立刻删。
     */
    fun pendingImages(ctx: Context): List<File> {
        val dir = inboxDir(ctx)
        val names = prefs(ctx).getString(PENDING_IMAGES, null) ?: return emptyList()
        val arr = runCatching { JSONArray(names) }.getOrNull() ?: return emptyList()
        val out = ArrayList<File>(arr.length())
        val parent = runCatching { dir.canonicalFile }.getOrNull() ?: dir
        for (i in 0 until arr.length()) {
            val n = arr.optString(i, "")
            if (n.isBlank()) continue
            val f = File(dir, n)
            val canonical = runCatching { f.canonicalFile }.getOrNull() ?: continue
            if (canonical.parentFile != parent) continue
            if (canonical.exists() && canonical.length() > 0L) out.add(canonical)
        }
        return out
    }

    private fun extractUris(intent: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        val multiple = intent.action == Intent.ACTION_SEND_MULTIPLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (multiple) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { out.addAll(it) }
            } else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { out.add(it) }
            }
        } else {
            @Suppress("DEPRECATION")
            if (multiple) {
                (intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))?.let { out.addAll(it) }
            } else {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let { out.add(it) }
            }
        }
        if (out.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private fun saveImages(ctx: Context, uris: List<Uri>): List<String> {
        val dir = inboxDir(ctx)
        clearPendingImages(ctx)
        if (!dir.exists() && !dir.mkdirs()) return emptyList()
        val saved = ArrayList<String>()
        val used = HashSet<String>()
        for ((index, uri) in uris.withIndex()) {
            val name = uniqueName(safeName(queryName(ctx, uri), index), used)
            val dst = File(dir, name)
            val ok = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    dst.outputStream().use { output -> input.copyTo(output) }
                } ?: return@runCatching false
                dst.length() > 0L
            }.getOrDefault(false)
            if (ok) {
                saved.add(name)
            } else {
                runCatching { dst.delete() }
            }
        }
        if (saved.isNotEmpty()) {
            val arr = JSONArray()
            saved.forEach { arr.put(it) }
            prefs(ctx).edit().putString(PENDING_IMAGES, arr.toString()).apply()
        }
        return saved
    }

    private fun queryName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()

    /** 只保留文件名本身：去掉路径分隔符、控制字符和异常长的名字。 */
    private fun safeName(raw: String?, index: Int): String {
        val base = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.map { ch ->
            if (ch.code < 0x20 || ch == '/' || ch == '\\' || ch == ':' || ch == '*' ||
                ch == '?' || ch == '"' || ch == '<' || ch == '>' || ch == '|'
            ) '_' else ch
        }.joinToString("").trim().trim('.')
        if (cleaned.isEmpty()) return "分享的图片_${index + 1}.png"
        if (cleaned.length <= 80) return cleaned
        val dot = cleaned.lastIndexOf('.')
        return if (dot in 1..20) cleaned.take(60) + cleaned.substring(dot) else cleaned.take(80)
    }

    private fun uniqueName(name: String, used: MutableSet<String>): String {
        var candidate = name
        var n = 1
        while (!used.add(candidate.lowercase())) {
            val dot = name.lastIndexOf('.')
            candidate = if (dot in 1 until name.length - 1) {
                "${name.substring(0, dot)}_${++n}${name.substring(dot)}"
            } else {
                "${name}_${++n}"
            }
        }
        return candidate
    }

    enum class Kind { Text, Image }
}
