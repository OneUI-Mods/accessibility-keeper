package net.ryuya_dev.accessibilitykeeper

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.color.DynamicColors
import com.google.android.material.materialswitch.MaterialSwitch

internal fun isMaterialYouSupported(): Boolean = DynamicColors.isDynamicColorAvailable()

internal fun isMaterialYouEnabled(context: Context): Boolean =
    isMaterialYouSupported() &&
        context.getSharedPreferences("app_ui", Context.MODE_PRIVATE).getBoolean("dynamic", true)

internal fun setMaterialYouEnabled(context: Context, enabled: Boolean) {
    context
        .getSharedPreferences("app_ui", Context.MODE_PRIVATE)
        .edit()
        .putBoolean("dynamic", enabled)
        .apply()
}

internal fun Activity.addMaterialYouCard(parent: ViewGroup) {
    val card = layoutInflater.inflate(R.layout.material_you_card, parent, false)
    val toggle = card.findViewById<MaterialSwitch>(R.id.material_you_switch)
    toggle.isEnabled = isMaterialYouSupported()
    toggle.isChecked = isMaterialYouEnabled(this)
    if (!toggle.isEnabled) {
        card
            .findViewById<TextView>(R.id.material_you_description)
            .setText(R.string.material_you_unavailable)
    }
    toggle.setOnCheckedChangeListener { _, enabled ->
        setMaterialYouEnabled(this, enabled)
        recreate()
    }
    parent.addView(card)
}
