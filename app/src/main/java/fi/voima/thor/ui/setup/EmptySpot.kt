package fi.voima.thor.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/** A list with nothing in it yet: Voima keeps the place and says [line]. It greets once and then sits still. */
@Composable
internal fun EmptySpot(mood: SealMood, line: String, wear: SealWear? = null) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        SealCompanion(mood, size = 64.dp, wear = wear)
        Txt(line, Modifier.weight(1f, fill = false).speechBubble(Voima.Sunken).padding(horizontal = 14.dp, vertical = 8.dp), style = VoimaType.Body)
    }
}
