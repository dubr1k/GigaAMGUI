package dev.dubr1k.gigaam.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.models.ModelStorage
import java.io.File

@Composable
internal fun ModelLocation(enabled: Boolean, select: (File) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    TextButton(onClick = { visible = true }, enabled = enabled) {
        Text(stringResource(R.string.model_folder))
    }
    if (!visible || !enabled) return
    val context = LocalContext.current
    val storage = remember { ModelStorage(context) }
    val current = remember { storage.selected() }
    val directories = remember { storage.locations() }
    var selected by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = { visible = false },
        title = { Text(stringResource(R.string.model_folder_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.model_folder_hint))
                directories.forEach { directory ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected == directory, role = Role.RadioButton) {
                            selected = directory
                        }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected == directory, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            val label = if (directory == storage.internalDir) R.string.model_internal else R.string.model_external
                            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
                            Text(directory.absolutePath, style = MaterialTheme.typography.bodySmall)
                            val available = remember(directory) { directory.parentFile?.usableSpace ?: 0L }
                            Text(stringResource(R.string.model_free, Formatter.formatFileSize(context, available)),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { visible = false; select(selected) }, enabled = selected != current) {
                Text(stringResource(R.string.model_apply))
            }
        },
        dismissButton = { TextButton(onClick = { visible = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}
