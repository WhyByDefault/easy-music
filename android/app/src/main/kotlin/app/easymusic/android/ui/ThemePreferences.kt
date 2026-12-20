package app.easymusic.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.easymusic.android.R
import app.easymusic.android.security.writeAtomicBytes
import java.io.File
import java.io.IOException

enum class ThemePreference {
    SYSTEM, LIGHT, DARK;

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

/** 外观跟随当前安装保存，与服务器及账号无关。 */
class ThemePreferenceStore(rootDir: File) {
    private val file = File(rootDir, "theme_preference.txt")

    fun load(): ThemePreference = try {
        val saved = file.readText(Charsets.UTF_8).trim()
        ThemePreference.entries.firstOrNull { it.name == saved } ?: ThemePreference.SYSTEM
    } catch (_: IOException) {
        ThemePreference.SYSTEM
    }

    fun save(preference: ThemePreference): Boolean = try {
        writeAtomicBytes(file, preference.name.toByteArray(Charsets.UTF_8))
        true
    } catch (_: IOException) {
        false
    }
}

@Composable
internal fun ThemePreferenceSection(
    preference: ThemePreference,
    onPreferenceChange: (ThemePreference) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.theme_mode),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        Column(Modifier.selectableGroup()) {
            for (option in ThemePreference.entries) {
                val selected = option == preference
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton, onClick = { onPreferenceChange(option) }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Text(
                        text = stringResource(when (option) {
                            ThemePreference.SYSTEM -> R.string.theme_system
                            ThemePreference.LIGHT -> R.string.theme_light
                            ThemePreference.DARK -> R.string.theme_dark
                        }),
                        modifier = Modifier.padding(start = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
