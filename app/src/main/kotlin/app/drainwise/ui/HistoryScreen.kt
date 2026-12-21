package app.drainwise.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** Past battery runs and the level-range report, under one tab. */
@Composable
fun HistoryScreen(modifier: Modifier) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier) {
        Column(Modifier.padding(horizontal = Space.l)) {
            ScreenTitle("History", if (page == 0) "Every unplug and plug-in, kept apart" else "Screen time between two battery levels")
            Segmented(listOf("Battery runs", "Level ranges"), page) { page = it }
        }
        if (page == 0) SessionsScreen(Modifier.weight(1f).padding(top = Space.m)) else RangesScreen(Modifier.weight(1f).padding(top = Space.m))
    }
}
