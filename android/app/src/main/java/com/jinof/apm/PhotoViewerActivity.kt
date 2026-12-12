package com.jinof.apm

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private data class PhotoViewerUiState(
    val loading: Boolean = true,
    val photos: List<PhotoViewerItem> = emptyList(),
    val selectedIndex: Int = -1,
    val error: String? = null,
) {
    val selectedPhoto: PhotoViewerItem?
        get() = photos.getOrNull(selectedIndex)
}

class PhotoViewerActivity : ComponentActivity() {
    private var state by mutableStateOf(PhotoViewerUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableApmEdgeToEdge()
        fun requested(key: String) = savedInstanceState?.getString(key) ?: intent.getStringExtra(key).orEmpty()
        val id = requested(EXTRA_PHOTO_ID)
        val uri = requested(EXTRA_URI)
        setContent {
            LaunchedEffect(Unit) {
                state = withContext(Dispatchers.IO) {
                    runCatching {
                        val photos = ApmDatabase(applicationContext).use { it.viewerPhotos() }
                        val index = PhotoViewerNavigator.selectedIndex(photos, id, uri)
                        check(index >= 0) { "这张照片当前不可访问，请返回照片墙重新授权。" }
                        PhotoViewerUiState(loading = false, photos = photos, selectedIndex = index)
                    }.getOrElse { PhotoViewerUiState(loading = false, error = it.message ?: "无法读取照片。") }
                }
            }
            ApmTheme {
                PhotoViewerScreen(state, ::finish) { index ->
                    if (index in state.photos.indices) state = state.copy(selectedIndex = index)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        state.selectedPhoto?.let { photo ->
            outState.putString(EXTRA_PHOTO_ID, photo.photoId)
            outState.putString(EXTRA_URI, photo.uri)
        }
    }

    companion object {
        private const val EXTRA_PHOTO_ID = "photo_id"
        private const val EXTRA_URI = "uri"

        fun intent(context: Context, photoId: String, uri: String): Intent =
            Intent(context, PhotoViewerActivity::class.java)
                .putExtra(EXTRA_PHOTO_ID, photoId)
                .putExtra(EXTRA_URI, uri)
    }
}

@Composable
private fun PhotoViewerScreen(
    state: PhotoViewerUiState,
    onBack: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val photo = state.selectedPhoto
    // A native decode may still be finishing when the user changes photos.
    val decodeLock = remember { Mutex() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("photo_viewer"),
    ) {
        when {
            state.loading -> CircularProgressIndicator(
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.Center).testTag("photo_viewer_loading"),
            )
            photo != null -> key(photo.photoId, photo.uri) {
                ZoomableViewerImage(photo, decodeLock)
            }
            else -> ViewerError(
                message = state.error ?: "没有可查看的照片。",
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("photo_viewer_back")) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回照片墙",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = photo?.displayName ?: "照片查看器",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (photo != null) {
                    Text(
                        text = formatViewerCaptureDate(photo.dateTakenMillis),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
            }
            if (photo != null) {
                Text(
                    text = "${state.selectedIndex + 1} / ${state.photos.size}",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp).testTag("photo_viewer_position"),
                )
            }
        }

        if (photo != null) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
                shape = RectangleShape,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    IconButton(
                        onClick = { onSelect(PhotoViewerNavigator.previous(state.selectedIndex, state.photos.size)) },
                        enabled = state.selectedIndex > 0,
                        modifier = Modifier.testTag("photo_viewer_previous"),
                    ) {
                        Icon(
                            ImageVector.vectorResource(R.drawable.ic_chevron_left),
                            contentDescription = "上一张照片",
                            tint = if (state.selectedIndex > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    Text(
                        text = "双指缩放与拖动",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )
                    IconButton(
                        onClick = { onSelect(PhotoViewerNavigator.next(state.selectedIndex, state.photos.size)) },
                        enabled = state.selectedIndex < state.photos.lastIndex,
                        modifier = Modifier.testTag("photo_viewer_next"),
                    ) {
                        Icon(
                            ImageVector.vectorResource(R.drawable.ic_chevron_right),
                            contentDescription = "下一张照片",
                            tint = if (state.selectedIndex < state.photos.lastIndex) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            },
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableViewerImage(photo: PhotoViewerItem, decodeLock: Mutex) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val image by produceState<Result<Bitmap>?>(null, photo) {
        value = decodeLock.withLock {
            withContext(Dispatchers.IO) {
                runCatching { loadOriginalViewerBitmap(context.contentResolver, Uri.parse(photo.uri)) }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val result = image
        when {
            result == null -> CircularProgressIndicator(
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("photo_viewer_image_loading"),
            )
            result.isFailure -> ViewerError(
                message = "无法在 APM 内读取这张照片：${result.exceptionOrNull()?.message ?: "照片读取失败。"}",
                modifier = Modifier.testTag("photo_viewer_image_error"),
            )
            else -> ZoomableBitmap(photo, result.getOrThrow())
        }
    }
}

@Composable
private fun ZoomableBitmap(photo: PhotoViewerItem, bitmap: Bitmap) {
    var viewport by remember(photo.photoId) { mutableStateOf(IntSize.Zero) }
    var transform by remember(photo.photoId) { mutableStateOf(PhotoViewerTransform()) }
    val transformableState = rememberTransformableState { zoomChange, panChange, _ ->
        transform = PhotoViewerTransformPolicy.update(
            current = transform,
            zoomChange = zoomChange,
            panX = panChange.x,
            panY = panChange.y,
            viewportWidth = viewport.width.toFloat(),
            viewportHeight = viewport.height.toFloat(),
            imageWidth = bitmap.width.toFloat(),
            imageHeight = bitmap.height.toFloat(),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewport = it },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = photo.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = transform.scale
                    scaleY = transform.scale
                    translationX = transform.offsetX
                    translationY = transform.offsetY
                }
                .transformable(transformableState)
                .testTag("photo_viewer_image"),
        )
        val zoomed by remember { derivedStateOf { transform.scale > PhotoViewerTransformPolicy.MIN_SCALE } }
        if (zoomed) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 16.dp),
            ) {
                IconButton(
                    onClick = { transform = PhotoViewerTransform() },
                    modifier = Modifier.testTag("photo_viewer_reset_zoom"),
                ) {
                    Icon(
                        ImageVector.vectorResource(R.drawable.ic_center_focus_strong),
                        contentDescription = "适合屏幕",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewerError(message: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            ImageVector.vectorResource(R.drawable.ic_photo_library),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

internal fun loadOriginalViewerBitmap(
    resolver: ContentResolver,
    uri: Uri,
): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, _, _ ->
    decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
    decoder.setOnPartialImageListener {
        false
    }
}

private val viewerDateFormat = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", Locale.CHINA)

private fun formatViewerCaptureDate(value: Long?) =
    value?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(viewerDateFormat) } ?: "拍摄时间未记录"
