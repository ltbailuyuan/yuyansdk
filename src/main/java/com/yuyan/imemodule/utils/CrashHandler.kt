package com.yuyan.imemodule.utils

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.os.Build
import java.io.*
import java.lang.Exception
import java.text.SimpleDateFormat
import java.util.*
import java.lang.reflect.Field
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import kotlin.system.exitProcess

class CrashHandler private constructor() : Thread.UncaughtExceptionHandler {

    private var mContext: Context? = null
    private val mInfoMap: HashMap<String, String> = HashMap()
    private val mFormatter = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.getDefault())
    private var mDefaultHandler: Thread.UncaughtExceptionHandler? = null

    companion object {
        val instance: CrashHandler by lazy(mode = LazyThreadSafetyMode.SYNCHRONIZED) {
            CrashHandler()
        }

        /** 花花：没崩但出错的地方也记一笔（比如引导页打不开选择框），同样存到下载文件夹 */
        fun logNonFatal(tag: String, ex: Throwable) {
            runCatching {
                instance.collectDeviceInfo(instance.mContext)
                instance.saveCrashInfoToFile(RuntimeException("非崩溃记录：$tag", ex), "warn")
            }
        }
    }

    fun init(context: Context) {
        mContext = context.applicationContext
        mDefaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (!handleException(throwable) && mDefaultHandler != null) {
            mDefaultHandler!!.uncaughtException(thread, throwable)
        } else {
            try {
                Thread.sleep(2000)
            } catch (e: InterruptedException) {
                e.printStackTrace()
            }
            android.os.Process.killProcess(android.os.Process.myPid())
            exitProcess(1)
        }
    }

    private fun handleException(ex: Throwable?): Boolean {
        if (ex == null) {
            return false
        }
        collectDeviceInfo(mContext)
        saveCrashInfoToFile(ex)
        return true
    }

    private fun saveToDownloads(ctx: Context, fileName: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/花花输入法")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        } else {
            // 安卓9及以下：存到 Android/data/包名/files/crash_logs，不用申请权限
            val dir = File(ctx.getExternalFilesDir(null), "crash_logs").apply { mkdirs() }
            File(dir, fileName).writeText(text)
        }
    }

    private fun collectDeviceInfo(ctx: Context?) {
        ctx?.let { context ->
            try {
                val pm: PackageManager = context.packageManager
                val pi: PackageInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES)
                pi.let {
                    mInfoMap["versionName"] = pi.versionName ?: "null"
                    mInfoMap["versionCode"] = pi.versionCode.toString()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        val fields: Array<Field> = Build::class.java.declaredFields
        for (field in fields) {
            try {
                field.isAccessible = true
                mInfoMap[field.name] = field.get(null)?.toString() ?: "null"
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun saveCrashInfoToFile(ex: Throwable, prefix: String = "crash"): String? {
        val sb = StringBuilder()
        sb.append("=============Build=================\n")
        for ((key, value) in mInfoMap) {
            sb.append("$key=$value\n")
        }
        sb.append("\n=============Throwable=================\n")
        val writer = StringWriter()
        val printWriter = PrintWriter(writer)
        ex.printStackTrace(printWriter)
        var cause: Throwable? = ex.cause
        while (cause != null) {
            cause.printStackTrace(printWriter)
            cause = cause.cause
        }
        printWriter.close()
        val result = writer.toString()
        sb.append(result)
        return try {
            val timestamp = System.currentTimeMillis()
            val time = mFormatter.format(Date())
            val fileName = "$prefix-$time-$timestamp.log"
            val outputDir = File(mContext?.filesDir, "crash_logs")
            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }
            val outputFile = File(outputDir, fileName)
            val fos = FileOutputStream(outputFile)
            fos.write(sb.toString().toByteArray())
            fos.close()
            // 花花：再存一份到「下载/花花输入法」，进不了设置页也能用文件管理看到
            mContext?.let { ctx -> runCatching { saveToDownloads(ctx, fileName, sb.toString()) } }

            outputFile.absolutePath // 返回保存的文件路径
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}