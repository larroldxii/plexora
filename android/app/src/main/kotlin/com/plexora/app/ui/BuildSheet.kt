package com.plexora.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.SongBySong

/** While the first song for a playlist built song by song is looked for. */
@Composable
internal fun BuildWait(b: SongBySong) = Modal(b.title, b::finish, wide = 460.dp, firm = true) {
    Column(Modifier.fillMaxWidth().heightIn(min = 180.dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (!b.over && b.problem.isEmpty()) Waiting()
        Words(b.says, color = Colors.text2, align = TextAlign.Center)
        if (b.problem.isNotEmpty()) Btn("Try again", onClick = b::next)
    }
}
