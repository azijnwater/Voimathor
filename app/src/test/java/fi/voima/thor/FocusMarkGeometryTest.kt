package fi.voima.thor

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.Card
import fi.voima.thor.ui.components.RowFocusOutset
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Where a row's focus mark lands. On 2026-12-11 the mark was drawn on the row's own bounds, and rows have no side
 * padding, so on the Thor it sat on the first and last letters of every row. These pin the rule: the mark leaves
 * room around the row's text and still fits inside the card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class FocusMarkGeometryTest {
    @get:Rule val rule = createComposeRule()

    @Test fun rowMarkClearsTheTextAndStaysInTheCard() {
        ShotTheme.apply()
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
