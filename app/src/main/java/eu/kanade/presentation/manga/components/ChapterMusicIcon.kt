package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.MusicNote
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Marks a chapter with music, sized to the title next to it, which is [textHeight] pixels high.
 */
@Composable
internal fun ChapterMusicIcon(read: Boolean, textHeight: Int) {
    Icon(
        imageVector = MaterialSymbols.RoundedFilled.MusicNote,
        contentDescription = stringResource(MR.strings.chapter_has_music),
        modifier = Modifier
            .sizeIn(maxHeight = with(LocalDensity.current) { textHeight.toDp() - 2.dp }),
        tint = LocalContentColor.current.copy(alpha = if (read) DISABLED_ALPHA else SECONDARY_ALPHA),
    )
}
