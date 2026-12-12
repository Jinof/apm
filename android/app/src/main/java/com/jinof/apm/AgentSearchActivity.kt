package com.jinof.apm

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal const val ACTION_OPEN_AGENT_SEARCH = "com.jinof.apm.OPEN_AGENT_SEARCH"

class AgentSearchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java)
            .setAction(ACTION_OPEN_AGENT_SEARCH)
            .putDockDestination(DockDestination.ALBUM)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentScreen(
    gallery: GalleryUiState,
    onSelectPhotos: () -> Unit,
    onAnnotateSelected: () -> Unit,
    onAnnotateAll: () -> Unit,
    onSettings: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                TopAppBar(
                    title = { Text("Agent", modifier = Modifier.testTag("agent_title")) },
                    actions = {
                        TextButton(onClick = onSettings, modifier = Modifier.testTag("agent_settings")) {
                            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("设置")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            }
        },
    ) { scaffoldPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("agent_content"),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = scaffoldPadding.calculateTopPadding() + 12.dp,
                bottom = scaffoldPadding.calculateBottomPadding() + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AnnotationActionButton(
                        "选择照片", ImageVector.vectorResource(R.drawable.ic_add_photo_alternate), onSelectPhotos,
                        enabled = !gallery.busy, modifier = Modifier.testTag("select_annotation_photos"),
                    )
                    AnnotationActionButton(
                        "标注所选 (${gallery.selectedCount})", ImageVector.vectorResource(R.drawable.ic_auto_awesome), onAnnotateSelected,
                        enabled = !gallery.busy && gallery.selectedCount > 0, modifier = Modifier.testTag("annotate_selected"),
                        colors = ButtonDefaults.buttonColors(),
                    )
                    AnnotationTaskCard(gallery.annotationTask, gallery.busy, onAnnotateAll)
                }
            }
            if (gallery.status.isNotEmpty()) item { StatusCard(gallery.status) }
        }
    }
}

@Composable
internal fun AnnotationActionButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = MaterialTheme.shapes.medium,
        colors = colors,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Absolute.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp).testTag("annotation_action_icon"))
            Text(label)
        }
    }
}

@Composable
private fun StatusCard(status: String) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("status_card").padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            status,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
