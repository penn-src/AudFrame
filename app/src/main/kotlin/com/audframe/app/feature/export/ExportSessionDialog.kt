package com.audframe.app.feature.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.audframe.app.R

@Composable
internal fun ExportSessionDialog(
    includeTranscript: Boolean,
    isExporting: Boolean,
    isPicking: Boolean,
    onIncludeTranscriptChange: (Boolean) -> Unit,
    onPickDirectory: () -> Unit,
    onShareZip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val enabled = !isExporting && !isPicking
    AlertDialog(
        onDismissRequest = { if (enabled) onDismiss() },
        title = { Text(stringResource(R.string.detail_export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = includeTranscript,
                        enabled = enabled,
                        role = Role.Checkbox,
                        onValueChange = onIncludeTranscriptChange,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = includeTranscript, enabled = enabled, onCheckedChange = null)
                    Text(stringResource(R.string.detail_export_include_transcript))
                }
                if (isExporting) {
                    Text(stringResource(R.string.detail_export_in_progress))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Button(onClick = onPickDirectory, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.detail_export_directory))
                }
                OutlinedButton(onClick = onShareZip, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.detail_export_zip))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = enabled) { Text(stringResource(R.string.capture_cancel)) }
        },
    )
}
