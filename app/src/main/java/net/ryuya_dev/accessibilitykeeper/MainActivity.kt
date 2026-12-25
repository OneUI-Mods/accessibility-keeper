package net.ryuya_dev.accessibilitykeeper

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.concurrent.Executors

/** AccessibilityKeeper の設定およびブートループ保護管理画面。 */
class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var hookStatus: TextView
    private lateinit var guardStatus: TextView
    private lateinit var resetGuardButton: MaterialButton
    private lateinit var enabled: MaterialSwitch
    private lateinit var modes: RadioGroup
    private lateinit var apps: LinearLayout
    private val appSwitches = mutableMapOf<String, MaterialSwitch>()
    private var appsLoadGeneration = 0
    private var updatingUi = false
    private val ioExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "AccessibilityKeeperUiIo").apply { isDaemon = true }
    }
    private var resettingGuard = false
    private var lastResetFailed = false
    private val refresh = { runOnUiThread { show() } }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun text(resource: Int, style: Int) =
        TextView(this).apply {
            setText(resource)
            setTextAppearance(style)
        }

    private fun settingsCard(bottomPadding: Int) =
        MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewFilledStyle)
            .apply {
                radius = dp(24).toFloat()
                strokeWidth = 0
                cardElevation = 0f
                setContentPadding(dp(16), dp(8), dp(16), dp(bottomPadding))
                layoutParams =
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { topMargin = dp(12) }
            }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(24), dp(20), dp(24))
            }
        content.addView(
            text(
                R.string.app_name,
                com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall,
            ),
        )
        content.addView(
            text(
                    R.string.summary,
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium,
                )
                .apply { setPadding(0, dp(8), 0, dp(12)) },
        )
        status =
            text(
                    R.string.status_waiting,
                    com.google.android.material.R.style.TextAppearance_Material3_TitleSmall,
                )
                .apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
        hookStatus =
            text(
                    R.string.hook_unknown,
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium,
                )
                .apply {
                    setPadding(0, dp(4), 0, 0)
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
        content.addView(
            MaterialCardView(
                    this,
                    null,
                    com.google.android.material.R.attr.materialCardViewFilledStyle,
                )
                .apply {
                    radius = dp(16).toFloat()
                    setContentPadding(dp(16), dp(12), dp(16), dp(12))
                    addView(
                        LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(status)
                            addView(hookStatus)
                        },
                    )
                },
        )
        val guardCard =
            MaterialCardView(
                    this,
                    null,
                    com.google.android.material.R.attr.materialCardViewFilledStyle,
                )
                .apply {
                    radius = dp(16).toFloat()
                    strokeWidth = 0
                    cardElevation = 0f
                    setContentPadding(dp(16), dp(12), dp(16), dp(12))
                    layoutParams =
                        LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { topMargin = dp(12) }
                }
        val guardInner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        guardInner.addView(
            text(
                R.string.crash_guard_title,
                com.google.android.material.R.style.TextAppearance_Material3_TitleSmall,
            ),
        )
        guardStatus =
            text(
                    R.string.crash_guard_status_unknown,
                    com.google.android.material.R.style.TextAppearance_Material3_BodySmall,
                )
                .apply {
                    setPadding(0, dp(4), 0, dp(8))
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
        guardInner.addView(guardStatus)
        resetGuardButton =
            MaterialButton(
                    this,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle,
                )
                .apply {
                    setText(R.string.crash_guard_reset_button)
                    minHeight = dp(48)
                    isEnabled = false
                    setOnClickListener { requestCrashGuardReset() }
                }
        guardInner.addView(resetGuardButton)
        guardCard.addView(guardInner)
        content.addView(guardCard)

        val card = settingsCard(bottomPadding = 16)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        enabled =
            MaterialSwitch(this).apply {
                setText(R.string.keep_permission)
                minHeight = dp(56)
                setOnCheckedChangeListener { _, checked ->
                    if (updatingUi) return@setOnCheckedChangeListener
                    val settings = ModuleApplication.settings
                    settings?.edit()?.putBoolean(KeeperHooks.KEY_ENABLED, checked)?.apply()
                    setOptionsEnabled(settings != null && checked)
                }
            }
        inner.addView(enabled)
        inner.addView(
            text(
                    R.string.after_force_stop,
                    com.google.android.material.R.style.TextAppearance_Material3_TitleSmall,
                )
                .apply { setPadding(0, dp(12), 0, dp(4)) },
        )
        modes =
            RadioGroup(this).apply {
                addView(
                    RadioButton(context).apply {
                        id = R.id.mode_wait
                        setText(R.string.mode_wait)
                        minHeight = dp(48)
                    },
                )
                addView(
                    RadioButton(context).apply {
                        id = R.id.mode_reconnect
                        setText(R.string.mode_reconnect)
                        minHeight = dp(48)
                    },
                )
                setOnCheckedChangeListener { _, checked ->
                    if (updatingUi) return@setOnCheckedChangeListener
                    ModuleApplication.settings
                        ?.edit()
                        ?.putBoolean(KeeperHooks.KEY_RECONNECT, checked == R.id.mode_reconnect)
                        ?.apply()
                }
            }
        inner.addView(modes)
        inner.addView(
            text(
                    R.string.mode_note,
                    com.google.android.material.R.style.TextAppearance_Material3_BodySmall,
                )
                .apply { setPadding(0, dp(8), 0, 0) },
        )
        card.addView(inner)
        content.addView(card)
        content.addView(
            text(
                    R.string.apps_title,
                    com.google.android.material.R.style.TextAppearance_Material3_TitleMedium,
                )
                .apply {
                    setPadding(0, dp(20), 0, dp(4))
                    ViewCompat.setAccessibilityHeading(this, true)
                },
        )
        content.addView(
            text(
                R.string.apps_note,
                com.google.android.material.R.style.TextAppearance_Material3_BodySmall,
            ),
        )
        apps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(apps)
        addMaterialYouCard(content)
        content.addView(
            MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                setText(R.string.licenses)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                layoutParams =
                    LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                        .apply { topMargin = dp(12) }
                setOnClickListener { showLicenses() }
            },
        )
        val scroll =
            ScrollView(this).apply {
                id = R.id.settings_scroll
                addView(
                    content,
                    android.widget.FrameLayout.LayoutParams(
                        -1,
                        -2,
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                    ),
                )
                addOnLayoutChangeListener { view, left, _, right, _, _, _, _, _ ->
                    val available = right - left - view.paddingLeft - view.paddingRight
                    val width = if (available > dp(640)) dp(640) else -1
                    val params = content.layoutParams
                    if (params.width != width) {
                        params.width = width
                        content.requestLayout()
                    }
                }
            }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        ModuleApplication.listeners += refresh
        loadApps()
        show()
    }

    override fun onStop() {
        appsLoadGeneration++
        ModuleApplication.listeners -= refresh
        super.onStop()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    /** パッケージ照会とアプリ名の取得は画面描画を妨げないように別スレッドで行う。 */
    private fun loadApps() {
        val generation = ++appsLoadGeneration
        ioExecutor.execute {
            val items = runCatching {
                val pm = packageManager
                val services =
                    pm.queryIntentServices(
                        Intent(AccessibilityService.SERVICE_INTERFACE),
                        PackageManager.ResolveInfoFlags.of(0L),
                    )
                ExcludedAppsStore.deduplicateAndSort(
                    services.mapNotNull { result ->
                        val service = result.serviceInfo ?: return@mapNotNull null
                        val name = service.packageName ?: return@mapNotNull null
                        val label = runCatching {
                            service.applicationInfo?.loadLabel(pm)?.toString().orEmpty()
                        }
                            .getOrDefault(name)
                        AccessibilityAppItem(name, label)
                    },
                )
            }
                .onFailure { Log.w(KeeperHooks.TAG, "ユーザー補助アプリの取得に失敗しました", it) }
                .getOrDefault(emptyList())
            runOnUiThread {
                if (generation != appsLoadGeneration || isFinishing || isDestroyed)
                    return@runOnUiThread
                renderApps(items)
            }
        }
    }

    private fun renderApps(items: List<AccessibilityAppItem>) {
        apps.removeAllViews()
        appSwitches.clear()
        if (items.isEmpty()) {
            apps.addView(
                text(
                        R.string.apps_empty,
                        com.google.android.material.R.style.TextAppearance_Material3_BodyMedium,
                    )
                    .apply { setPadding(0, dp(12), 0, 0) },
            )
            return
        }
        val labelCounts = items.groupingBy { it.label }.eachCount()
        val card = settingsCard(bottomPadding = 8)
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (item in items) {
            val switch =
                MaterialSwitch(this).apply {
                    text =
                        if (labelCounts.getValue(item.label) > 1) {
                            getString(R.string.app_label_with_package, item.label, item.packageName)
                        } else item.label
                    minHeight = dp(56)
                    layoutParams =
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    setOnCheckedChangeListener { _, checked ->
                        if (updatingUi) return@setOnCheckedChangeListener
                        runCatching {
                            ModuleApplication.settings?.let {
                                ExcludedAppsStore.setAppKept(it, item.packageName, checked)
                            }
                        }
                            .onFailure {
                                Log.w(KeeperHooks.TAG, "アプリの除外設定を保存できませんでした", it)
                                show()
                            }
                    }
                }
            appSwitches[item.packageName] = switch
            rows.addView(switch)
        }
        card.addView(rows)
        apps.addView(card)
        show()
    }

    private fun setOptionsEnabled(available: Boolean) {
        modes.isEnabled = available
        for (index in 0 until modes.childCount) {
            modes.getChildAt(index).isEnabled = available
        }
        appSwitches.values.forEach { it.isEnabled = available }
    }

    private fun syncAppSwitches(settings: SharedPreferences?) {
        val excluded = ExcludedAppsStore.readExcluded(settings)
        for ((packageName, switch) in appSwitches) {
            switch.isChecked = ExcludedAppsStore.isKept(excluded, packageName)
        }
    }

    /** RemotePreferences の resetEpoch を同期 commit() で更新し、CrashGuard の手動解除を要求する。 */
    private fun requestCrashGuardReset() {
        val settings = ModuleApplication.settings ?: return
        if (resettingGuard) return
        resettingGuard = true
        lastResetFailed = false
        resetGuardButton.isEnabled = false
        ioExecutor.execute {
            val committed = runCatching {
                val currentEpoch = settings.getLong(SystemServerCrashGuard.KEY_RESET_EPOCH, 0L)
                settings
                    .edit()
                    .putLong(SystemServerCrashGuard.KEY_RESET_EPOCH, currentEpoch + 1L)
                    .commit()
            }
                .getOrDefault(false)
            runOnUiThread {
                resettingGuard = false
                lastResetFailed = !committed
                show()
            }
        }
    }

    private fun show() {
        val settings = ModuleApplication.settings
        status.setText(
            if (ModuleApplication.isConnected) R.string.status_connected
            else R.string.status_waiting,
        )
        val report =
            SystemServerCrashGuard.readReportedStatus(
                DexKitProvider.guardStatusPrefs(this),
                SystemServerCrashGuard.readResetEpoch(settings),
                SystemServerCrashGuard.bootCount(this),
            )
        hookStatus.setText(
            when (report.hook) {
                SystemServerCrashGuard.HookStatus.INSTALLED -> R.string.hook_installed
                SystemServerCrashGuard.HookStatus.FAILED -> R.string.hook_failed
                SystemServerCrashGuard.HookStatus.SUPPRESSED -> R.string.hook_suppressed
                SystemServerCrashGuard.HookStatus.UNKNOWN -> R.string.hook_unknown
            },
        )
        val on = settings?.getBoolean(KeeperHooks.KEY_ENABLED, true) ?: true
        updatingUi = true
        try {
            enabled.isEnabled = settings != null
            enabled.isChecked = on
            modes.check(
                if (settings?.getBoolean(KeeperHooks.KEY_RECONNECT, false) == true)
                    R.id.mode_reconnect
                else R.id.mode_wait,
            )
            syncAppSwitches(settings)
            setOptionsEnabled(settings != null && on)
        } finally {
            updatingUi = false
        }

        resetGuardButton.isEnabled = settings != null && !resettingGuard
        guardStatus.text =
            if (lastResetFailed) getString(R.string.crash_guard_reset_failed)
            else
                when (val guard = report.guard) {
                    is SystemServerCrashGuard.ReportedStatus.Blocked ->
                        getString(R.string.crash_guard_status_blocked, guard.failures)
                    SystemServerCrashGuard.ReportedStatus.RESET_PENDING ->
                        getString(R.string.crash_guard_status_reset_pending)
                    SystemServerCrashGuard.ReportedStatus.Allowed ->
                        getString(R.string.crash_guard_status_normal)
                    SystemServerCrashGuard.ReportedStatus.UNKNOWN ->
                        getString(R.string.crash_guard_status_unknown)
                }
    }

    private fun showLicenses() = LicenseDocuments.show(this)
}
