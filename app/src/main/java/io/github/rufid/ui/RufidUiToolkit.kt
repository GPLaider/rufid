package io.github.rufid.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import io.github.rufid.R
import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.usb.UsbMassStorageDevice

enum class RufidTab(val label: String) {
    Write("WRITE"),
    Format("FORMAT"),
    Health("HEALTH"),
    Recover("RECOVER"),
}

enum class RufidButtonTone {
    Primary,
    Secondary,
    Danger,
}

data class RufidPalette(
    val isDark: Boolean,
    val background: Int,
    val surface: Int,
    val surfaceAlt: Int,
    val field: Int,
    val text: Int,
    val muted: Int,
    val stroke: Int,
    val primary: Int,
    val primarySoft: Int,
    val danger: Int,
    val dangerSoft: Int,
    val success: Int,
    val onAccent: Int,
) {
    companion object {
        fun from(context: Context): RufidPalette {
            val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return if (nightMode == Configuration.UI_MODE_NIGHT_YES) {
                RufidPalette(
                    isDark = true,
                    background = Color.rgb(13, 18, 19),
                    surface = Color.rgb(22, 29, 30),
                    surfaceAlt = Color.rgb(30, 39, 41),
                    field = Color.rgb(16, 23, 24),
                    text = Color.rgb(235, 241, 240),
                    muted = Color.rgb(159, 173, 174),
                    stroke = Color.rgb(48, 60, 62),
                    primary = Color.rgb(72, 203, 188),
                    primarySoft = Color.rgb(18, 55, 52),
                    danger = Color.rgb(255, 136, 111),
                    dangerSoft = Color.rgb(65, 34, 29),
                    success = Color.rgb(101, 214, 144),
                    onAccent = Color.rgb(7, 26, 27),
                )
            } else {
                RufidPalette(
                    isDark = false,
                    background = Color.rgb(247, 249, 249),
                    surface = Color.rgb(255, 255, 255),
                    surfaceAlt = Color.rgb(239, 245, 245),
                    field = Color.rgb(255, 255, 255),
                    text = Color.rgb(29, 35, 36),
                    muted = Color.rgb(91, 105, 108),
                    stroke = Color.rgb(216, 224, 224),
                    primary = Color.rgb(0, 109, 119),
                    primarySoft = Color.rgb(229, 246, 245),
                    danger = Color.rgb(174, 64, 49),
                    dangerSoft = Color.rgb(252, 235, 232),
                    success = Color.rgb(45, 106, 79),
                    onAccent = Color.WHITE,
                )
            }
        }
    }
}

interface RufidHostCallbacks {
    val context: Context
    val palette: RufidPalette
    fun requireAuthorizedUsbDevice(): UsbMassStorageDevice?
    fun runIo(title: String, work: (CancellationToken) -> Unit)
    fun postProgress(message: String, percent: Int)
    fun postStatus(message: String)
    fun postUi(action: () -> Unit)
    fun showMessage(title: String, message: String)
    fun requestExportTree(onTreeSelected: (android.net.Uri) -> Unit)
}

class RufidUiKit(
    private val context: Context,
    val ui: RufidPalette,
) {
    fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun roundedDrawable(fillColor: Int, strokeColor: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius.toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }

    fun panel(title: String, configure: LinearLayout.() -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(ui.surface, ui.stroke, dp(12))
            setPadding(dp(14), dp(12), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
            addView(sectionHeader(title))
            configure()
        }

    fun sectionHeader(title: String): TextView =
        TextView(context).apply {
            text = title
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ui.text)
            setPadding(0, 0, 0, dp(8))
        }

    fun hintLabel(textValue: String): TextView =
        TextView(context).apply {
            text = textValue
            textSize = 12f
            setTextColor(ui.muted)
            setPadding(0, dp(4), 0, dp(6))
        }

    fun bodyText(initial: String): TextView =
        TextView(context).apply {
            text = initial
            textSize = 13f
            setTextColor(ui.text)
            setPadding(0, dp(4), 0, dp(4))
        }

    fun checkOption(label: String, checked: Boolean = false, onChanged: (Boolean) -> Unit = {}): CheckBox =
        CheckBox(context).apply {
            text = label
            textSize = 13f
            setTextColor(ui.text)
            buttonTintList = ColorStateList.valueOf(ui.primary)
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }

    fun buttonRow(vararg buttons: Button): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            buttons.forEachIndexed { index, button ->
                button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) leftMargin = dp(8)
                }
                addView(button)
            }
        }

    fun actionButton(label: String, tone: RufidButtonTone = RufidButtonTone.Secondary, action: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            setSingleLine(false)
            ellipsize = null
            setHorizontallyScrolling(false)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(40)
            minimumHeight = dp(40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            applyTone(this, tone)
            setOnClickListener { action() }
        }

    fun phaseLabel(phase: Progress.Phase): String = when (phase) {
        Progress.Phase.Writing -> context.getString(R.string.ctr_phase_writing)
        Progress.Phase.Verifying -> context.getString(R.string.ctr_phase_verifying)
        Progress.Phase.Populating -> context.getString(R.string.ctr_phase_populating)
        Progress.Phase.VerifyingNtfs -> context.getString(R.string.ctr_phase_verifying_ntfs)
        Progress.Phase.CopyingSparse -> context.getString(R.string.ctr_phase_copying_sparse)
        Progress.Phase.ComparingSparse -> context.getString(R.string.ctr_phase_comparing_sparse)
        Progress.Phase.Finished -> context.getString(R.string.ctr_phase_finished)
    }

    fun applyTone(button: Button, tone: RufidButtonTone) {
        val (fill, stroke, textColor) = when (tone) {
            RufidButtonTone.Primary -> Triple(ui.primary, ui.primary, ui.onAccent)
            RufidButtonTone.Secondary -> Triple(ui.surfaceAlt, ui.stroke, ui.text)
            RufidButtonTone.Danger -> Triple(ui.dangerSoft, ui.danger, ui.danger)
        }
        button.background = roundedDrawable(fill, stroke, dp(8))
        button.setTextColor(textColor)
    }
}
