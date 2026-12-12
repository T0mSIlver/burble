package dev.silver.burble.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.MusicOff
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.silver.burble.R
import dev.silver.burble.Settings

/**
 * What most people never change: the dictation languages, which follow the keyboard unless the
 * user picks their own on [LanguagesScreen], the keyboard and other apps' audio while dictating,
 * and whether a failed dictation is kept to send again ([dev.silver.burble.Kept]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Advanced(
    settings: Settings,
    keyboard: List<String>,
    notifications: Boolean,
    actions: HomeActions,
    onLanguages: () -> Unit,
    onBack: () -> Unit,
) {
    val set = actions.update
    val names = { tags: List<String> -> tags.joinToString(", ") { languageName(it) } }
    SubScreen(stringResource(R.string.advanced), onBack) {
        item { SectionHeader(stringResource(R.string.languages)) }
        item {
            Group(listOf(
                radioRow(stringResource(R.string.languages_keyboard), names(keyboard), settings.languagesFromKeyboard) {
                    set { it.copy(languagesFromKeyboard = true) }
                },
                radioRow(stringResource(R.string.languages_custom), names(settings.languages), !settings.languagesFromKeyboard) {
                    set { it.copy(languagesFromKeyboard = false) }
                    onLanguages()
                },
            ))
        }
        item { Spacer(Modifier.height(16.dp)) }
        item {
            Group(listOf(
                switchRow(Icons.Outlined.KeyboardHide, stringResource(R.string.hide_keyboard), stringResource(R.string.hide_keyboard_hint), settings.hideKeyboard) { on ->
                    set { it.copy(hideKeyboard = on) }
                },
                switchRow(Icons.Outlined.MusicOff, stringResource(R.string.pause_audio), stringResource(R.string.pause_audio_hint), settings.pauseAudio) { on ->
                    set { it.copy(pauseAudio = on) }
                },
                // Kept audio is reached only from a notification: on without them, the row says so.
                switchRow(Icons.Outlined.History, stringResource(R.string.keep_failed),
                    stringResource(if (settings.keepFailed && !notifications) R.string.keep_failed_notifications else R.string.keep_failed_hint),
                    settings.keepFailed) { on ->
                    set { it.copy(keepFailed = on) }
                    if (on && !notifications) actions.requestNotifications()
                },
            ))
        }
    }
}
