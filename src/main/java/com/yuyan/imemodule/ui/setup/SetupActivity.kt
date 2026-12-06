
package com.yuyan.imemodule.ui.setup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.yuyan.imemodule.utils.CrashHandler
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.yuyan.imemodule.R
import com.yuyan.imemodule.databinding.ActivitySetupBinding
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.ui.activity.SettingsActivity
import com.yuyan.imemodule.ui.setup.SetupPage.Companion.firstUndonePage
import com.yuyan.imemodule.ui.setup.SetupPage.Companion.isLastPage
import com.yuyan.imemodule.utils.InputMethodUtil
import com.yuyan.imemodule.utils.notificationManager
import com.yuyan.imemodule.utils.startActivity

class SetupActivity : FragmentActivity() {

    private lateinit var viewPager: ViewPager2

    private val viewModel: SetupViewModel by viewModels()

    private lateinit var prevButton: Button
    private lateinit var nextButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val binding = ActivitySetupBinding.inflate(layoutInflater)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val sysBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.root.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            windowInsets
        }
        setContentView(binding.root)
        // 花花：右上角「跳过」，选择框出问题时也能进设置页（看崩溃日志、改设置）
        binding.skipButton.apply {
            text = getString(R.string.setup_skip)
            setOnClickListener {
                AppPrefs.getInstance().internal.setupSkipped.setValue(true)
                startActivity<SettingsActivity>()
                finish()
            }
        }
        prevButton = binding.prevButton.apply {
            text = getString(R.string.prev)
            setOnClickListener { viewPager.currentItem -= 1 }
        }
        nextButton = binding.nextButton.apply {
            setOnClickListener {
                if (viewPager.currentItem != SetupPage.entries.size - 1)
                    viewPager.currentItem += 1
                else finish()
            }
        }
        viewPager = binding.viewpager.apply {
            adapter = Adapter()
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    viewModel.isAllDone.value = viewModel.isAllDone.value
                    prevButton.visibility = if (position != 0) View.VISIBLE else View.GONE
                    nextButton.text =
                        getString(if (position.isLastPage()) R.string.done else R.string.next)
                }
            })
        }
        viewModel.isAllDone.observe(this) { allDone ->
            nextButton.apply {
                // hide next button for the last page when allDone == false
                (allDone || !viewPager.currentItem.isLastPage()).let {
                    visibility = if (it) View.VISIBLE else View.GONE
                }
            }
        }
        firstUndonePage()?.let { viewPager.currentItem = it.ordinal }
        createNotificationChannel()
    }

    override fun onStart() {
        super.onStart()
        if(!AppPrefs.getInstance().internal.privacyPolicySure.getValue()){
            startActivity<SettingsActivity>()
            finish()
            return
        }else if(InputMethodUtil.isSelected()){
            finish()
        } else if(InputMethodUtil.isEnabled()){
            viewPager.currentItem = SetupPage.entries.size - 1
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!::viewPager.isInitialized) return
        if(InputMethodUtil.isSelected()){
            finish()
        } else if(InputMethodUtil.isEnabled()){
            viewPager.currentItem = SetupPage.entries.size - 1
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) runCatching {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getText(R.string.setup_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = CHANNEL_ID }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onPause() {
        // 花花：提醒通知出任何问题都不能让引导页崩掉；没通知权限就不发
        if (SetupPage.hasUndonePage() && NotificationManagerCompat.from(this).areNotificationsEnabled()) runCatching {
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_sdk_launcher_transparent)
                .setContentTitle(getText(R.string.app_name))
                .setContentText(getText(R.string.setup_keyboard))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, javaClass),
                        PendingIntent.FLAG_IMMUTABLE
                    )
                )
                .setAutoCancel(true)
                .build()
                .let { notificationManager.notify(NOTIFY_ID, it) }
        }.onFailure { CrashHandler.logNonFatal("setup notify", it) }
        super.onPause()
    }

    override fun onResume() {
        runCatching { notificationManager.cancel(NOTIFY_ID) }
        super.onResume()
    }

    private inner class Adapter : FragmentStateAdapter(this) {
        override fun getItemCount(): Int = SetupPage.entries.size

        override fun createFragment(position: Int): Fragment =
            SetupFragment().apply {
                arguments = bundleOf(SetupFragment.PAGE to SetupPage.valueOf(position))
            }
    }

    companion object {
        private const val CHANNEL_ID = "setup"
        private const val NOTIFY_ID = 233
        /** 花花：用户点过「跳过」就不再自动弹引导（设置里「启用输入法」入口仍在） */
        fun shouldShowUp() = SetupPage.hasUndonePage() &&
                !AppPrefs.getInstance().internal.setupSkipped.getValue()
    }
}
