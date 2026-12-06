package com.yuyan.inputmethod

import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.callback.IHandWritingCallBack
import com.yuyan.imemodule.libs.pinyin4j.PinyinHelper
import com.yuyan.imemodule.libs.pinyin4j.format.HanyuPinyinCaseType
import com.yuyan.imemodule.libs.pinyin4j.format.HanyuPinyinOutputFormat
import com.yuyan.imemodule.libs.pinyin4j.format.HanyuPinyinToneType
import com.yuyan.imemodule.libs.pinyin4j.format.HanyuPinyinVCharType
import com.yuyan.inputmethod.core.CandidateListItem
import com.yuyan.inputmethod.core.HandWriting

object HWEngine {
    private var mHanyuPinyinOutputFormat: HanyuPinyinOutputFormat

    /** 手写数据是否完整（只看文件，不加载引擎） */
    fun dataReady(): Boolean = HwData.dataReady()

    private var recopied = false   // 本次运行是否已强制重解压过
    private var diagOkWritten = false
    private var diagFailCount = 0

    /**
     * 花花：原生引擎初始化守卫。原生层 abort 时 Java 抓不到，进程直接没了。
     * 初始化前写守卫文件、成功后删掉；下次启动发现守卫还在，说明上次死在初始化里：
     * 第一次就删数据重解压再试，第二次还死就本机停用手写，保证输入法能打开。
     */
    private val guard get() = java.io.File(Launcher.instance.context.filesDir, "hw_init_guard")

    fun disabled(): Boolean = runCatching { guard.readText().trim().toInt() >= 2 }.getOrDefault(false)

    /** 花花：强制删掉重解压手写数据 */
    private fun recopyData() {
        recopied = true
        HandWriting.resetInit()
        runCatching { HwData.ensure(Launcher.instance.context, force = true) }
    }

    private fun tryInit(): Boolean {
        if (HandWriting.initialized) return true
        val crashed = runCatching { if (guard.exists()) guard.readText().trim().toInt() else 0 }.getOrDefault(1)
        if (crashed >= 2) {
            writeDiag("disabled", "native init crashed twice, handwriting disabled on this device")
            return false
        }
        if (crashed == 1 && !recopied) recopyData()
        if (!dataReady()) runCatching { HwData.ensure(Launcher.instance.context) }
        if (!dataReady()) return false
        runCatching { guard.writeText((crashed + 1).toString()) }
        val ok = runCatching {
            if (!HandWriting.init(Launcher.instance.context)) false
            else { HandWriting.setProperties(); HandWriting.selectInputMode(5); true }
        }.getOrDefault(false)
        if (ok) runCatching { guard.delete() }
        else runCatching { guard.writeText(crashed.toString()) }  // 正常失败（没崩）不计数
        return ok
    }

    /** 花花：引擎没起来时再试；数据在却起不来就重解压一次再试 */
    @Synchronized
    private fun ensureInit(): Boolean {
        if (tryInit()) return true
        if (!recopied && !disabled()) { recopyData(); return tryInit() }
        return false
    }

    /**
     * 花花：后台提前加载手写引擎，第一次手写不用等。
     * 只在用过手写、数据有完成标记、且上次初始化没崩过（没有守卫文件）时才做；
     * 万一还是崩了，守卫文件会留下，下次启动就不再提前加载，回到首次手写时才加载。
     */
    fun prewarm() {
        // 花花：只给用过手写的人预加载，不用手写的人不白占内存和电
        if (HandWriting.initialized || !usedMarker.exists() || !dataReady() || guard.exists()) return
        runCatching { synchronized(this) { tryInit() } }
    }

    /** 花花：用过手写的标记，有它才在启动时预加载 */
    private val usedMarker get() = java.io.File(Launcher.instance.context.filesDir, "hw_used")
    private var usedMarked = false

    /** 花花：手写诊断写进崩溃日志目录，导出崩溃日志时一起带出 */
    private fun writeDiag(stage: String, detail: String) {
        runCatching {
            val dir = java.io.File(Launcher.instance.context.filesDir, "crash_logs").apply { mkdirs() }
            val hw = java.io.File(com.yuyan.imemodule.application.CustomConstant.HW_DICT_PATH)
            val files = hw.walkTopDown().filter { it.isFile }.toList()
            val text = buildString {
                append("time=").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())).append('\n')
                append("stage=").append(stage).append('\n')
                append("detail=").append(detail).append('\n')
                append("hwDir=").append(hw.path).append('\n')
                append("dataReady=").append(dataReady()).append(" initialized=").append(HandWriting.initialized)
                    .append(" recopied=").append(recopied).append('\n')
                append("fileCount=").append(files.size).append(" totalBytes=").append(files.sumOf { it.length() }).append('\n')
                files.forEach { append(it.path.removePrefix(hw.path)).append(' ').append(it.length()).append('\n') }
            }
            java.io.File(dir, "hw_diag.txt").writeText(text)
        }
    }

    init {
        // 花花：不在这里初始化原生引擎，第一次手写时才初始化（App 启动不再碰手写库）
        mHanyuPinyinOutputFormat = HanyuPinyinOutputFormat()
        mHanyuPinyinOutputFormat.caseType = HanyuPinyinCaseType.LOWERCASE
        mHanyuPinyinOutputFormat.toneType = HanyuPinyinToneType.WITH_TONE_MARK
        mHanyuPinyinOutputFormat.vCharType = HanyuPinyinVCharType.WITH_U_UNICODE
    }

    private fun recognize(points: IntArray): Array<String?>? {
        if (!HandWriting.initialized) return null
        return runCatching {
            HandWriting.reset()
            HandWriting.inputHWPoints(points)
            HandWriting.getCandidatesPyComposition()?.getOrNull(0)
        }.getOrNull()
    }

    fun recognitionData(strokes: MutableList<Short?>, recogResult: IHandWritingCallBack){
        if (!ensureInit()) {   // 花花：手写数据没就绪/本机已停用就不识别，不闪退
            writeDiag("init_failed", "ensureInit=false")
            return
        }
        if (!usedMarked) { usedMarked = true; runCatching { usedMarker.createNewFile() } }
        val intArray = strokes.toMutableList().filterNotNull().map { it.toInt() }.toIntArray()
        var candidates = recognize(intArray)
        if (candidates == null && !recopied) {   // 引擎起来了但识别返回空：重解压一次再试
            writeDiag("null_result_before_recopy", "points=${intArray.size}")
            synchronized(this) { recopyData(); tryInit() }
            candidates = recognize(intArray)
        }
        if ((candidates == null || candidates.isEmpty()) && diagFailCount++ < 3) {
            writeDiag("no_candidates", "points=${intArray.size} result=${if (candidates == null) "null" else "empty"}")
        } else if (!diagOkWritten) {
            diagOkWritten = true
            writeDiag("ok", "points=${intArray.size} candidates=${candidates?.size} first=${candidates?.firstOrNull()}")
        }
        val result = candidates
        if (result != null && result.isNotEmpty()) {
            val recogResultData = recogResult
            val recogResultItems = ArrayList<CandidateListItem>()
            for (candidate in result) {
                if (candidate == null) continue
                recogResultItems.add(
                    CandidateListItem(
                        PinyinHelper.toHanYuPinyin(candidate, mHanyuPinyinOutputFormat, "'").ifEmpty { candidate }, candidate
                    )
                )
            }
            recogResultData.onSucess(recogResultItems.toTypedArray())
        }
    }
}