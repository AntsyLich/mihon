package eu.kanade.presentation.reader.appbars

import androidx.compose.runtime.Composable
import eu.kanade.presentation.components.AppBar
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.VolumeOff
import mihon.icons.materialsymbols.automirroredrounded.VolumeUp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun musicMuteAction(muted: Boolean, onClick: () -> Unit): AppBar.Action {
    return AppBar.Action(
        title = stringResource(if (muted) MR.strings.action_unmute_music else MR.strings.action_mute_music),
        icon = if (muted) {
            MaterialSymbols.AutoMirroredRounded.VolumeOff
        } else {
            MaterialSymbols.AutoMirroredRounded.VolumeUp
        },
        onClick = onClick,
    )
}
