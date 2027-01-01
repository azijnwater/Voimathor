package fi.voima.thor

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.Card
import fi.voima.thor.ui.components.FocusMarkPreview
import fi.voima.thor.ui.components.RowFocusOutset
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where a row's focus mark lands. On 2026-12-11 the mark was drawn on the row's own bounds, and rows have no side
 * padding, so on the Thor it sat on the first and last letters of every row. These pin the rule: the mark leaves
 * room around the row's text and still fits inside the card.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class FocusMarkGeometryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun resetMarks() { FocusMarkPreview.showAll = false }

    /** "Temperature unit" broke inside its first word on the bottom screen. */
    @Test fun aControlGoesUnderATitleWithAWordTooLongBesideIt() {
        rule.setContent {
            VoimaTheme {
                Box(Modifier.width(300.dp)) {
                    SettingRow("Counterproductive unit") { Box(Modifier.testTag("control").size(150.dp, 30.dp)) }
                }
            }
        }
        val title = rule.onNodeWithText("Counterproductive unit").getBoundsInRoot()
        val control = rule.onNodeWithTag("control").getBoundsInRoot()
        assertTrue("$control isn't under $title", control.top >= title.bottom)
    }

    @Test fun rowMarkClearsTheTextAndStaysInTheCard() {
        ShotTheme.apply()
        val shots = System.getenv("VOIMA_SHOTS")
        FocusMarkPreview.showAll = shots != null
        rule.setContent {
            VoimaTheme {
                Card(Modifier.testTag("card")) {
                    SettingRow("Root access", "Clocks, fan, radios and screens", onClick = {}) {
                        fi.voima.thor.ui.components.Txt("Allowed")
                    }
                    ToggleRow("Wi-Fi", true) {}
                }
            }
        }
        if (shots != null) {
            rule.waitForIdle()
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val dir = File(shots).apply { mkdirs() }
            File(dir, "focus_geometry.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        val card = rule.onNodeWithTag("card").getBoundsInRoot()
        for ((rowText, edgeTexts) in listOf("Root access" to listOf("Root access", "Allowed"), "Wi-Fi" to listOf("Wi-Fi"))) {
            val row = rule.onNodeWithText(rowText).getBoundsInRoot()
            val markLeft = row.left - RowFocusOutset.width
            val markRight = row.right + RowFocusOutset.width
            assertTrue("mark of $rowText leaves the card: $markLeft < ${card.left}", markLeft >= card.left)
            assertTrue("mark of $rowText leaves the card: $markRight > ${card.right}", markRight <= card.right)
            for (t in edgeTexts) {
                val text = rule.onNodeWithText(t, useUnmergedTree = true).getBoundsInRoot()
                assertTrue("mark sits on \"$t\" (left gap ${text.left - markLeft})", text.left - markLeft >= 8.dp)
                assertTrue("mark sits on \"$t\" (right gap ${markRight - text.right})", markRight - text.right >= 8.dp)
            }
        }
    }
}
