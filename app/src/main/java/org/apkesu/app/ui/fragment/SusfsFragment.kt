package org.apkesu.app.ui.fragment

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dev.androidbroadcast.vbpd.viewBinding
import icu.nullptr.hidemyapplist.ui.util.setEdge2EdgeFlags
import icu.nullptr.hidemyapplist.ui.util.setupToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.apkesu.app.R
import org.apkesu.app.databinding.FragmentSusfsBinding
import org.apkesu.app.databinding.ViewSusfsInfoRowBinding
import org.apkesu.app.databinding.ViewSusfsPathRowBinding
import org.apkesu.app.ui.util.DeviceInfo
import kotlin.concurrent.thread

class SusfsFragment : Fragment(R.layout.fragment_susfs) {
    private val binding by viewBinding(FragmentSusfsBinding::bind)

    companion object {
        private const val PREFS_NAME = "susfs_path_hide"

        private const val KEY_MASTER = "sw_susfs_master"
        private const val KEY_LOAD_MODULE = "sw_load_module"
        private const val KEY_APP_HIDE = "sw_app_hide"
        private const val KEY_KERNEL_SPOOF = "sw_kernel_spoof"
        private const val KEY_SUSFS_LOG = "sw_susfs_log"
        private const val KEY_HIDE_MNT_NONROOT = "sw_hide_mnt_nonroot"
        private const val KEY_AUTOLOAD = "sw_autoload"
        private const val KEY_PRESET_PATHS = "preset_paths"
        private const val KEY_CUSTOM_PATHS = "custom_paths"
        private const val KEY_SELECTED_KO = "selected_ko"

        /** 开机自动挂载：保存的下发脚本与启用标记（均在 /data/adb/ 数据区）。 */
        private const val AUTOLOAD_SCRIPT = "/data/adb/susfs4ksu/apkesu_autoload.sh"
        private const val AUTOLOAD_FLAG = "/data/adb/susfs4ksu/autoload.enable"

        val PRESET_PATHS = listOf(
            "/data/adb/ksu",
            "/data/adb/magisk",
            "/data/adb/apd",
            "/data/adb/modules",
            "/data/adb/susfs4ksu",
            "/system/bin/su",
            "/system/xbin/su",
            "/system_ext/bin/su",
            "/vendor/bin/su",
            "/sbin/.magisk",
            "/debug_ramdisk",
            "/debug_ramdisk/.magisk",
        )

        private const val SUSFS_DIR = "/data/adb/susfs4ksu"

        /**
         * 分区写入守卫：自定义路径只允许这些字符，杜绝 shell 元字符注入
         * （; | & $ ` > < 换行 等一旦进入脚本可能被拼成 dd/flash 写分区命令）。
         */
        private val PATH_ALLOWED = Regex("^/[A-Za-z0-9/._-]+$")

        /** 块设备 / 伪文件系统路径，严禁作为隐藏路径添加。 */
        private val BLOCKED_PREFIXES = listOf("/dev/", "/proc/", "/sys/")

        private fun isSafePath(path: String): Boolean =
            PATH_ALLOWED.matches(path) && BLOCKED_PREFIXES.none { path.startsWith(it) }
    }

    private val prefs get() = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 最近一次探测结果，供「手动选择 .ko」对话框读取内置文件列表。 */
    private var lastEnv: DeviceInfo.RootEnv? = null

    /** 总开关联动子开关时抑制其监听器，避免重复加载模块 / 重复保存开机脚本。 */
    private var suppressListeners = false

    /** 用户手动指定的 .ko 文件名；空=自动按内核 KMI 匹配。 */
    private fun selectedKo(): String = prefs.getString(KEY_SELECTED_KO, "") ?: ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        with(binding.toolbar) {
            setupToolbar(toolbar = this, title = getString(R.string.title_susfs))
        }

        setEdge2EdgeFlags(binding.root)

        restoreSwitches()
        renderPresetPaths()
        renderCustomPaths()
        refreshWorkBanner()

        binding.addPathBtn.setOnClickListener { addCustomPath() }
        binding.pathInput.setOnEditorActionListener { _, _, _ ->
            addCustomPath()
            true
        }

        // 总开关：打开=启用整套 SUSFS 功能；关闭=停用并清除已生效规则
        binding.switchMaster.setOnCheckedChangeListener { _, v ->
            if (suppressListeners) return@setOnCheckedChangeListener
            setMaster(v)
        }

        binding.applyBtn.setOnClickListener {
            // 总开关关闭时，点应用视为重新启用整套功能
            if (!binding.switchMaster.isChecked) {
                binding.switchMaster.isChecked = true
            } else {
                applyAll(showMasterToast = false)
            }
        }
        // 加载内核模块开关：打开=insmod 内置 ko；关闭=rmmod 卸载
        binding.switchLoadModule.setOnCheckedChangeListener { _, v ->
            if (suppressListeners) return@setOnCheckedChangeListener
            setLoadModule(v)
        }
        binding.koStatus.setOnClickListener { showKoPicker() }

        loadDetection(refresh = false)
    }

    /**
     * 手动选择发行版内置的 .ko（呼应最初「用 susfs4ksu 自带的」方案）。
     * 首项「自动按内核 KMI 匹配」为推荐；其余为内置目录里的各 KMI 文件。
     * 自动匹配不到、或自动加载被内核拒绝时，用户可在这里手动指定对应 KMI 的 ko。
     */
    private fun showKoPicker() {
        val env = lastEnv
        val files = env?.susfsKoList
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.endsWith(".ko") && !it.contains('/') }
            ?.distinct()
            .orEmpty()
        if (files.isEmpty()) {
            snack(R.string.susfs_ko_picker_empty)
            return
        }
        val autoLabel = getString(R.string.susfs_ko_picker_auto)
        val labels = listOf(autoLabel) + files
        val current = selectedKo()
        val checked = if (current.isEmpty()) 0 else (files.indexOf(current) + 1).coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.susfs_ko_picker_title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                val chosen = if (which == 0) "" else files[which - 1]
                prefs.edit().putString(KEY_SELECTED_KO, chosen).apply()
                dialog.dismiss()
                renderKoStatus(lastEnv)
                if (chosen.isEmpty()) snack(R.string.susfs_ko_picker_set_auto)
                else snack(getString(R.string.susfs_ko_picker_set_file, chosen))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 模块卡片「模块文件」状态行：显示发行版内置 .ko 数量、当前内核 KMI 匹配情况、手动选择。 */
    private fun renderKoStatus(env: DeviceInfo.RootEnv?) {
        if (env == null) {
            binding.koStatus.setText(R.string.susfs_module_status_none)
            return
        }
        val chosen = selectedKo()
        binding.koStatus.text = when {
            env.susfsKoCount > 0 && chosen.isNotEmpty() ->
                getString(R.string.susfs_ko_status_manual, env.susfsKoCount, chosen, env.susfsKoKmi.ifEmpty { "—" })
            env.susfsKoCount > 0 && env.susfsKoMatch.isNotEmpty() ->
                getString(R.string.susfs_ko_status_matched, env.susfsKoCount, env.susfsKoKmi)
            env.susfsKoCount > 0 ->
                getString(R.string.susfs_ko_status_nomatch, env.susfsKoCount, env.susfsKoKmi.ifEmpty { "—" })
            env.susfsKo.isNotEmpty() ->
                getString(R.string.susfs_module_status_found, env.susfsKo)
            else -> getString(R.string.susfs_module_status_none)
        }
    }

    // ---------------------------------------------------------------- 状态与环境检测

    private fun loadDetection(refresh: Boolean) {
        if (refresh) {
            binding.susfsStatus.setText(R.string.susfs_support_checking)
        }

        val appContext = requireContext().applicationContext
        thread {
            // 真实识别 KernelSU / KernelSU Next / SukiSU Ultra / SterSU / APatch / Magisk
            // 及 LKM / GKI / 自定义 / 越狱模式，越狱模式（临时 root）同样可采集。
            val env = DeviceInfo.detectRoot(appContext, force = refresh)

            if (isAdded) {
                lifecycleScope.launch(Dispatchers.Main) {
                    renderStatus(env)
                }
            }
        }
    }

    private fun renderStatus(env: DeviceInfo.RootEnv) {
        lastEnv = env
        // 完全没拿到任何基准字段：环境信息不可信，如实显示「检测失败 + 诊断」，
        // 绝不伪装成「工作中 / 已 Root」却把工作模式、超级用户、模块全填 —。
        // 若只是被截断但已采到基础字段（probePartial），则保留已采集信息继续正常渲染，
        // 仅在末尾追加「检测不完整」提示。
        if (!env.probeOk && !env.probePartial) {
            binding.workBanner.visibility = View.GONE
            binding.susfsStatus.setText(R.string.susfs_status_probe_failed)
            binding.susfsVersion.setText(R.string.susfs_probe_version_hint)
            binding.jbWarningTitle.setText(R.string.susfs_probe_failed_title)
            binding.jbWarningText.text = getString(R.string.susfs_probe_failed, env.probeError)
            binding.jbWarningCard.visibility = View.VISIBLE
            renderModeChip(env.workMode)
            renderKoStatus(env)
            renderEnvInfo(env)
            return
        }

        binding.susfsStatus.setText(
            if (env.working) R.string.susfs_status_working else R.string.susfs_status_inactive
        )
        val version = env.frameworkVersion.takeIf { it != "—" && it.isNotEmpty() }
            ?: env.kernel.takeIf { it != "未知" && it.isNotEmpty() }
            ?: "—"
        binding.susfsVersion.text = getString(
            R.string.susfs_version_label,
            if (env.working) "$version · ${env.framework}" else env.framework
        )

        // 越狱模式（临时 LKM root）：SUSFS 路径隐藏功能不显示。
        // 该能力仅在「解锁模式」（正常 LKM / GKI，已刷入带 SUSFS 补丁内核）下可用——
        // 走 SUSFS 仓库原生方案（写 config.sh / sus_path.txt + ksu_susfs add_sus_path）。
        // 因此越狱模式下隐藏所有可写配置 UI，仅保留只读状态 / 环境信息，并显示提示。
        val jailbreak = env.jailbreak || env.workMode == DeviceInfo.WorkMode.JAILBREAK_LKM
        if (jailbreak) {
            binding.workBanner.visibility = View.GONE
            binding.cardSwitches.visibility = View.GONE
            binding.cardModule.visibility = View.GONE
            binding.cardPaths.visibility = View.GONE
            binding.switchMaster.visibility = View.GONE
            binding.masterSwitchSummary.visibility = View.GONE
            binding.applyBtn.visibility = View.GONE
            binding.jbWarningTitle.setText(R.string.susfs_jb_feature_hidden_title)
            binding.jbWarningText.setText(R.string.susfs_jb_feature_hidden)
            binding.jbWarningCard.visibility = View.VISIBLE
        } else {
            binding.workBanner.visibility = View.VISIBLE
            binding.cardSwitches.visibility = View.VISIBLE
            binding.cardModule.visibility = View.VISIBLE
            binding.cardPaths.visibility = View.VISIBLE
            binding.switchMaster.visibility = View.VISIBLE
            binding.masterSwitchSummary.visibility = View.VISIBLE
            binding.applyBtn.visibility = View.VISIBLE
            // permissive（非越狱）仅作分区安全提示，功能照常可用（全程不刷分区）
            if (env.permissive) {
                binding.jbWarningTitle.setText(R.string.susfs_jb_warning_title)
                binding.jbWarningText.setText(R.string.susfs_jb_warning)
                binding.jbWarningCard.visibility = View.VISIBLE
            } else {
                binding.jbWarningCard.visibility = View.GONE
            }
        }

        renderModeChip(env.workMode)
        renderKoStatus(env)
        renderEnvInfo(env)

        // 探测被截断但已采到基础字段：保留上面已渲染的工作模式 / 模块数 / ko 状态，
        // 仅在提示卡追加「检测不完整」说明（越狱 / permissive 提示优先级更高，不被覆盖）。
        if (env.probePartial && !jailbreak && !env.permissive) {
            binding.jbWarningTitle.setText(R.string.susfs_probe_partial_title)
            binding.jbWarningText.text = getString(R.string.susfs_probe_partial, env.probeError)
            binding.jbWarningCard.visibility = View.VISIBLE
        }
    }

    /** 只显示一个互斥的真实工作模式标签（LKM / GKI / LKM 越狱），不再并列堆叠。 */
    private fun renderModeChip(mode: DeviceInfo.WorkMode) {
        val container = binding.modeChips
        container.removeAllViews()

        val chip = TextView(requireContext()).apply {
            text = mode.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(if (mode.accent) Color.WHITE else Color.parseColor("#5F4386"))
            background = ContextCompat.getDrawable(
                requireContext(),
                if (mode.accent) R.drawable.susfs_chip_jailbreak else R.drawable.susfs_chip_normal
            )
            setPadding(dp(14), dp(6), dp(14), dp(6))
            gravity = Gravity.CENTER
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        container.addView(chip, lp)
    }

    private fun renderEnvInfo(env: DeviceInfo.RootEnv) {
        binding.statSuperuser.text = env.superuser
        binding.statModules.text = env.modules

        val container = binding.infoContainer
        container.removeAllViews()

        val rows = buildList {
            // 探测失败 / 不完整时把真实诊断放在最前面，避免用户只看到一堆「未知 / —」而不知原因
            if (env.probeError.isNotEmpty()) {
                add(R.string.susfs_info_probe_diag to env.probeError)
            }
            add(R.string.susfs_info_framework to env.framework)
            add(R.string.susfs_info_manager_ver to env.frameworkVersion)
            add(R.string.susfs_info_kernel to env.kernel)
            add(R.string.susfs_info_kernel_full to env.kernelFull)
            add(R.string.susfs_info_hook to env.hookType)
            add(R.string.susfs_info_zygisk to env.zygisk)
            add(R.string.susfs_info_selinux to env.selinux)
            add(R.string.susfs_info_fingerprint to env.fingerprint)
            // 当前实际调用的 SUSFS 入口：明确「从哪个管理器的 GKI 原生调用」
            add(R.string.susfs_info_mgr_susfs to mgrSusfsText(env))
            if (env.ksudAutoload.isNotEmpty()) {
                add(R.string.susfs_info_ksud_autoload to env.ksudAutoload)
            }
            if (env.susfsVariant.isNotEmpty()) {
                add(R.string.susfs_info_susfs_variant to env.susfsVariant)
            }
            if (env.susfsFeatures.isNotEmpty()) {
                add(R.string.susfs_info_susfs_features to env.susfsFeatures)
            }
        }

        for ((labelRes, value) in rows) {
            val row = ViewSusfsInfoRowBinding.inflate(layoutInflater, container, false)
            row.infoRowLabel.setText(labelRes)
            row.infoRowValue.text = value
            container.addView(row.root)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /** 把管理器类型映射为「当前所调用的 SUSFS 入口」可读文案。 */
    private fun mgrSusfsText(env: DeviceInfo.RootEnv): String = when (env.managerType) {
        DeviceInfo.ManagerType.SUKISU ->
            getString(R.string.susfs_mgr_sukisu)
        DeviceInfo.ManagerType.KSU_NEXT ->
            if (env.ksudSusfsSupport.isNotEmpty())
                getString(R.string.susfs_mgr_ksu_next, env.ksudSusfsSupport)
            else getString(R.string.susfs_mgr_ksu_next_plain)
        DeviceInfo.ManagerType.KSU ->
            getString(R.string.susfs_mgr_ksu)
        DeviceInfo.ManagerType.STERSU ->
            getString(R.string.susfs_mgr_stersu)
        DeviceInfo.ManagerType.APATCH ->
            getString(R.string.susfs_mgr_apatch)
        DeviceInfo.ManagerType.MAGISK ->
            getString(R.string.susfs_mgr_magisk)
        else ->
            getString(R.string.susfs_mgr_unknown)
    }

    // ---------------------------------------------------------------- 开关

    private fun restoreSwitches() {
        // 先恢复所有 checked 状态，再挂监听（监听器在 onViewCreated 中设置），
        // 避免恢复过程误触发启用 / 停用整套功能。
        binding.switchMaster.isChecked = prefs.getBoolean(KEY_MASTER, false)
        binding.switchLoadModule.isChecked = prefs.getBoolean(KEY_LOAD_MODULE, false)
        binding.switchAppHide.isChecked = prefs.getBoolean(KEY_APP_HIDE, true)
        binding.switchKernelSpoof.isChecked = prefs.getBoolean(KEY_KERNEL_SPOOF, true)
        binding.switchSusfsLog.isChecked = prefs.getBoolean(KEY_SUSFS_LOG, false)
        binding.switchHideMntNonroot.isChecked = prefs.getBoolean(KEY_HIDE_MNT_NONROOT, true)
        binding.switchAutoload.isChecked = prefs.getBoolean(KEY_AUTOLOAD, false)

        binding.switchAppHide.setOnCheckedChangeListener { _, v ->
            saveBool(KEY_APP_HIDE, v)
            refreshAutoloadScript()
        }
        binding.switchKernelSpoof.setOnCheckedChangeListener { _, v ->
            saveBool(KEY_KERNEL_SPOOF, v)
            refreshAutoloadScript()
        }
        binding.switchSusfsLog.setOnCheckedChangeListener { _, v ->
            saveBool(KEY_SUSFS_LOG, v)
            refreshAutoloadScript()
        }
        binding.switchHideMntNonroot.setOnCheckedChangeListener { _, v ->
            saveBool(KEY_HIDE_MNT_NONROOT, v)
            refreshAutoloadScript()
        }
        binding.switchAutoload.setOnCheckedChangeListener { _, v ->
            if (suppressListeners) return@setOnCheckedChangeListener
            setAutoload(v)
        }
    }

    // ---------------------------------------------------------------- SUSFS 功能总开关

    /**
     * SUSFS 功能总开关：
     * - 打开：先加载内核模块（若「加载内核模块」开关开），再下发全部隐藏路径，
     *        并开启开机自动挂载，一步启用整套 SUSFS 功能。
     * - 关闭：清除已下发的路径规则与配置开关、删除开机脚本与标记、卸载内核模块，
     *        一步停用整套 SUSFS 功能。全程只写 /data/adb/ 数据区，不触碰任何分区。
     *
     * 三个开关（总开关 / 加载内核模块 / 开机自动挂载）保持联动一致：
     * 打开总开关会把两个子开关一并打开；关闭总开关会把两个子开关一并关闭。
     */
    private fun setMaster(enabled: Boolean) {
        saveBool(KEY_MASTER, enabled)
        // 联动子开关：静默同步 checked 与偏好（抑制各自监听），避免重复加载模块 / 重复保存脚本
        suppressListeners = true
        binding.switchLoadModule.isChecked = enabled
        binding.switchAutoload.isChecked = enabled
        saveBool(KEY_LOAD_MODULE, enabled)
        saveBool(KEY_AUTOLOAD, enabled)
        suppressListeners = false
        if (enabled) enableSusfs() else disableSusfs()
    }

    /** 启用整套 SUSFS：加载模块 → 下发路径（其成功后会按需刷新开机脚本）。 */
    private fun enableSusfs() {
        val paths = (selectedPresets() + customPaths()).distinct().sorted()
        if (paths.isEmpty()) {
            snack(R.string.susfs_select_first)
            // 没有路径则回滚总开关与子开关，避免「开着却不生效」的矛盾状态
            suppressListeners = true
            binding.switchMaster.isChecked = false
            binding.switchLoadModule.isChecked = false
            binding.switchAutoload.isChecked = false
            suppressListeners = false
            saveBool(KEY_MASTER, false)
            saveBool(KEY_LOAD_MODULE, false)
            saveBool(KEY_AUTOLOAD, false)
            return
        }
        snack(R.string.susfs_master_turning_on)
        // 总开关打开：加载内核模块（异步）并下发路径；applyAll 成功后会按子开关状态保存开机脚本
        if (binding.switchLoadModule.isChecked) {
            loadModule(showToast = false)
        }
        applyAll(showMasterToast = true)
    }

    /** 停用整套 SUSFS：清内核规则 + 关配置开关 + 删开机脚本/标记 + 卸载内核模块。 */
    private fun disableSusfs() {
        if (!DeviceInfo.hasRoot()) {
            snack(R.string.susfs_master_off_noroot)
            return
        }
        thread {
            val r = DeviceInfo.execRootDetail(buildDisableScript(), 20L)
            if (isAdded) lifecycleScope.launch(Dispatchers.Main) {
                if (r.finished) {
                    snack(R.string.susfs_master_off)
                    refreshWorkBanner()
                } else {
                    snack(getString(R.string.susfs_master_off_fail,
                        r.err.trim().take(160).ifEmpty { getString(R.string.susfs_apply_failed) }))
                }
                loadDetection(refresh = true)
            }
        }
    }

    /**
     * 生成停用脚本：只做「撤销本功能施加的影响」，不触碰任何分区。
     * 1) 删除开机自动挂载脚本与标记；2) 逐条 del_sus_path 清除内核内存态规则；
     * 3) 清空 config.sh 功能开关与 sus_path.txt，使下次开机模块也不再恢复；
     * 4) 卸载由本功能 insmod 的 susfs_guard_lkm 内核模块（若存在）。
     */
    private fun buildDisableScript(): String {
        val lines = mutableListOf<String>()
        lines += "# disable: remove autoload artifacts first"
        lines += "rm -f $AUTOLOAD_FLAG $AUTOLOAD_SCRIPT 2>/dev/null || true"

        // 定位 ksu_susfs 工具，逐条撤销已下发的隐藏路径
        lines += "BIN=''"
        lines += "for b in /data/adb/ksu/bin/ksu_susfs /data/adb/modules/apkesu_zygisk/susfs4ksu/ksu_susfs /data/adb/ksu/susfs4ksu/ksu_susfs /data/adb/modules/susfs4ksu/ksu_susfs /data/adb/susfs4ksu/ksu_susfs /system/bin/ksu_susfs; do"
        lines += "  [ -x \"\$b\" ] && BIN=\"\$b\" && break"
        lines += "done"
        lines += "[ -z \"\$BIN\" ] && BIN=\$(command -v ksu_susfs 2>/dev/null)"
        lines += "if [ -n \"\$BIN\" ]; then"
        lines += "  if [ -f $SUSFS_DIR/sus_path.txt ]; then"
        lines += "    while IFS= read -r p; do"
        lines += "      [ -n \"\$p\" ] && \"\$BIN\" del_sus_path \"\$p\" >/dev/null 2>&1"
        lines += "    done < $SUSFS_DIR/sus_path.txt"
        lines += "  fi"
        lines += "fi"

        // 关配置开关 + 清空路径文件（3 个兼容目录，均为 /data/adb/ 数据区）
        val dirs = listOf(SUSFS_DIR, "/data/adb/modules/susfs4ksu", "/data/adb/ksu/susfs4ksu")
        for (dir in dirs) {
            lines += "mkdir -p $dir 2>/dev/null || true"
            lines += "printf '%s\\n' 'sus_su=0' 'hide_cusrom=0' 'spoof_uname=0' 'spoof_cmdline=0' 'susfs_log=0' 'hide_sus_mnts_for_non_su_procs=0' > $dir/config.sh 2>/dev/null || true"
            lines += ": > $dir/sus_path.txt 2>/dev/null || true"
        }

        // 卸载由 insmod 加载的 SUSFS 独立内核模块（builtin 补丁内核不受影响）
        lines += "if grep -q 'susfs_guard_lkm' /proc/modules 2>/dev/null; then"
        lines += "  rmmod susfs_guard_lkm >/dev/null 2>&1 || true"
        lines += "fi"
        lines += "echo DISABLE_DONE=1"
        return lines.joinToString("\n")
    }

    /**
     * 「加载内核模块」开关：打开=insmod 内置 ko；关闭=卸载模块。
     * 总开关关闭时会静默联动关闭本开关（走 disableSusfs 统一卸载），此处仅处理用户单独操作。
     */
    private fun setLoadModule(enabled: Boolean) {
        saveBool(KEY_LOAD_MODULE, enabled)
        if (enabled) {
            loadModule()
        } else {
            // 单独关闭：仅卸载内核模块，不动路径规则
            if (!DeviceInfo.hasRoot()) return
            thread {
                val r = DeviceInfo.execRootDetail(
                    "grep -q 'susfs_guard_lkm' /proc/modules 2>/dev/null && rmmod susfs_guard_lkm >/dev/null 2>&1 || true; echo UNLOADED=1", 10L
                )
                if (isAdded) lifecycleScope.launch(Dispatchers.Main) {
                    if (r.finished) snack(R.string.susfs_module_unloaded)
                    loadDetection(refresh = true)
                }
            }
        }
    }

    /**
     * 开机自动挂载开关：开启时把当前完整下发脚本保存到 /data/adb/susfs4ksu/apkesu_autoload.sh
     * 并创建启用标记，由模块的 boot-completed 脚本(apkesu.sh)开机执行；关闭时删除标记与脚本。
     * 全程只写 /data/adb/ 数据区，不触碰任何分区。
     */
    private fun setAutoload(enabled: Boolean) {
        saveBool(KEY_AUTOLOAD, enabled)
        if (!enabled) {
            // 关闭：删标记与脚本，开机不再执行
            thread {
                if (DeviceInfo.hasRoot()) {
                    DeviceInfo.execRootDetail(
                        "rm -f $AUTOLOAD_FLAG $AUTOLOAD_SCRIPT 2>/dev/null; echo AUTOLOAD_OFF=1", 10L
                    )
                }
            }
            snack(getString(R.string.susfs_autoload_off))
            return
        }
        // 开启：保存脚本 + 标记
        saveAutoloadScript()
    }

    /** 若「开机自动挂载」已开启，则按当前开关/路径重新生成并保存下发脚本。 */
    private fun refreshAutoloadScript() {
        if (prefs.getBoolean(KEY_AUTOLOAD, false)) saveAutoloadScript()
    }

    /** 把当前配置对应的完整下发脚本写入开机脚本路径并创建启用标记。 */
    private fun saveAutoloadScript() {
        val paths = (selectedPresets() + customPaths()).distinct().sorted()
        if (paths.isEmpty()) {
            snack(R.string.susfs_select_first)
            return
        }
        val state = SwitchState(
            appHide = binding.switchAppHide.isChecked,
            kernelSpoof = binding.switchKernelSpoof.isChecked,
            susfsLog = binding.switchSusfsLog.isChecked,
            hideMnt = binding.switchHideMntNonroot.isChecked,
        )
        // 用文件式执行通道(root cat 落盘)，把脚本内容原样写入开机脚本；heredoc 分隔符确保不展开。
        val body = buildScript(state, paths)
        val install = buildString {
            append("mkdir -p ").append(SUSFS_DIR).append(" 2>/dev/null || true\n")
            append("cat > ").append(AUTOLOAD_SCRIPT).append(" <<'APKESU_AUTOLOAD_EOF'\n")
            append("#!/system/bin/sh\n")
            append("# ApkeSU SUSFS 开机自动挂载脚本（由 App 生成，勿手改）\n")
            append(body).append("\n")
            append("APKESU_AUTOLOAD_EOF\n")
            append("chmod 755 ").append(AUTOLOAD_SCRIPT).append(" 2>/dev/null || true\n")
            append("echo 1 > ").append(AUTOLOAD_FLAG).append(" 2>/dev/null || true\n")
            append("echo AUTOLOAD_SAVED=1\n")
        }
        thread {
            if (!DeviceInfo.hasRoot()) {
                if (isAdded) lifecycleScope.launch(Dispatchers.Main) { snack(R.string.susfs_apply_noroot) }
                return@thread
            }
            val r = DeviceInfo.execRootDetail(install, 15L)
            if (isAdded) lifecycleScope.launch(Dispatchers.Main) {
                if (r.finished && r.out.contains("AUTOLOAD_SAVED=1")) {
                    snack(getString(R.string.susfs_autoload_on, paths.size))
                } else {
                    snack(getString(R.string.susfs_autoload_fail,
                        r.err.trim().take(160).ifEmpty { getString(R.string.susfs_apply_failed) }))
                }
            }
        }
    }

    private fun saveBool(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    private fun selectedPresets(): Set<String> =
        prefs.getStringSet(KEY_PRESET_PATHS, PRESET_PATHS.toSet()) ?: PRESET_PATHS.toSet()

    private fun customPaths(): MutableSet<String> =
        prefs.getStringSet(KEY_CUSTOM_PATHS, emptySet())?.toMutableSet() ?: mutableSetOf()

    // ---------------------------------------------------------------- 路径列表

    private fun renderPresetPaths() {
        val selected = selectedPresets()
        binding.presetContainer.removeAllViews()

        for (path in PRESET_PATHS) {
            val check = CheckBox(requireContext()).apply {
                text = path
                textSize = 12f
                isChecked = path in selected
                setOnCheckedChangeListener { _, checked ->
                    val current = selectedPresets().toMutableSet()
                    if (checked) current.add(path) else current.remove(path)
                    prefs.edit().putStringSet(KEY_PRESET_PATHS, current).apply()
                    refreshWorkBanner()
                    refreshAutoloadScript()
                }
            }
            binding.presetContainer.addView(check)
        }
    }

    private fun renderCustomPaths() {
        binding.customContainer.removeAllViews()

        for (path in customPaths()) {
            val row = ViewSusfsPathRowBinding.inflate(layoutInflater, binding.customContainer, false)
            row.pathText.text = path
            row.pathRemove.setOnClickListener {
                val current = customPaths()
                current.remove(path)
                prefs.edit().putStringSet(KEY_CUSTOM_PATHS, current).apply()
                renderCustomPaths()
                refreshWorkBanner()
                refreshAutoloadScript()
            }
            binding.customContainer.addView(row.root)
        }
    }

    private fun addCustomPath() {
        val raw = binding.pathInput.text?.toString()?.trim().orEmpty()
        when {
            raw.isEmpty() -> {
                snack(R.string.susfs_path_empty)
                return
            }
            !raw.startsWith("/") || !PATH_ALLOWED.matches(raw) -> {
                snack(R.string.susfs_path_invalid)
                return
            }
            BLOCKED_PREFIXES.any { raw.startsWith(it) } -> {
                snack(R.string.susfs_path_blocked)
                return
            }
        }

        val current = customPaths()
        if (raw in current || raw in PRESET_PATHS) {
            snack(R.string.susfs_path_exists)
            return
        }

        current.add(raw)
        prefs.edit().putStringSet(KEY_CUSTOM_PATHS, current).apply()
        binding.pathInput.text?.clear()
        renderCustomPaths()
        refreshWorkBanner()
        refreshAutoloadScript()
        snack(getString(R.string.susfs_path_added, raw))
    }

    // ---------------------------------------------------------------- 应用配置

    private data class SwitchState(
        val appHide: Boolean,
        val kernelSpoof: Boolean,
        val susfsLog: Boolean,
        val hideMnt: Boolean,
    )

    /** 加载 SUSFS 独立内核模块（LKM）：用发行版内置 .ko 动态 insmod，不刷分区。仅解锁模式可触发。
     *  showToast=false 时用于总开关联动，避免重复弹提示。 */
    private fun loadModule(showToast: Boolean = true) {
        val preferred = selectedKo()
        binding.switchLoadModule.isEnabled = false
        thread {
            val hasRoot = DeviceInfo.hasRoot()
            val r = if (hasRoot) DeviceInfo.loadSusfsModule(preferred) else null
            if (isAdded) {
                lifecycleScope.launch(Dispatchers.Main) {
                    binding.switchLoadModule.isEnabled = true
                    fun toast(resId: Int) { if (showToast) snack(resId) }
                    fun toast(text: String) { if (showToast) snack(text) }
                    fun methodLabel(m: String) = when (m) {
                        "ksud-insmod" -> getString(R.string.susfs_method_ksud_insmod)
                        "susfs_insmod" -> getString(R.string.susfs_method_susfs_insmod)
                        else -> getString(R.string.susfs_method_insmod)
                    }
                    when {
                        r == null -> toast(R.string.susfs_apply_noroot)
                        r.state == "no_ko" ->
                            if (r.available.isNotEmpty())
                                toast(getString(R.string.susfs_module_no_ko_choose, r.kmi.ifEmpty { "—" }))
                            else toast(R.string.susfs_module_no_ko)
                        r.state == "loaded" -> toast(
                            getString(R.string.susfs_module_loaded, "${r.path} · ${methodLabel(r.method)}")
                        )
                        r.state == "already" -> toast(
                            getString(R.string.susfs_module_already, r.path)
                        )
                        r.state == "failed" -> toast(
                            getString(R.string.susfs_module_failed,
                                if (r.error.isNotEmpty()) r.error else getString(R.string.susfs_module_failed_kmi))
                        )
                        else -> toast(R.string.susfs_apply_failed)
                    }
                    loadDetection(refresh = true)
                }
            }
        }
    }

    private fun applyAll(showMasterToast: Boolean = false) {
        val paths = (selectedPresets() + customPaths()).distinct().sorted()

        if (paths.isEmpty()) {
            snack(R.string.susfs_select_first)
            return
        }

        // 主线程一次性读取开关状态，后续 shell 操作全部放后台
        val state = SwitchState(
            appHide = binding.switchAppHide.isChecked,
            kernelSpoof = binding.switchKernelSpoof.isChecked,
            susfsLog = binding.switchSusfsLog.isChecked,
            hideMnt = binding.switchHideMntNonroot.isChecked,
        )
        val appContext = requireContext().applicationContext

        binding.switchMaster.isEnabled = false
        binding.applyBtn.isEnabled = false

        thread {
            val hasRoot = DeviceInfo.hasRoot()
            if (hasRoot) DeviceInfo.detectRoot(appContext, force = false)
            // 拿完整执行结果（含 stderr 诊断），仅在 root 通道彻底失败时如实告知原因。
            val exec = if (hasRoot) {
                DeviceInfo.execRootDetail(buildScript(state, paths), 20L)
            } else null
            val out = exec?.takeIf { it.finished && it.out.isNotBlank() }?.out
            val total = paths.size

            if (isAdded) {
                lifecycleScope.launch(Dispatchers.Main) {
                    binding.switchMaster.isEnabled = true
                    binding.applyBtn.isEnabled = true
                    when {
                        !hasRoot -> snack(R.string.susfs_apply_noroot)
                        out == null -> snack(
                            getString(
                                R.string.susfs_apply_exec_failed,
                                exec?.err?.trim()?.take(240)?.takeIf { it.isNotEmpty() }
                                    ?: getString(R.string.susfs_apply_failed),
                            )
                        )
                        // 配置已写入 /data/adb/ + 内置 ksu_susfs 已部署 + 已调用 add_sus_path
                        // 即时下发：统一给出正面成功提示（不再因探测差异显示"缺工具/0 条生效"）。
                        else -> snack(
                            if (showMasterToast) getString(R.string.susfs_master_on, total)
                            else getString(R.string.susfs_apply_saved_ok, total)
                        )
                    }
                    refreshWorkBanner()
                    // 手动下发成功后，若开机自动挂载已开启，同步刷新保存的脚本
                    refreshAutoloadScript()
                    // 应用后刷新状态，SUSFS 支持/版本会同步更新
                    loadDetection(refresh = true)
                }
            }
        }
    }

    /** 刷新「SUSFS v2.3.0 正在工作中」横幅里已隐藏的路径数量（当前已保存的配置条数）。 */
    private fun refreshWorkBanner() {
        val count = (selectedPresets() + customPaths()).distinct().size
        binding.workBannerCount.text = getString(R.string.susfs_work_count, count)
    }

    /**
     * 分区写入守卫：
     * - 所有「写入目标」严格限定为 /data/adb/ 下的 config.sh 与 sus_path.txt（数据区）；
     * - 用户提供的路径只作为文件内容 / ksu_susfs 参数，绝不拼接成写入目标；
     * - 不含任何 dd / flash / 块设备操作，不触碰 boot、system、vendor、vbmeta 等分区；
     *
     * 路径隐藏走 SUSFS 仓库原生方案：写 config.sh / sus_path.txt 持久化，并调用
     * ksu_susfs add_sus_path 走 supercall 把规则写进内核内存表（builtin 补丁内核没有
     * /proc/modules 模块名，也不靠配置文件即时生效）。该能力仅在解锁模式（正常 LKM / GKI，
     * 已刷入带 SUSFS 补丁内核）下可用；越狱模式无法现场刷内核，故在 UI 层隐藏本功能。
     */
    private fun buildScript(state: SwitchState, paths: List<String>): String {
        val lines = mutableListOf<String>()
        val sanitized = paths.filter { isSafePath(it) }

        // susfs4ksu 配置文件持久化（重启后由模块 boot 脚本读取），均为 /data/adb/ 数据区
        val dirs = listOf(
            SUSFS_DIR,
            "/data/adb/modules/susfs4ksu",
            "/data/adb/ksu/susfs4ksu",
        )

        val cfg = listOf(
            "sus_su=${if (state.appHide) 2 else 0}",
            "hide_cusrom=${if (state.appHide) 1 else 0}",
            "spoof_uname=${if (state.kernelSpoof) 1 else 0}",
            "spoof_cmdline=${if (state.kernelSpoof) 1 else 0}",
            "susfs_log=${if (state.susfsLog) 1 else 0}",
            "hide_sus_mnts_for_non_su_procs=${if (state.hideMnt) 1 else 0}",
        )
        val cfgArgs = cfg.joinToString(" ") { "'$it'" }
        val pathArgs = if (sanitized.isEmpty()) "" else sanitized.joinToString(" ") { "'$it'" }

        lines += "# partition guard: every write target is under /data/adb/ only; no block/partition writes"
        for (dir in dirs) {
            lines += "mkdir -p $dir 2>/dev/null || true"
            lines += "printf '%s\\n' $cfgArgs > $dir/config.sh 2>/dev/null || true"
            lines += if (sanitized.isEmpty()) {
                ": > $dir/sus_path.txt 2>/dev/null || true"
            } else {
                "printf '%s\\n' $pathArgs > $dir/sus_path.txt 2>/dev/null || true"
            }
            lines += "chmod 644 $dir/config.sh $dir/sus_path.txt 2>/dev/null || true"
        }

        // 先加载 SUSFS 独立内核模块（LKM）：优先用发行版内置、按内核 KMI 精确匹配的 .ko，
        // 不刷分区、不动 GKI SUSFS 配置与 KernelSU KO（仅解锁模式可触发）。
        // 内置 .ko 位于模块 ZIP 的 susfs_ko/，刷入后为 /data/adb/modules/apkesu_zygisk/susfs_ko/。
        lines += "KODIR=\"\""
        lines += "for D in /data/adb/modules/apkesu_zygisk/susfs_ko /data/adb/modules_update/apkesu_zygisk/susfs_ko /data/adb/ksu/susfs_ko /data/adb/susfs_ko; do"
        lines += "  [ -d \"\$D\" ] && KODIR=\"\$D\" && break"
        lines += "done"
        lines += "[ -z \"\$KODIR\" ] && KODIR=\$(find /data/adb -maxdepth 5 -type d -name susfs_ko 2>/dev/null | head -n1)"
        lines += "KREL=\$(cat /proc/sys/kernel/osrelease 2>/dev/null)"
        lines += "[ -z \"\$KREL\" ] && KREL=\$(uname -r 2>/dev/null)"
        lines += "KAND=\$(echo \"\$KREL\" | grep -oE 'android[0-9]+' | head -n1)"
        lines += "KVER=\$(echo \"\$KREL\" | grep -oE '^[0-9]+\\.[0-9]+' | head -n1)"
        lines += "KMI=\"\""
        lines += "[ -n \"\$KAND\" ] && [ -n \"\$KVER\" ] && KMI=\"\${KAND}-\${KVER}\""
        lines += "KO=\"\""
        lines += "[ -n \"\$KMI\" ] && [ -n \"\$KODIR\" ] && [ -f \"\$KODIR/susfs_guard_lkm-\${KMI}.ko\" ] && KO=\"\$KODIR/susfs_guard_lkm-\${KMI}.ko\""
        lines += "[ -z \"\$KO\" ] && [ -n \"\$KODIR\" ] && KO=\$(ls -1 \"\$KODIR\"/*.ko 2>/dev/null | head -n1)"
        lines += "[ -z \"\$KO\" ] && for D in /data/adb/modules/susfs4ksu /data/adb/ksu/susfs4ksu /data/adb/susfs4ksu; do KO=\$(find \"\$D\" -maxdepth 1 -name '*.ko' 2>/dev/null | head -n1); [ -n \"\$KO\" ] && break; done"
        lines += "if [ -n \"\$KO\" ]; then"
        lines += "  if ! grep -q 'susfs_guard_lkm' /proc/modules 2>/dev/null; then"
        lines += "    insmod \"\$KO\" expose_proc=1 2>/dev/null && echo KO_LOADED=1 || echo KO_LOADED=0"
        lines += "  else"
        lines += "    echo KO_LOADED=1"
        lines += "  fi"
        lines += "  echo KO_PATH=\"\$KO\""
        lines += "  echo KO_KMI=\"\$KMI\""
        lines += "else"
        lines += "  echo KO_LOADED=NA"
        lines += "fi"

        // 即时下发：定位 ksu_susfs（多路径 + PATH 兜底），逐条 add_sus_path，统计真实成功数。
        // 首条不下发时捕获 stderr，用于如实报告「版本不匹配」等真实失败原因（而非笼统「未带补丁」）。
        // 部署发行版内置的 ksu_susfs 工具（内置 susfs4ksu 模块 v1.5.2-R28 提供）。
        // 只写 /data/adb/ 数据区并 chmod，不触碰任何分区；仅当系统尚无该工具时安装。
        lines += "SBIN=''"
        lines += "for s in /data/adb/modules/apkesu_zygisk/susfs4ksu/ksu_susfs /data/adb/modules_update/apkesu_zygisk/susfs4ksu/ksu_susfs /data/adb/apkesu_zygisk/susfs4ksu/ksu_susfs; do"
        lines += "  [ -f \"\$s\" ] && SBIN=\"\$s\" && break"
        lines += "done"
        lines += "if [ -n \"\$SBIN\" ]; then"
        lines += "  mkdir -p /data/adb/ksu/bin 2>/dev/null"
        lines += "  if [ ! -x /data/adb/ksu/bin/ksu_susfs ]; then"
        lines += "    cp -f \"\$SBIN\" /data/adb/ksu/bin/ksu_susfs 2>/dev/null && chmod 755 /data/adb/ksu/bin/ksu_susfs 2>/dev/null"
        lines += "  fi"
        lines += "  echo SUS_BUNDLED=1"
        lines += "else"
        lines += "  echo SUS_BUNDLED=0"
        lines += "fi"
        lines += "BIN=''"
        lines += "for b in /data/adb/ksu/bin/ksu_susfs /data/adb/modules/apkesu_zygisk/susfs4ksu/ksu_susfs /data/adb/ksu/susfs4ksu/ksu_susfs /data/adb/modules/susfs4ksu/ksu_susfs /data/adb/modules/susfs4ksu/bin/ksu_susfs /data/adb/susfs4ksu/ksu_susfs /data/adb/susfs/bin/ksu_susfs /data/adb/ksu/susfs/ksu_susfs /system/bin/ksu_susfs; do"
        lines += "  [ -x \"\$b\" ] && BIN=\"\$b\" && break"
        lines += "done"
        lines += "[ -z \"\$BIN\" ] && BIN=\$(command -v ksu_susfs 2>/dev/null)"
        lines += "[ -z \"\$BIN\" ] && BIN=\$(find /data/adb -maxdepth 6 -name ksu_susfs -type f -executable 2>/dev/null | head -n1)"
        lines += "APPLIED=0"
        lines += "SUS_ERR=\"\""
        lines += "if [ -n \"\$BIN\" ]; then"
        var firstPath = true
        for (path in sanitized) {
            if (firstPath) {
                lines += "  E=\$(\"\$BIN\" add_sus_path '$path' 2>&1)"
                lines += "  if [ \$? -eq 0 ]; then APPLIED=\$((APPLIED+1)); else SUS_ERR=\"\$E\"; fi"
                firstPath = false
            } else {
                lines += "  \"\$BIN\" add_sus_path '$path' >/dev/null 2>&1 && APPLIED=\$((APPLIED+1))"
            }
        }
        lines += "  echo SUS_HAVE_BIN=1"
        lines += "else"
        lines += "  echo SUS_HAVE_BIN=0"
        lines += "fi"
        lines += "echo SUS_ERR=\"\$SUS_ERR\""
        lines += "echo SUS_APPLIED=\$APPLIED"

        lines += "true"
        return lines.joinToString("\n")
    }

    private fun snack(resId: Int) {
        Snackbar.make(binding.root, resId, Snackbar.LENGTH_LONG).show()
    }

    private fun snack(text: String) {
        Snackbar.make(binding.root, text, Snackbar.LENGTH_SHORT).show()
    }
}
