package io.github.rufid

import android.view.View
import android.widget.Button
import io.github.rufid.ui.RufidButtonRow
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalizedButtonRowTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun makeButton(label: String): Button = Button(context).apply {
        text = label
        setPadding(dp(16), dp(8), dp(16), dp(8))
        minWidth = 0
    }

    private fun transformedText(button: Button): String {
        val raw = button.text ?: return ""
        return button.transformationMethod?.getTransformation(raw, button)?.toString()
            ?: raw.toString()
    }

    private fun requiredWidth(button: Button): Int {
        val text = transformedText(button)
        val longest = text.split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .maxOfOrNull { button.paint.measureText(it) } ?: 0f
        return ceil(longest.toDouble()).toInt() + button.paddingLeft + button.paddingRight
    }

    private fun measureAndLayout(row: RufidButtonRow, width: Int) {
        row.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
    }

    private fun assertNoOverlap(row: RufidButtonRow) {
        for (i in 0 until row.childCount) {
            val a = row.getChildAt(i)
            assertTrue("button $i has non-positive width", a.width > 0)
            assertTrue("button $i has non-positive height", a.height > 0)
            for (j in i + 1 until row.childCount) {
                val b = row.getChildAt(j)
                val overlapsX = a.left < b.right && b.left < a.right
                val overlapsY = a.top < b.bottom && b.top < a.bottom
                assertTrue("buttons $i and $j overlap", !(overlapsX && overlapsY))
            }
        }
    }

    @Test
    fun threeButtonsWithLongLocalizedLabelsWrapAtConstrainedWidthAndFitAtGenerousWidth() {
        val buttons = arrayOf(
            makeButton("Cancel"),
            makeButton("Format USB partition"),
            makeButton("Отформатировать накопитель"),
        )
        val spacing = dp(8)
        val maxRequired = buttons.maxOf { requiredWidth(it) }
        val row = RufidButtonRow(context, buttons, spacing)

        val constrained = maxRequired * 2 + spacing
        measureAndLayout(row, constrained)
        assertTrue("last button should wrap to another row", buttons[2].top >= buttons[0].bottom)
        assertEquals("first two buttons should share the first row", buttons[0].top, buttons[1].top)
        for (button in buttons) {
            assertTrue(
                "button ${button.text} is narrower than its longest word",
                button.width >= requiredWidth(button),
            )
        }
        assertNoOverlap(row)

        val generous = maxRequired * buttons.size + spacing * (buttons.size - 1)
        measureAndLayout(row, generous)
        assertEquals("all buttons should share one row at generous width", buttons[0].top, buttons[2].top)
        for (i in 1 until buttons.size) {
            assertTrue(buttons[i].left > buttons[i - 1].left)
        }
        for (button in buttons) {
            assertTrue(button.width >= requiredWidth(button))
        }
        assertNoOverlap(row)
    }

    @Test
    fun fourAdaptiveButtonsFallBackToTwoByTwoAtConstrainedWidth() {
        val buttons = arrayOf(
            makeButton("Cancel"),
            makeButton("Format USB partition"),
            makeButton("Отформатировать накопитель"),
            makeButton("Продолжить"),
        )
        val spacing = dp(8)
        val maxRequired = buttons.maxOf { requiredWidth(it) }
        val row = RufidButtonRow(
            context,
            buttons,
            spacing,
            adaptiveGrid = true,
            preferredColumns = 4,
            fallbackColumns = 2,
        )

        measureAndLayout(row, maxRequired * 2 + spacing)
        assertEquals("first row pair", buttons[0].top, buttons[1].top)
        assertEquals("second row pair", buttons[2].top, buttons[3].top)
        assertTrue("second row should be below first", buttons[2].top >= buttons[0].bottom)
        for (button in buttons) {
            assertTrue(button.width >= requiredWidth(button))
        }
        assertNoOverlap(row)
    }
}
