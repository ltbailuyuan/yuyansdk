package com.yuyan.imemodule.service

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.application.Launcher
import com.yuyan.inputmethod.core.Rime
import com.yuyan.inputmethod.util.T9PinYinUtils
import java.io.File
import java.io.RandomAccessFile

/**
 * 花花：词库 / 语法模型自检。
 *
 * 起因（2026-12，华为 P30）：清理软件把 Android/data 里导入的语法模型删了，之后怎么切方案都只出字母、
 * 不出中文，也没有任何提示，只能清数据重来。现在每次加载引擎前后都做这几件事：
 *  1. 语法模型 huahua.gram：没了、只剩一半、文件头不对，就自动关掉语法增强（坏文件删掉，
 *     有疑问的挪成 huahua.gram.off），引擎只用内置词库，中文照常出；
 *  2. 内置词库/方案文件（安装包 assets/rime 里带的）缺了、空了、被截断，就从安装包补回来；
 *  3. 加载完试打一个 "ni"，候选里没有汉字就再退一步：先停语法模型，再强制重铺内置词库；
 *  4. 带着语法模型加载时连着崩两次，也自动停掉语法模型（和手写的保护一样）。
 * 自动处理后弹一条提示，设置 → 其他 → 语法模型里也会写明原因，不再一声不吭。
 *
 * 只在后台线程调用（EngineLoader 的加载线程），通知会切回主线程。
 */
object RimeHealth {
    private const val TAG = "HuahuaHealth"
    const val GRAM_FILE = "huahua.gram"
    const val GRAM_OFF_FILE = "huahua.gram.off"

    /** octagram 语法模型文件头：32 字节格式串 + 校验(u32) + 双数组单元数(u32) + 偏移(u32)，之后是数据 */
    private const val GRAM_MAGIC = "Rime::Grammar/"
    private const val GRAM_HEADER = 44L

    private const val KEY_IMPORTED = "gram_imported"
    private const val KEY_DISABLED_REASON = "gram_disabled_reason"
    private const val KEY_LOAD_STRIKES = "gram_load_strikes"
    private const val KEY_ASSET_SIZES_VER = "asset_sizes_ver"
    private const val KEY_ASSET_SIZES = "asset_sizes"

    /** 不覆盖用户自己的状态文件（缺了才补） */
    private val keepIfPresent = setOf("user.yaml", "installation.yaml")

    private val main = Handler(Looper.getMainLooper())
    private val ctx: Context get() = Launcher.instance.context
    private val prefs: SharedPreferences
        get() = ctx.getSharedPreferences("huahua_rime_health", Context.MODE_PRIVATE)

    private val root get() = File(CustomConstant.RIME_DICT_PATH)
    val gramFile get() = File(root, GRAM_FILE)
    val gramOffFile get() = File(root, GRAM_OFF_FILE)

    /** 本次加载是否带着语法模型（用于连崩计数） */
    @Volatile private var loadingWithGram = false

    // ---------------- 语法模型 ----------------

    /** 检查 .gram 文件是否完整：文件头对、长度和头里记的一致。返回 null 表示没问题，否则是原因 */
    fun gramProblem(f: File): String? {
        if (!f.isFile) return "文件不存在"
        val len = f.length()
        if (len < GRAM_HEADER) return "文件不完整（只有 $len 字节）"
        return try {
            RandomAccessFile(f, "r").use { raf ->
                val head = ByteArray(GRAM_HEADER.toInt())
                raf.readFully(head)
                val magic = String(head, 0, GRAM_MAGIC.length, Charsets.US_ASCII)
                if (magic != GRAM_MAGIC) return "不是语法模型文件（文件头不对）"
                val units = (head[36].toLong() and 0xff) or ((head[37].toLong() and 0xff) shl 8) or
                    ((head[38].toLong() and 0xff) shl 16) or ((head[39].toLong() and 0xff) shl 24)
                val expect = GRAM_HEADER + units * 4
                if (units <= 0 || len < expect) "文件被截断（应有 ${mb(expect)}，实际 ${mb(len)}）" else null
            }
        } catch (t: Throwable) {
            "读取失败：${t.message}"
        }
    }

    /** 导入成功后调用 */
    fun onGramImported() {
        gramOffFile.delete()
        prefs.edit().putBoolean(KEY_IMPORTED, true).remove(KEY_DISABLED_REASON).putInt(KEY_LOAD_STRIKES, 0).commit()
    }

    /** 用户在设置里主动删除后调用 */
    fun onGramRemovedByUser() {
        gramOffFile.delete()
        prefs.edit().putBoolean(KEY_IMPORTED, false).remove(KEY_DISABLED_REASON).putInt(KEY_LOAD_STRIKES, 0).commit()
    }

    /** 设置页显示用：语法模型被自动关掉的原因，没有则 null */
    fun disabledReason(): String? = prefs.getString(KEY_DISABLED_REASON, null)

    /** 设置页「重新启用」：把挪开的 huahua.gram.off 放回去（文件本身必须完整） */
    fun reEnableGram(): String? {
        val off = gramOffFile
        gramProblem(off)?.let { return it }
        if (!off.renameTo(gramFile)) return "无法恢复文件"
        prefs.edit().putBoolean(KEY_IMPORTED, true).remove(KEY_DISABLED_REASON).putInt(KEY_LOAD_STRIKES, 0).commit()
        return null
    }

    /**
     * 关掉语法增强。[keepFile]=true 时把文件挪成 .off（文件可能没坏，留着能重新启用），
     * 否则直接删掉（坏文件，留着也没用还占空间）。
     */
    private fun disableGram(reason: String, keepFile: Boolean) {
        val f = gramFile
        if (f.exists()) {
            if (keepFile) {
                gramOffFile.delete()
                if (!f.renameTo(gramOffFile)) f.delete()
            } else {
                f.delete()
            }
        }
        prefs.edit().putBoolean(KEY_IMPORTED, false).putString(KEY_DISABLED_REASON, reason)
            .putInt(KEY_LOAD_STRIKES, 0).commit()
        Log.w(TAG, "grammar disabled: $reason")
        notifyUser("语法模型$reason，已自动关闭语法增强，改用内置词库，中文照常打。可在 设置 → 其他 重新导入。")
    }

    // ---------------- 加载前 / 加载后 ----------------

    /** 引擎加载前调用（后台线程，持有加载锁） */
    fun beforeLoad() {
        runCatching { checkGramBeforeLoad() }.onFailure { Log.e(TAG, "gram check", it) }
        runCatching {
            val fixed = repairBuiltins(force = false)
            if (fixed > 0) notifyUser("内置词库有 $fixed 个文件丢失或损坏，已自动从安装包恢复。")
        }.onFailure { Log.e(TAG, "builtin repair", it) }
        loadingWithGram = gramFile.exists()
        if (loadingWithGram) {
            // 先记一次“正在带模型加载”，加载完成后清零；连着两次没清零说明加载时进程挂了
            prefs.edit().putInt(KEY_LOAD_STRIKES, prefs.getInt(KEY_LOAD_STRIKES, 0) + 1).commit()
        }
    }

    private fun checkGramBeforeLoad() {
        // 导入到一半被打断的残留（10 分钟内的可能正在导入，不碰）
        File(root, "$GRAM_FILE.tmp").takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() > 600_000 }?.delete()
        val f = gramFile
        if (f.exists()) {
            prefs.edit().putBoolean(KEY_IMPORTED, true).apply()
            val strikes = prefs.getInt(KEY_LOAD_STRIKES, 0)
            if (strikes >= 2) {
                disableGram("加载时连续出错", keepFile = true)
                return
            }
            gramProblem(f)?.let { disableGram("损坏：$it", keepFile = false) }
        } else if (prefs.getBoolean(KEY_IMPORTED, false)) {
            // 导入过、现在不见了：多半是被清理软件删了
            disableGram("文件不见了（可能被清理软件删除）", keepFile = false)
        }
    }

    /**
     * 引擎加载完调用（后台线程，持有加载锁）。试打一下，出不来汉字就逐级退回。
     * 返回 true 表示做了补救、需要再加载一次（调用方负责）。
     */
    fun afterLoad(schema: String, attempt: Int): Boolean {
        prefs.edit().putInt(KEY_LOAD_STRIKES, 0).commit()
        if (!isChineseSchema(schema)) return false
        val ok = runCatching { probeChinese(schema) }.getOrElse { Log.e(TAG, "probe", it); true }
        if (ok) return false
        Log.w(TAG, "probe failed (schema=$schema, attempt=$attempt, gram=${gramFile.exists()})")
        return when {
            gramFile.exists() -> { disableGram("加载后打不出中文", keepFile = true); true }
            attempt <= 1 -> {
                val n = runCatching { repairBuiltins(force = true) }.getOrDefault(0)
                notifyUser("词库加载异常，已从安装包重新铺好内置词库（$n 个文件）。")
                true
            }
            else -> {
                notifyUser("花花词库加载失败，只能先打字母。请到 设置 → 应用 → 花花输入法 清除数据后重试。")
                false
            }
        }
    }

    private fun isChineseSchema(schema: String) =
        schema == CustomConstant.SCHEMA_ZH_QWERTY || schema == CustomConstant.SCHEMA_ZH_T9 ||
            schema.startsWith(CustomConstant.SCHEMA_ZH_DOUBLE_FLYPY)

    /** 直接对引擎打 "ni"，看候选里有没有汉字；打完清掉，不提交、不写用户词频 */
    private fun probeChinese(schema: String): Boolean {
        val keys = if (schema == CustomConstant.SCHEMA_ZH_T9) "ni".map { T9PinYinUtils.pinyin2T9Key(it) } else "ni".toList()
        // 英文模式（ascii_mode）下本来就出字母，不算故障
        if (Rime.getRimeStatus()?.isAsciiMode == true) return true
        try {
            Rime.clearComposition()
            keys.forEach { Rime.processKey(it.code, 0) }
            val cands = Rime.context?.candidates.orEmpty()
            return cands.take(10).any { c -> c.text.any { ch -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN } }
        } finally {
            runCatching { Rime.clearComposition() }
        }
    }

    // ---------------- 内置词库 ----------------

    /**
     * 对照安装包 assets/rime 补文件：缺的、空的、Rime 二进制文件头不对的、比安装包里短的，都从安装包重新复制。
     * [force]=true 时除 user.yaml/installation.yaml 外全部覆盖。返回补了几个文件。
     */
    fun repairBuiltins(force: Boolean): Int {
        val am = ctx.assets
        val sizes = cachedAssetSizes()
        var fixed = 0
        fun walk(path: String) {
            val children = am.list(path).orEmpty()
            if (children.isEmpty()) {
                val rel = path.removePrefix("rime/")
                val dest = File(root, rel)
                val bad = when {
                    force -> rel !in keepIfPresent || !dest.isFile
                    !dest.isFile || dest.length() <= 0 -> true
                    rel.endsWith(".bin") && rel.startsWith("build/") && !rel.contains("assoc") && !hasRimeHeader(dest) -> true
                    else -> sizes[rel]?.let { dest.length() < it } ?: false
                }
                if (bad) {
                    dest.parentFile?.mkdirs()
                    val tmp = File(dest.path + ".huahua_tmp")
                    am.open(path).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
                    if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
                    fixed++
                    Log.w(TAG, "restored $rel")
                }
            } else {
                children.forEach { walk("$path/$it") }
            }
        }
        walk("rime")
        return fixed
    }

    private fun hasRimeHeader(f: File): Boolean = try {
        RandomAccessFile(f, "r").use { raf ->
            val b = ByteArray(6); raf.readFully(b); String(b, Charsets.US_ASCII) == "Rime::"
        }
    } catch (_: Throwable) { false }

    /** 安装包里各文件的大小（assets 多数是压缩的，拿不到长度），每个版本只在后台数一次 */
    private fun cachedAssetSizes(): Map<String, Long> {
        val ver = runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${pi.lastUpdateTime}"
        }.getOrDefault("0")
        if (prefs.getString(KEY_ASSET_SIZES_VER, null) == ver) {
            return prefs.getString(KEY_ASSET_SIZES, "").orEmpty().split('\n').mapNotNull {
                val i = it.lastIndexOf('\t'); if (i <= 0) null else it.substring(0, i) to (it.substring(i + 1).toLongOrNull() ?: return@mapNotNull null)
            }.toMap()
        }
        return emptyMap()
    }

    /** 加载完成后在后台空闲时调用：数一遍安装包文件大小存起来，供下次对比截断 */
    fun rememberAssetSizesIfNeeded() {
        runCatching {
            val ver = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
            if (prefs.getString(KEY_ASSET_SIZES_VER, null) == ver) return
            val am = ctx.assets
            val sb = StringBuilder()
            val buf = ByteArray(1 shl 16)
            fun walk(path: String) {
                val children = am.list(path).orEmpty()
                if (children.isEmpty()) {
                    var n = 0L
                    am.open(path).use { s -> while (true) { val r = s.read(buf); if (r <= 0) break; n += r } }
                    sb.append(path.removePrefix("rime/")).append('\t').append(n).append('\n')
                } else children.forEach { walk("$path/$it") }
            }
            walk("rime")
            prefs.edit().putString(KEY_ASSET_SIZES, sb.toString()).putString(KEY_ASSET_SIZES_VER, ver).apply()
        }.onFailure { Log.e(TAG, "asset sizes", it) }
    }

    // ---------------- 运行中 ----------------

    /**
     * 键盘弹出时（后台线程，最多 30 秒一次）的快速检查：导入过的语法模型不见了、
     * 当前方案的关键文件没了，就返回 true，让调用方在后台重新加载一次引擎。
     */
    fun needsReload(schema: String): Boolean {
        if (prefs.getBoolean(KEY_IMPORTED, false) && !gramFile.exists()) return true
        if (!isChineseSchema(schema)) return false
        val must = listOf("default.yaml", "$schema.schema.yaml", "build/pinyin.table.bin", "build/$schema.prism.bin")
        return must.any { val f = File(root, it); !f.isFile || f.length() <= 0 }
    }

    private fun notifyUser(msg: String) {
        main.post { runCatching { Toast.makeText(ctx, "花花：$msg", Toast.LENGTH_LONG).show() } }
    }

    private fun mb(n: Long) = "%.1f MB".format(n / 1048576.0)
}
