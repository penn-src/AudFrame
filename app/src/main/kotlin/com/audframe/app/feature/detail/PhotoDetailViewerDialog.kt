package com.audframe.app.feature.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.audframe.app.R
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus

/**
 * Full-screen high-resolution viewer with pinch-zoom / pan (`detectTransformGestures`) and a floating
 * bottom panel that toggles between the pristine original and the AI vision overlay (summary + OCR /
 * LaTeX + error diagnosis). This is a Modal surface, so it is the one sanctioned place for glass blur;
 * the implementation keeps a plain scrim to stay safe on API < 31 as well.
 */
@Composable
fun PhotoDetailViewerDialog(
    anchor: MediaAnchor,
    sessionId: String,
    photoFileStore: PhotoFileStore,
    analyzing: Boolean,
    onDismiss: () -> Unit,
    onPlayBefore: () -> Unit,
    onAnalyze: () -> Unit,
    onCopyOcr: (String) -> Unit,
) {
    BackHandler(onBack = onDismiss)
    var scale by remember(anchor.id) { mutableFloatStateOf(1f) }
    var offset by remember(anchor.id) { mutableStateOf(Offset.Zero) }
    var overlayVisible by remember(anchor.id) { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.96f))) {
            val relativePath = anchor.photoRelativePath
            if (relativePath != null) {
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(anchor.id) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                offset = if (scale > 1f) offset + pan else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncPhotoImage(
                        path = resolvePhotoPath(photoFileStore, sessionId, relativePath, thumbnail = false),
                        contentDescription = stringResource(R.string.capture_photo_thumbnail),
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                        maxLongEdgePx = 2_048,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    )
                }
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp),
            ) {
                Icon(Icons.Rounded.Close, stringResource(R.string.capture_close_camera), tint = Color.White)
            }

            ViewerBottomPanel(
                anchor = anchor,
                analyzing = analyzing,
                overlayVisible = overlayVisible,
                onPlayBefore = onPlayBefore,
                onAnalyze = onAnalyze,
                onCopyOcr = onCopyOcr,
                onOverlayChange = { value -> overlayVisible = value },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun ViewerBottomPanel(
    anchor: MediaAnchor,
    analyzing: Boolean,
    overlayVisible: Boolean,
    onPlayBefore: () -> Unit,
    onAnalyze: () -> Unit,
    onCopyOcr: (String) -> Unit,
    onOverlayChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SegmentedToggle(
                    options = listOf(
                        stringResource(R.string.detail_viewer_original) to false,
                        stringResource(R.string.detail_viewer_overlay) to true,
                    ),
                    selected = overlayVisible,
                    onSelect = onOverlayChange,
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onPlayBefore) {
                    Icon(Icons.Rounded.PlayArrow, stringResource(R.string.detail_viewer_play_before))
                }
                val visionText = visionCopyText(anchor)
                if (visionText.isNotBlank()) {
                    IconButton(onClick = { onCopyOcr(visionText) }) {
                        Icon(Icons.Rounded.ContentCopy, stringResource(R.string.detail_viewer_copy_ocr))
                    }
                }
            }
            if (overlayVisible) {
                val result = anchor.visionResult
                if (result == null) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.detail_viewer_no_vision),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (analyzing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else if (anchor.visionStatus != StepStatus.RUNNING) {
                            TextButton(onClick = onAnalyze) { Text(stringResource(R.string.detail_viewer_run_analysis)) }
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 8.dp).height(220.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ViewerSection(stringResource(R.string.detail_viewer_summary), result.summary)
                        ViewerSection("OCR / LaTeX", result.extractedMarkdown, monospace = true)
                        if (result.extractedTerms.isNotEmpty()) {
                            ViewerSection(stringResource(R.string.detail_viewer_terms), result.extractedTerms.joinToString("、"))
                        }
                        result.errorDiagnosis?.takeIf(String::isNotBlank)?.let {
                            ViewerSection(stringResource(R.string.detail_viewer_diagnosis), it)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedToggle(
    options: List<Pair<String, Boolean>>,
    selected: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.padding(3.dp)) {
            options.forEach { (label, value) ->
                val isSelected = value == selected
                Surface(
                    onClick = { onSelect(value) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    modifier = Modifier.padding(end = 2.dp),
                ) {
                    Text(
                        label,
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewerSection(title: String, body: String, monospace: Boolean = false) {
    if (body.isBlank()) return
    Column {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Text(
            body,
            style = if (monospace) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodySmall,
            maxLines = 12,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun visionCopyText(anchor: MediaAnchor): String {
    val result = anchor.visionResult ?: return ""
    return listOf(result.summary, result.extractedMarkdown, result.extractedTerms.joinToString(", "), result.errorDiagnosis.orEmpty())
        .filter(String::isNotBlank)
        .joinToString("\n\n")
}



