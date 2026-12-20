package com.yuyan.imemodule.ui.fragment

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.Bundle
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.yuyan.imemodule.utils.clipboardManager
import com.yuyan.imemodule.voice.AsrModelRegistry
import com.yuyan.imemodule.voice.VoiceModelManager
import com.yuyan.imemodule.voice.VoicePermissionActivity
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceScreen
import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.manager.UserDataManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.service.EngineLoader
import com.yuyan.imemodule.ui.activity.LauncherActivity
import com.yuyan.imemodule.ui.fragment.base.ManagedPreferenceFragment
import com.yuyan.imemodule.utils.AppUtil
import com.yuyan.imemodule.utils.addPreference
import com.yuyan.imemodule.utils.addCategory
import androidx.preference.PreferenceGroup
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import com.yuyan.imemodule.utils.importErrorDialog
import com.yuyan.imemodule.utils.queryFileName
import com.yuyan.imemodule.utils.TimeUtils
import com.yuyan.imemodule.view.preference.ManagedPreference
import com.yuyan.imemodule.view.widget.withLoadingDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable

private val imeHideIcon = AppPrefs.getInstance().other.imeHideIcon

private val switchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, value ->
    val componentName = ComponentName(Launcher.instance.context.packageName, LauncherActivity::class.java.name)
    Launcher.instance.context.packageManager.setComponentEnabledSetting(componentName, if(value) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
}

private const val GRAM_FILE = "huahua.gram"

/** 花花：可下载的语法模型（导入后都存为 huahua.gram，文件名无所谓） */
private class GramDownload(val title: String, val size: String, val desc: String, val url: String)

private val GRAM_DOWNLOADS = listOf(
    GramDownload("八股文（推荐）", "39MB", "Rime 官方语法模型，体积小，日常打字够用",
        "https://raw.githubusercontent.com/lotem/rime-octagram-data/hans/zh-hans-t-essay-bgw.gram"),
    GramDownload("万象 LTS", "373MB", "目前用的人最多、整句最准，体积大，务必连 Wi-Fi",
        "https://github.com/amzxyz/RIME-LMDG/releases/download/LTS/wanxiang-lts-zh-hans.gram"),
)

/** 下载弹窗的一项：第一行粗体“序号. 名称 · 大小”，第二行灰色小字说明，上下留一点空 */
private fun downloadItem(index: Int, title: String, size: String, desc: String): CharSequence {
    val sb = SpannableStringBuilder()
    fun gap() { val st = sb.length; sb.append("\n"); sb.setSpan(AbsoluteSizeSpan(6, true), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    gap()
    val t0 = sb.length
    sb.append("$index. $title · $size")
    sb.setSpan(StyleSpan(Typeface.BOLD), t0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    sb.append("\n")
    val d0 = sb.length
    sb.append(desc)
    sb.setSpan(RelativeSizeSpan(0.85f), d0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    sb.setSpan(ForegroundColorSpan(Color.GRAY), d0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    gap()
    return sb
}

class OtherSettingsFragment: ManagedPreferenceFragment(AppPrefs.getInstance().other){

    private var exportTimestamp = System.currentTimeMillis()
    private lateinit var exportLauncher: ActivityResultLauncher<String>
    private lateinit var importLauncher: ActivityResultLauncher<String>
    private lateinit var gramLauncher: ActivityResultLauncher<String>
    private lateinit var voiceLauncher: ActivityResultLauncher<String>

    override fun onStart() {
        super.onStart()
        imeHideIcon.registerOnChangeListener(switchKeyListener)
    }

    override fun onStop() {
        super.onStop()
        imeHideIcon.unregisterOnChangeListener(switchKeyListener)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        val name = cr.queryFileName(uri) ?: return@withContext
                        if (!name.endsWith(".zip")) {
                            ctx.importErrorDialog(R.string.exception_user_data_filename, name)
                            return@withContext
                        }
                        try {
                            val inputStream = cr.openInputStream(uri)!!
                            UserDataManager.import(inputStream).getOrThrow()
                            lifecycleScope.launch(NonCancellable + Dispatchers.Main) {
                                delay(400L)
                                AppUtil.exit()
                            }
                            withContext(Dispatchers.Main) {
                                AppUtil.showRestartNotification(ctx)
                                Toast.makeText(ctx, R.string.user_data_imported, Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            ctx.importErrorDialog(e)
                        }
                    }
                }
            }
        // 花花：导入语法模型（.gram），放到 Rime 用户目录 huahua.gram，重启后生效
        gramLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        val name = cr.queryFileName(uri) ?: return@withContext
                        if (!name.endsWith(".gram", ignoreCase = true)) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(ctx, "请选择 .gram 语法模型文件", Toast.LENGTH_LONG).show()
                            }
                            return@withContext
                        }
                        try {
                            val target = java.io.File(CustomConstant.RIME_DICT_PATH, GRAM_FILE)
                            val tmp = java.io.File(CustomConstant.RIME_DICT_PATH, "$GRAM_FILE.tmp")
                            cr.openInputStream(uri)!!.use { input ->
                                tmp.outputStream().use { input.copyTo(it) }
                            }
                            // 花花：先查完整性，坏文件/下载一半的文件不替换现有模型
                            val problem = com.yuyan.imemodule.service.RimeHealth.gramProblem(tmp)
                            if (problem != null) {
                                tmp.delete()
                                withContext(Dispatchers.Main) {
                                    AlertDialog.Builder(ctx).setTitle("语法模型不能用")
                                        .setMessage("$problem。\n可能没下载完，请重新下载后再导入。")
                                        .setPositiveButton(android.R.string.ok, null).show()
                                }
                                return@withContext
                            }
                            if (!tmp.renameTo(target)) {
                                tmp.copyTo(target, overwrite = true); tmp.delete()
                            }
                            com.yuyan.imemodule.service.RimeHealth.onGramImported()
                            withContext(Dispatchers.Main) {
                                Toast.makeText(ctx, "语法模型已导入，正在加载…", Toast.LENGTH_SHORT).show()
                                EngineLoader.reloadAsync {
                                    Toast.makeText(ctx.applicationContext, "语法模型已生效", Toast.LENGTH_SHORT).show()
                                    if (isAdded) refreshScreen()
                                }
                            }
                        } catch (e: Exception) {
                            ctx.importErrorDialog(e)
                        }
                    }
                }
            }
        // 花花：导入离线语音模型（直接选浏览器下载的 .tar.bz2 压缩包，不用解压）
        voiceLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                lifecycleScope.withLoadingDialog(ctx) {
                    val name = withContext(Dispatchers.IO) { ctx.contentResolver.queryFileName(uri) }
                    val err = withContext(NonCancellable + Dispatchers.IO) {
                        VoiceModelManager.import(ctx, uri, name)
                    }
                    if (err != null) {
                        AlertDialog.Builder(ctx).setTitle("导入语音模型失败").setMessage(err)
                            .setPositiveButton(android.R.string.ok, null).show()
                    } else {
                        Toast.makeText(ctx, "语音模型已导入并设为当前：${VoiceModelManager.currentModelName()}", Toast.LENGTH_LONG).show()
                        if (!VoicePermissionActivity.hasPermission(ctx)) VoicePermissionActivity.request(ctx)
                        refreshScreen()
                    }
                }
            }
        exportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                lifecycleScope.withLoadingDialog(requireContext()) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        try {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            UserDataManager.export(outputStream).getOrThrow()
                        } catch (e: Exception) {
                            ctx.importErrorDialog(e)
                        }
                    }
                }
            }
    }

    private fun openDownload(url: String) {
        val ctx = requireContext()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            ctx.clipboardManager.setPrimaryClip(ClipData.newPlainText("url", url))
            Toast.makeText(ctx, "没有找到浏览器，下载地址已复制", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshScreen() {
        onCreatePreferences(null, null)  // 重建整页，刷新“已导入/未导入”状态
    }

    /** 花花：离线语音（导入多个模型、选当前用哪个、逐个删除、下载地址） */
    private fun addVoicePreferences(screen: PreferenceGroup) {
        val ctx = requireContext()
        val models = VoiceModelManager.listModels()
        val active = VoiceModelManager.activeModel()
        val summary = if (models.isNotEmpty()) "可以导入多个模型并都保留，在下面点选当前用哪个（重复导入同一个会覆盖它）"
            else "未导入。下载好后在这里选那个压缩包（不用解压）"
        screen.addPreference("① 下载语音模型", "用浏览器下载 .tar.bz2 压缩包（建议连 Wi-Fi），推荐第一个") {
            val profiles = AsrModelRegistry.profiles
            val items = profiles.mapIndexed { i, p ->
                val mb = p.size.removeSuffix("MB").toDoubleOrNull()?.let { "%.0fMB".format(it) } ?: p.size
                downloadItem(i + 1, p.shortName + if (i == 0) "（推荐）" else "", mb, p.description)
            }.toTypedArray()
            AlertDialog.Builder(ctx)
                .setTitle("选择要下载的语音模型")
                .setItems(items) { _, which -> openDownload(profiles[which].downloadUrl) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        screen.addPreference("② 导入语音模型", summary) {
            voiceLauncher.launch("*/*")
        }
        // 已导入的模型：单选（◉ 当前使用），点开可切换或删除
        for (m in models) {
            val isActive = m.id == active?.id
            val title = (if (isActive) "◉ " else "○ ") + m.name
            val sum = "%.0f MB · %s".format(m.sizeBytes / 1048576.0,
                if (isActive) "正在使用（点此可删除）" else "点此切换为当前模型，或删除")
            screen.addPreference(title, sum) {
                val actions = if (isActive) arrayOf("删除这个模型") else arrayOf("使用这个模型", "删除这个模型")
                AlertDialog.Builder(ctx)
                    .setTitle(m.name)
                    .setItems(actions) { _, which ->
                        if (!isActive && which == 0) {
                            VoiceModelManager.setActive(m.id)
                            Toast.makeText(ctx, "语音输入改用：${m.name}", Toast.LENGTH_SHORT).show()
                            refreshScreen()
                        } else {
                            AlertDialog.Builder(ctx)
                                .setTitle("删除语音模型")
                                .setMessage("确定删除「${m.name}」吗？释放约 %.0f MB。".format(m.sizeBytes / 1048576.0))
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    VoiceModelManager.delete(m.id)
                                    refreshScreen()
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        if (models.isNotEmpty() && !VoicePermissionActivity.hasPermission(ctx)) {
            screen.addPreference("允许使用麦克风", "语音输入需要麦克风权限（只在本机识别，不联网）") {
                VoicePermissionActivity.request(ctx)
            }
        }
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val ctx = requireContext()
        // 原有的开关（隐藏应用图标等）挪到最后一组
        val managed = (0 until screen.preferenceCount).map { screen.getPreference(it) }
        managed.forEach { screen.removePreference(it) }

        screen.addCategory("语法模型") {
            addPreference("① 下载语法模型", "用浏览器下载 .gram 文件，八股文小而够用，万象最准但很大") {
                val items = GRAM_DOWNLOADS.mapIndexed { i, g -> downloadItem(i + 1, g.title, g.size, g.desc) }.toTypedArray()
                AlertDialog.Builder(ctx)
                    .setTitle("选择要下载的语法模型")
                    .setItems(items) { _, which -> openDownload(GRAM_DOWNLOADS[which].url) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            val gramFile = java.io.File(CustomConstant.RIME_DICT_PATH, GRAM_FILE)
            val autoOff = com.yuyan.imemodule.service.RimeHealth.disabledReason()
            val gramSummary = if (gramFile.exists()) "已导入（%.1f MB），整句候选更准。再导入一个会替换它".format(gramFile.length() / 1048576.0)
                else if (autoOff != null) "已自动关闭：语法模型$autoOff。现在用内置词库，中文照常打；重新导入即可恢复"
                else "未导入。下载好后在这里选那个 .gram 文件，拼音候选和整句排序更聪明"
            addPreference("② 导入语法模型", gramSummary) {
                gramLauncher.launch("*/*")
            }
            val offFile = com.yuyan.imemodule.service.RimeHealth.gramOffFile
            if (!gramFile.exists() && offFile.exists()) {
                addPreference("重新启用语法模型", "文件还在（%.1f MB），被自动停用了。启用后若还打不出中文会再次自动停用".format(offFile.length() / 1048576.0)) {
                    lifecycleScope.launch {
                        val err = withContext(Dispatchers.IO) { com.yuyan.imemodule.service.RimeHealth.reEnableGram() }
                        if (err != null) {
                            Toast.makeText(ctx, "无法启用：$err，请重新导入", Toast.LENGTH_LONG).show()
                            if (isAdded) refreshScreen()
                        } else {
                            Toast.makeText(ctx, "正在加载语法模型…", Toast.LENGTH_SHORT).show()
                            EngineLoader.reloadAsync {
                                if (isAdded) refreshScreen()
                            }
                        }
                    }
                }
            }
            if (gramFile.exists() || offFile.exists()) {
                addPreference("删除语法模型", "释放空间，恢复为普通词频排序") {
                    AlertDialog.Builder(ctx)
                        .setTitle("删除语法模型")
                        .setMessage("确定删除语法模型吗？")
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            gramFile.delete()
                            com.yuyan.imemodule.service.RimeHealth.onGramRemovedByUser()
                            EngineLoader.reloadAsync {
                                Toast.makeText(ctx.applicationContext, "语法模型已删除", Toast.LENGTH_SHORT).show()
                                if (isAdded) refreshScreen()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }

        screen.addCategory("语音模型") {
            addVoicePreferences(this)
        }

        screen.addCategory("用户数据与其他") {
            addPreference(R.string.export_user_data) {
                lifecycleScope.launch {
                    exportTimestamp = System.currentTimeMillis()
                    exportLauncher.launch("yuyanIme_${TimeUtils.iso8601UTCDateTime(exportTimestamp)}.zip")
                }
            }
            addPreference(R.string.import_user_data) {
                AlertDialog.Builder(ctx)
                    .setIconAttribute(android.R.attr.alertDialogIcon)
                    .setTitle(R.string.import_user_data)
                    .setMessage(R.string.confirm_import_user_data)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        importLauncher.launch("application/zip")
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            managed.forEach { it.order = androidx.preference.Preference.DEFAULT_ORDER; addPreference(it) }
        }
    }
}