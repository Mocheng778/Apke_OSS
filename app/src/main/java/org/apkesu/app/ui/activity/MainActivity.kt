package org.apkesu.app.ui.activity

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.drawable.toDrawable
import androidx.navigation.findNavController
import icu.nullptr.hidemyapplist.MyApp.Companion.hmaApp
import icu.nullptr.hidemyapplist.service.PrefManager
import icu.nullptr.hidemyapplist.service.ServiceClient
import icu.nullptr.hidemyapplist.ui.util.ThemeUtils
import icu.nullptr.hidemyapplist.util.ConfigUtils
import org.apkesu.app.BuildConfig
import org.apkesu.app.R
import org.apkesu.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    var readyToKill: Boolean = true
    var currentConfiguration: Configuration? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 固定暗黑霓虹主题：状态栏/导航栏始终使用浅色图标
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        // I add this manually because the E2E code is not working like I want
        // They should give us a separate method to set it for enableEdgeToEdge
        // Source: https://github.com/androidx/androidx/blob/c0f9aabcf6f32029249ac7647711744b68e2a003/activity/activity/src/main/java/androidx/activity/EdgeToEdge.kt#L299
        window.isNavigationBarContrastEnforced = !PrefManager.systemWallpaper

        // 统一二次元配色：不跟随系统动态色，固定应用樱花/薰衣草主题
        theme.applyStyle(ThemeUtils.getColorThemeStyleRes(this), true)

        currentConfiguration = resources.configuration

        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val navController = (supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as androidx.navigation.fragment.NavHostFragment)
            .navController
        binding.bottomNav.setOnItemSelectedListener { item ->
            if (item.itemId != binding.bottomNav.selectedItemId) {
                navController.navigate(item.itemId)
                true
            } else {
                false
            }
        }

        styleBottomNavigation(binding)
    }

    private fun styleBottomNavigation(binding: ActivityMainBinding) {
        // 选中指示胶囊：霓虹粉紫高亮
        val indicatorColor = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked)),
            intArrayOf(0x40FF86C8.toInt(), Color.TRANSPARENT)
        )
        binding.bottomNav.itemActiveIndicatorColor = indicatorColor

        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked)
        )
        // 三个 Tab（主页 / 功能 / 我的）文字：选中亮粉白，未选中暗薰衣草
        val colors = intArrayOf(0xFFFFE0F2.toInt(), 0xFFA594C7.toInt())
        binding.bottomNav.itemTextColor = ColorStateList(states, colors)
        binding.bottomNav.itemIconTintList = ColorStateList(states, colors)
    }

    override fun onApplyThemeResource(theme: Resources.Theme, resid: Int, first: Boolean) {
        super.onApplyThemeResource(theme, resid, first)

        theme.applyStyle(ThemeUtils.getOverlayThemeStyleRes(this), true)

        applyWallpaperBackgroundColor()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        // 主题固定为暗黑霓虹，不随系统深浅色重建页面
        currentConfiguration = newConfig
    }

    override fun onSupportNavigateUp(): Boolean {
        val navController = this.findNavController(R.id.nav_host_fragment)
        return navController.navigateUp() || super.onSupportNavigateUp()
    }

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(getLocaleAppliedContext(newBase))
    }

    override fun onDestroy() {
        if (readyToKill) {
            ServiceClient.forceStop(BuildConfig.APPLICATION_ID)
        } else {
            readyToKill = true
        }

        super.onDestroy()
    }

    fun applyWallpaperBackgroundColor(value: Int = PrefManager.systemWallpaperAlpha) {
        if (PrefManager.systemWallpaper) {
            val color = (value shl 24) + if (ThemeUtils.isNightMode(this)) {
                0x00000000
            } else {
                0x00FFFFFF
            }

            window.setBackgroundDrawable(color.toDrawable())
        }
    }

    private fun getLocaleAppliedContext(context: Context?): Context? {
        val config = hmaApp.resources.configuration
        config.setLocale(ConfigUtils.getLocale())

        return context?.createConfigurationContext(config)
    }

    private fun isNightModeEnabled(config: Configuration?) = config?.uiMode?.and(Configuration.UI_MODE_NIGHT_MASK)
}
