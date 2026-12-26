package io.github.rufid.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.MarginLayoutParams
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
        RufidButtonRow(context, buttons, dp(8)).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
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
            minHeight = dp(48)
            minimumHeight = dp(48)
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

/**
 * Horizontal button row that keeps equal column widths and equal row heights without baseline
 * alignment. When [adaptiveGrid] is set and the measured single-line labels do not fit, the row
 * falls back to [fallbackColumns] columns (for example 2x2 for the four top tabs).
 */
class RufidButtonRow(
    context: Context,
    buttons: Array<out Button>,
    private val spacingPx: Int,
    private val adaptiveGrid: Boolean = false,
    private val preferredColumns: Int = buttons.size,
    private val fallbackColumns: Int = 2,
) : LinearLayout(context) {
    private var measuredColumns = 1
    private var measuredColumnWidth = 0
    private var measuredRowHeights = IntArray(0)
    private var measuredChildren: Array<View> = emptyArray()

    init {
        orientation = HORIZONTAL
        setBaselineAligned(false)
        buttons.forEach { button ->
            button.isSingleLine = false
            button.ellipsize = null
            button.setHorizontallyScrolling(false)
            button.gravity = Gravity.CENTER
            addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun visibleChildren(): Array<View> {
        val result = ArrayList<View>(childCount)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility != View.GONE) result.add(child)
        }
        return result.toTypedArray()
    }

    private fun naturalWidth(child: View): Int {
        val button = child as? Button
        val textWidth = if (button != null) {
            kotlin.math.ceil(button.paint.measureText(button.text?.toString().orEmpty()).toDouble()).toInt()
        } else {
            child.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            child.measuredWidth
        }
        val lp = child.layoutParams as? MarginLayoutParams
        return textWidth + buttonPaddingWidth(button) +
            (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
    }

    private fun buttonPaddingWidth(button: Button?): Int {
        if (button == null) return 0
        return button.paddingLeft + button.paddingRight
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val children = visibleChildren()
        val count = children.size
        measuredChildren = children
        if (count == 0) {
            measuredColumns = 1
            measuredColumnWidth = 0
            measuredRowHeights = IntArray(0)
            setMeasuredDimension(
                View.resolveSize(paddingLeft + paddingRight, widthMeasureSpec),
                View.resolveSize(paddingTop + paddingBottom, heightMeasureSpec),
            )
            return
        }
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val available = if (widthMode == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        }
        val maxNatural = children.maxOf { naturalWidth(it) }
        fun rowWidthFor(columns: Int): Int =
            if (columns <= 0) 0 else maxNatural * columns + spacingPx * (columns - 1)
        val columns = if (adaptiveGrid) {
            if (widthMode == MeasureSpec.UNSPECIFIED) {
                preferredColumns.coerceIn(1, count)
            } else {
                val preferred = preferredColumns.coerceIn(1, count)
                val fallback = fallbackColumns.coerceIn(1, count)
                when {
                    rowWidthFor(preferred) <= available -> preferred
                    rowWidthFor(fallback) <= available -> fallback
                    else -> 1
                }
            }
        } else {
            count
        }
        val columnGaps = spacingPx * (columns - 1)
        val columnWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            maxNatural
        } else {
            ((available - columnGaps) / columns).coerceAtLeast(0)
        }
        val rows = (count + columns - 1) / columns
        val rowHeights = IntArray(rows)
        val widthSpec = MeasureSpec.makeMeasureSpec(columnWidth, MeasureSpec.EXACTLY)
        val heightUnspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (index in 0 until count) {
            val child = children[index]
            val row = index / columns
            child.measure(widthSpec, heightUnspecified)
            val lp = child.layoutParams as? MarginLayoutParams
            val childHeight = child.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            if (childHeight > rowHeights[row]) rowHeights[row] = childHeight
        }
        for (index in 0 until count) {
            val child = children[index]
            val row = index / columns
            val lp = child.layoutParams as? MarginLayoutParams
            val exactHeight = (rowHeights[row] - (lp?.topMargin ?: 0) - (lp?.bottomMargin ?: 0))
                .coerceAtLeast(0)
            child.measure(widthSpec, MeasureSpec.makeMeasureSpec(exactHeight, MeasureSpec.EXACTLY))
        }
        measuredColumns = columns
        measuredColumnWidth = columnWidth
        measuredRowHeights = rowHeights
        val totalHeight = paddingTop + paddingBottom +
            rowHeights.sum() + spacingPx * (rows - 1)
        val desiredWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            columnWidth * columns + columnGaps
        } else {
            widthSize
        }
        setMeasuredDimension(
            View.resolveSize(desiredWidth, widthMeasureSpec),
            View.resolveSize(totalHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val children = measuredChildren
        if (children.isEmpty() || measuredColumns < 1) return
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var childTop = paddingTop
        measuredRowHeights.forEachIndexed { row, rowHeight ->
            for (column in 0 until measuredColumns) {
                val index = row * measuredColumns + column
                if (index >= children.size) break
                val child = children[index]
                val lp = child.layoutParams as? MarginLayoutParams
                val slot = if (rtl) measuredColumns - 1 - column else column
                val childLeft = paddingLeft + slot * (measuredColumnWidth + spacingPx) +
                    (lp?.leftMargin ?: 0)
                val childTopOffset = childTop + (lp?.topMargin ?: 0)
                child.layout(
                    childLeft,
                    childTopOffset,
                    childLeft + child.measuredWidth,
                    childTopOffset + child.measuredHeight,
                )
            }
            childTop += rowHeight + spacingPx
        }
    }
}
