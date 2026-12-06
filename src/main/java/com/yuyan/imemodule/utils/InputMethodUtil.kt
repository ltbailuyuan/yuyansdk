package com.yuyan.imemodule.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.service.ImeService

object InputMethodUtil {

    @JvmField
    val serviceName: String = ImeService::class.java.name

    @JvmField
    val componentName: String =
        ComponentName(Launcher.instance.context, ImeService::class.java).flattenToShortString()

    fun isEnabled(): Boolean = runCatching { isEnabledRaw() }.getOrDefault(false)

    private fun isEnabledRaw(): Boolean {
        return Launcher.instance.context.inputMethodManager.enabledInputMethodList.any {
            it.packageName == Launcher.instance.context.packageName && it.serviceName == serviceName
        }
    }

    fun isSelected(): Boolean = runCatching { isSelectedRaw() }.getOrDefault(false)

    private fun isSelectedRaw(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Launcher.instance.context.inputMethodManager.currentInputMethodInfo?.let {
                it.packageName == Launcher.instance.context.packageName && it.serviceName == serviceName
            } ?: false
        } else {
            getSecureSettings(Settings.Secure.DEFAULT_INPUT_METHOD) == componentName
        }
    }

    fun startSettingsActivity(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Throwable) {
            CrashHandler.logNonFatal("ACTION_INPUT_METHOD_SETTINGS", e)
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    /** 花花：选择框弹不出来（个别系统会抛异常）就记日志并转去系统输入法设置 */
    fun showPicker(context: Context = Launcher.instance.context) {
        try {
            Launcher.instance.context.inputMethodManager.showInputMethodPicker()
        } catch (e: Throwable) {
            CrashHandler.logNonFatal("showInputMethodPicker", e)
            runCatching {
                android.widget.Toast.makeText(context, com.yuyan.imemodule.R.string.setup_picker_failed, android.widget.Toast.LENGTH_LONG).show()
            }
            runCatching { startSettingsActivity(context) }
        }
    }
}