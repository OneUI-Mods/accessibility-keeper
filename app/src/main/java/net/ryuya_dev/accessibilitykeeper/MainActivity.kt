package net.ryuya_dev.accessibilitykeeper

import android.os.Bundle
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
    private lateinit var guardStatus: TextView
    private lateinit var resetGuardButton: MaterialButton
    private lateinit var enabled: MaterialSwitch
    private lateinit var modes: RadioGroup
    private lateinit var apps: LinearLayout
    private val appSwitches = mutableMapOf<String, MaterialSwitch>()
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
        content.addView(
            MaterialCardView(
                    this,
                    null,
                    com.google.android.material.R.attr.materialCardViewFilledStyle,
                )
                .apply {
                    radius = dp(16).toFloat()
                    setContentPadding(dp(16), dp(12), dp(16), dp(12))
                    addView(status)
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
                    R.string.crash_guard_status_waiting,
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

        val card =
            MaterialCardView(
                    this,
                    null,
                    com.google.android.material.R.attr.materialCardViewFilledStyle,
                )
                .apply {
                    radius = dp(24).toFloat()
                    strokeWidth = 0
                    cardElevation = 0f
                    setContentPadding(dp(16), dp(8), dp(16), dp(16))
                    layoutParams =
                        LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { topMargin = dp(12) }
                }
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        enabled =
            MaterialSwitch(this).apply {
                setText(R.string.keep_permission)
                minHeight = dp(56)
                setOnCheckedChangeListener { _, checked ->
                    ModuleApplication.settings
                        ?.edit()
                        ?.putBoolean(KeeperHooks.KEY_ENABLED, checked)
                        ?.apply()
                    modes.isEnabled = checked
                    for (index in 0 until modes.childCount) {
                        modes.getChildAt(index).isEnabled = checked
                    }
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
        show()
    }

    override fun onStop() {
        ModuleApplication.listeners -= refresh
        super.onStop()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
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
        status.setText(if (settings == null) R.string.status_waiting else R.string.status_ready)
        val on = settings?.getBoolean(KeeperHooks.KEY_ENABLED, true) ?: true
        enabled.isEnabled = settings != null
        enabled.isChecked = on
        modes.check(
            if (settings?.getBoolean(KeeperHooks.KEY_RECONNECT, false) == true) R.id.mode_reconnect
            else R.id.mode_wait,
        )
        for (index in 0 until modes.childCount) {
            modes.getChildAt(index).isEnabled = settings != null && on
        }
        modes.visibility = View.VISIBLE

        resetGuardButton.isEnabled = settings != null && !resettingGuard
        guardStatus.text =
            when {
                settings == null -> getString(R.string.crash_guard_status_waiting)
                lastResetFailed -> getString(R.string.crash_guard_reset_failed)
                else -> {
                    val currentEpoch = runCatching {
                        settings.getLong(SystemServerCrashGuard.KEY_RESET_EPOCH, 0L)
                    }
                        .getOrDefault(0L)
                    when (
                        val reported = SystemServerCrashGuard.readReportedStatus(this, currentEpoch)
                    ) {
                        is SystemServerCrashGuard.ReportedStatus.Blocked ->
                            getString(R.string.crash_guard_status_blocked, reported.failures)
                        SystemServerCrashGuard.ReportedStatus.RESET_PENDING ->
                            getString(R.string.crash_guard_status_reset_pending)
                        SystemServerCrashGuard.ReportedStatus.Healthy ->
                            getString(R.string.crash_guard_status_normal)
                        SystemServerCrashGuard.ReportedStatus.UNKNOWN ->
                            if (currentEpoch > 0L) {
                                getString(R.string.crash_guard_status_reset_pending)
                            } else {
                                getString(R.string.crash_guard_status_normal)
                            }
                    }
                }
            }
    }

    private fun showLicenses() = LicenseDocuments.show(this)
}
