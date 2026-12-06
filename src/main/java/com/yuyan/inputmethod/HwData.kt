package com.yuyan.inputmethod

import android.content.Context
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.utils.AssetUtils
import java.io.File

/**
 * 花花：手写数据的复制与校验。
 * 这里没有 init 块，也不碰原生库，App 启动时调用不会加载手写引擎。
 * 小米上手写引擎读到复制了一半的数据会在原生层直接 abort（Java 拦不住），
 * 所以复制完整后才写完成标记，没标记就整目录删掉重来。
 */
object HwData {
    private const val MARK_NAME = ".huahua_hw_ok"
    private const val MARK_VALUE = "hw-v2"

    private val dir get() = File(CustomConstant.HW_DICT_PATH)
    private val mark get() = File(dir, MARK_NAME)

    fun dataReady(): Boolean =
        File(dir, "files/sogouhw/Chinese/model/Chinese_weights.data").exists() &&
            runCatching { mark.readText() == MARK_VALUE }.getOrDefault(false)

    /** 数据不完整（或 force）就删掉整个目录重新复制，完成后写标记 */
    @Synchronized
    fun ensure(context: Context, force: Boolean = false) {
        if (!force && dataReady()) return
        runCatching { mark.delete() }
        runCatching { dir.deleteRecursively() }
        dir.mkdirs()
        AssetUtils.copyFileOrDir(context, "hw", "", dir.path, true)
        if (File(dir, "files/sogouhw/Chinese/model/Chinese_weights.data").exists()) {
            runCatching { mark.writeText(MARK_VALUE) }
        }
    }
}
