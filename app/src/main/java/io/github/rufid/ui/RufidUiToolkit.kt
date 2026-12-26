package io.github.rufid.ui

import android.annotation.SuppressLint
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
 * Horizontal button grid that keeps equal heights per row and avoids baseline alignment.
 *
 * Columns are reduced only as far as needed so every button's longest unbreakable token fits its
 * usable column (including text transform and horizontal padding). A trailing partial row stretches
 * across the full width rather than leaving empty slots. CJK characters may wrap individually.
 * When [adaptiveGrid] is set, [preferredColumns] is tried first (for example 4 tabs across), then
 * [fallbackColumns] (for example 2x2 when narrower), then a single stacked column.
 *
 * Programmatic-only view: the button array constructor is intentional, so this scoped suppression
 * only covers the missing XML inflation constructor expected by Lint's ViewConstructor check.
 */
@SuppressLint("ViewConstructor")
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
    private var measuredFullRowWidth = 0
    private var visibleCount = 0
    private val visibleChildren = arrayOfNulls<View>(buttons.size)
    private val rowHeights = IntArray(buttons.size)

    init {
        orientation = HORIZONTAL
        setBaselineAligned(false)
        val minTouchHeight = (48 * resources.displayMetrics.density).toInt()
        buttons.forEach { button ->
            if (button.minimumHeight < minTouchHeight) {
                button.minimumHeight = minTouchHeight
                button.minHeight = minTouchHeight
            }
            button.isSingleLine = false
            button.ellipsize = null
            button.setHorizontallyScrolling(false)
            button.gravity = Gravity.CENTER
            addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun requiredWidth(child: View): Int {
        val lp = child.layoutParams as? MarginLayoutParams
        val margins = (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
        val button = child as? Button
        if (button != null) {
            return longestTokenWidth(button) + button.paddingLeft + button.paddingRight + margins
        }
        child.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        return child.measuredWidth + margins
    }

    private fun longestTokenWidth(button: Button): Int {
        val raw = button.text ?: return 0
        if (raw.isEmpty()) return 0
        val text: CharSequence = button.transformationMethod?.getTransformation(raw, button) ?: raw
        val paint = button.paint
        var longest = 0f
        var tokenStart = -1
        var index = 0
        val length = text.length
        while (index < length) {
            val codePoint = Character.codePointAt(text, index)
            val next = index + Character.charCount(codePoint)
            if (Character.isWhitespace(codePoint) || isCjkCodePoint(codePoint)) {
                if (tokenStart >= 0) {
                    val width = paint.measureText(text, tokenStart, index)
                    if (width > longest) longest = width
                    tokenStart = -1
                }
                if (!Character.isWhitespace(codePoint)) {
                    val width = paint.measureText(text, index, next)
                    if (width > longest) longest = width
                }
            } else if (tokenStart < 0) {
                tokenStart = index
            }
            index = next
        }
        if (tokenStart >= 0) {
            val width = paint.measureText(text, tokenStart, length)
            if (width > longest) longest = width
        }
        return kotlin.math.ceil(longest.toDouble()).toInt()
    }

    private fun isCjkCodePoint(codePoint: Int): Boolean =
        (codePoint in 0x3040..0x30FF) ||
            (codePoint in 0x3400..0x4DBF) ||
            (codePoint in 0x4E00..0x9FFF) ||
            (codePoint in 0xAC00..0xD7AF) ||
            (codePoint in 0xF900..0xFAFF) ||
            (codePoint in 0x20000..0x2FA1F)

    private fun fitsInColumns(columns: Int, available: Int, requiredWidth: Int): Boolean {
        if (columns <= 0) return false
        val gaps = spacingPx * (columns - 1)
        if (available < gaps) return false
        return requiredWidth <= (available - gaps) / columns
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var count = 0
        var maxRequired = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            visibleChildren[count] = child
            count++
            val required = requiredWidth(child)
            if (required > maxRequired) maxRequired = required
        }
        visibleCount = count
        if (count == 0) {
            measuredColumns = 1
            measuredColumnWidth = 0
            measuredFullRowWidth = 0
            setMeasuredDimension(
                View.resolveSize(paddingLeft + paddingRight, widthMeasureSpec),
                View.resolveSize(paddingTop + paddingBottom, heightMeasureSpec),
            )
            return
        }
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = widthMode == MeasureSpec.UNSPECIFIED
        val available = if (unspecified) {
            Int.MAX_VALUE
        } else {
            (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        }
        val columns = if (adaptiveGrid) {
            val preferred = preferredColumns.coerceIn(1, count)
            val fallback = fallbackColumns.coerceIn(1, count)
            when {
                unspecified -> preferred
                fitsInColumns(preferred, available, maxRequired) -> preferred
                fitsInColumns(fallback, available, maxRequired) -> fallback
                else -> 1
            }
        } else if (unspecified) {
            count
        } else {
            var candidate = count
            while (candidate > 1 && !fitsInColumns(candidate, available, maxRequired)) candidate--
            candidate
        }
        val columnGaps = spacingPx * (columns - 1)
        val columnWidth = if (unspecified) {
            maxRequired
        } else {
            ((available - columnGaps) / columns).coerceAtLeast(0)
        }
        val fullRowWidth = if (unspecified) columnWidth * columns + columnGaps else available
        val rows = (count + columns - 1) / columns
        var row = 0
        while (row < rows) {
            rowHeights[row] = 0
            row++
        }
        val heightUnspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var index = 0
        row = 0
        while (index < count) {
            val remaining = count - index
            val countInRow = if (remaining < columns) remaining else columns
            val slotWidth = if (countInRow < columns) {
                if (countInRow == 1) {
                    fullRowWidth
                } else {
                    ((fullRowWidth - spacingPx * (countInRow - 1)) / countInRow).coerceAtLeast(0)
                }
            } else {
                columnWidth
            }
            val slotWidthSpec = MeasureSpec.makeMeasureSpec(slotWidth, MeasureSpec.EXACTLY)
            var rowHeight = 0
            var column = 0
            while (column < countInRow) {
                val child = visibleChildren[index + column]!!
                child.measure(slotWidthSpec, heightUnspecified)
                val lp = child.layoutParams as? MarginLayoutParams
                val childHeight = child.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
                if (childHeight > rowHeight) rowHeight = childHeight
                column++
            }
            rowHeights[row] = rowHeight
            column = 0
            while (column < countInRow) {
                val child = visibleChildren[index + column]!!
                val lp = child.layoutParams as? MarginLayoutParams
                val exactHeight = (rowHeight - (lp?.topMargin ?: 0) - (lp?.bottomMargin ?: 0))
                    .coerceAtLeast(0)
                child.measure(slotWidthSpec, MeasureSpec.makeMeasureSpec(exactHeight, MeasureSpec.EXACTLY))
                column++
            }
            index += countInRow
            row++
        }
        measuredColumns = columns
        measuredColumnWidth = columnWidth
        measuredFullRowWidth = fullRowWidth
        var totalHeight = paddingTop + paddingBottom
        row = 0
        while (row < rows) {
            totalHeight += rowHeights[row]
            row++
        }
        if (rows > 1) totalHeight += spacingPx * (rows - 1)
        val desiredWidth = if (unspecified) columnWidth * columns + columnGaps else widthSize
        setMeasuredDimension(
            View.resolveSize(desiredWidth, widthMeasureSpec),
            View.resolveSize(totalHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val count = visibleCount
        if (count == 0 || measuredColumns < 1) return
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var childTop = paddingTop
        var rowStart = 0
        var row = 0
        while (rowStart < count) {
            val remaining = count - rowStart
            val countInRow = if (remaining < measuredColumns) remaining else measuredColumns
            val slotWidth = if (countInRow < measuredColumns) {
                if (countInRow == 1) {
                    measuredFullRowWidth
                } else {
                    ((measuredFullRowWidth - spacingPx * (countInRow - 1)) / countInRow).coerceAtLeast(0)
                }
            } else {
                measuredColumnWidth
            }
            var column = 0
            while (column < countInRow) {
                val child = visibleChildren[rowStart + column]!!
                val lp = child.layoutParams as? MarginLayoutParams
                val slot = if (rtl) countInRow - 1 - column else column
                val childLeft = paddingLeft + slot * (slotWidth + spacingPx) + (lp?.leftMargin ?: 0)
                val childTopOffset = childTop + (lp?.topMargin ?: 0)
                child.layout(
                    childLeft,
                    childTopOffset,
                    childLeft + child.measuredWidth,
                    childTopOffset + child.measuredHeight,
                )
                column++
            }
            childTop += rowHeights[row] + spacingPx
            rowStart += countInRow
            row++
        }
    }
}
