package com.yuyan.imemodule.application

import android.annotation.SuppressLint
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import com.yuyan.imemodule.data.emojicon.YuyanEmojiCompat
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.data.theme.ThemeManager.prefs
import com.yuyan.imemodule.database.DataBaseKT
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.service.ClipboardHelper
import com.yuyan.imemodule.service.InputDispatcher
import com.yuyan.imemodule.utils.AssetUtils.copyFileOrDir
import com.yuyan.imemodule.utils.thread.ThreadPoolUtils

class Launcher {
    lateinit var context: Context
        private set

    fun initData(context: Context) {
        this.context = context
        currentInit()
        onInitDataChildThread()
    }

    private fun currentInit() {
        AppPrefs.init(PreferenceManager.getDefaultSharedPreferences(context))
        ThemeManager.init(context.resources.configuration)
        ClipboardHelper.init()
    }

    /**
     * 可以在子线程初始化的操作
     */
    private fun onInitDataChildThread() {
        ThreadPoolUtils.executeSingleton {
            // 花花：建库查询挪到后台，不占主线程（冷启动更快弹键盘）
            runCatching { DataBaseKT.instance.sideSymbolDao().getAllSideSymbolPinyin() }
            // 复制词库文件
            val dataDictVersion = AppPrefs.getInstance().internal.dataDictVersion.getValue()
            if (dataDictVersion < CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM) {
                //rime词库
                copyFileOrDir(context, "rime", "", CustomConstant.RIME_DICT_PATH, true)
                runCatching { com.yuyan.inputmethod.HwData.ensure(context, force = true) }
                AppPrefs.getInstance().internal.dataDictVersion.setValue(CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM)
            }
            // 花花：手写数据缺失就补复制（导入别的手机的用户数据会带过来版本号，导致没复制过）
            // 花花：只查文件、不加载手写引擎；没有完成标记（含复制到一半被打断）就整目录重来
            runCatching { com.yuyan.inputmethod.HwData.ensure(context) }
            // 花花：删除已去除的笔画、乱序17词库，释放空间
            listOf("stroke.prism.bin", "stroke.table.bin", "stroke.reverse.bin", "double_pinyin_ls17.prism.bin").forEach {
                runCatching { java.io.File(CustomConstant.RIME_DICT_PATH, "build/$it").delete() }
            }
            InputDispatcher.resetIme()  // 花花：后台加载引擎，完成后主线程补上排队按键
            YuyanEmojiCompat.init(context)
            //初始化键盘主题
            val isFollowSystemDayNight = prefs.followSystemDayNightTheme.getValue()
            if (isFollowSystemDayNight) {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
            // 花花：数据完整且上次没崩，才在后台提前加载手写引擎，第一次手写不用等
            runCatching { com.yuyan.inputmethod.HWEngine.prewarm() }
        }
    }

    companion object {
        @SuppressLint("StaticFieldLeak")
        val instance = Launcher()
    }
}
