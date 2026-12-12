package com.jinof.apm

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val EXTRA_DOCK_DESTINATION = "apm_dock_destination"
private const val EXTRA_AGENT_SETTINGS = "apm_agent_settings"
private const val LEGACY_SETTINGS = "SETTINGS"
private const val PAGER_SNAP_POSITIONAL_THRESHOLD = 0.32f
private val PAGER_SETTLE_ANIMATION_SPEC = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 650f,
)
private class PagerNavigationState {
    var job: Job? = null
    var transition by mutableStateOf<DockTransition?>(null)
}

private data class DockTransition(val from: DockDestination, val to: DockDestination) {
    // Put the origin in the slot beside the target. The target keeps its natural
    // index, so restoring the normal order at rest never moves the visible page.
    val startPage = to.ordinal - (to.ordinal - from.ordinal).sign

    fun destinationAt(page: Int): DockDestination = when (page) {
        startPage -> from
        from.ordinal -> DockDestination.entries[startPage]
        else -> DockDestination.entries[page]
    }
}

private fun DockTransition?.selectedAt(page: Int) =
    if (this == null) DockDestination.entries[page] else if (page == to.ordinal) to else from

internal enum class DockDestination(val label: String, val description: String) {
    ALBUM("相册", "相册首页"),
    HEATMAP("热力图", "年度热力图"),
    AGENT("Agent", "Agent");

    val pageTag = "dock_page_swipe_${name.lowercase()}"
    val tag = "dock_${name.lowercase()}"
}

internal fun Context.openDockDestination(destination: DockDestination, showAgentSettings: Boolean = false) {
    startActivity(
        Intent(this, MainActivity::class.java)
            .putDockDestination(destination, showAgentSettings)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )
}

internal fun Intent.putDockDestination(destination: DockDestination, showAgentSettings: Boolean = false): Intent =
    putExtra(EXTRA_DOCK_DESTINATION, destination.name).putExtra(EXTRA_AGENT_SETTINGS, showAgentSettings)

internal fun Intent.showsAgentSettings(): Boolean =
    getBooleanExtra(EXTRA_AGENT_SETTINGS, false) || getStringExtra(EXTRA_DOCK_DESTINATION) == LEGACY_SETTINGS

internal fun Intent.dockDestination(): DockDestination {
    val name = getStringExtra(EXTRA_DOCK_DESTINATION)
    return if (name == LEGACY_SETTINGS) DockDestination.AGENT
        else DockDestination.entries.firstOrNull { it.name == name } ?: DockDestination.ALBUM
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppDockPager(
    requestedDestination: DockDestination,
    onExit: () -> Unit,
    onDestinationSettled: (DockDestination) -> Unit,
    pageContent: @Composable (DockDestination, (DockDestination) -> Unit) -> Unit,
) {
    val destinations = DockDestination.entries
    // Restore logical navigation from the Activity when the set of tabs changes.
    val pagerState = key(destinations.size) {
        rememberPagerState(initialPage = requestedDestination.ordinal, pageCount = { destinations.size })
    }
    val scope = rememberCoroutineScope()
    val navigationState = remember { PagerNavigationState() }
    val navigate: (DockDestination) -> Unit = remember(pagerState, scope, navigationState) {
        { destination ->
            navigationState.job?.cancel()
            val previous = navigationState.transition
            if (previous?.to != destination &&
                (destination.ordinal != pagerState.settledPage || pagerState.isScrollInProgress || previous != null)
            ) {
                navigationState.job = scope.launch {
                    if (previous == null && pagerState.isScrollInProgress) {
                        snapshotFlow { pagerState.isScrollInProgress }.first { !it }
                    }
                    navigationState.transition = DockTransition(previous.selectedAt(pagerState.currentPage), destination)
                }
            }
        }
    }
    val transition = navigationState.transition
    val selected = transition.selectedAt(pagerState.currentPage)

    // Start after composition has installed the endpoint keys in the pager.
    // A new tap cancels this effect and installs its own endpoint pair.
    LaunchedEffect(transition) {
        val move = transition ?: return@LaunchedEffect
        pagerState.scrollToPage(move.startPage)
        if (move.from != move.to) {
            pagerState.animateScrollToPage(move.to.ordinal, animationSpec = PAGER_SETTLE_ANIMATION_SPEC)
        }
        navigationState.transition = null
    }
    LaunchedEffect(requestedDestination) {
        if (requestedDestination.ordinal != pagerState.settledPage) navigate(requestedDestination)
    }
    val onSettled by rememberUpdatedState(onDestinationSettled)
    LaunchedEffect(pagerState) {
        snapshotFlow {
            if (navigationState.transition == null && !pagerState.isScrollInProgress) destinations[pagerState.settledPage]
            else null
        }.filterNotNull().collect { onSettled(it) }
    }
    BackHandler {
        if (selected == DockDestination.ALBUM && transition == null) {
            onExit()
        } else {
            navigate(DockDestination.ALBUM)
        }
    }

    Scaffold(
        modifier = Modifier.testTag("dock_pager_host"),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = { AppBottomDock(selected, navigate) },
    ) { padding ->
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = transition == null,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pagerState,
                pagerSnapDistance = PagerSnapDistance.atMost(1),
                snapAnimationSpec = PAGER_SETTLE_ANIMATION_SPEC,
                snapPositionalThreshold = PAGER_SNAP_POSITIONAL_THRESHOLD,
            ),
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding())
                .testTag("dock_horizontal_pager")
                .semantics {
                    contentDescription = "平滑横向分页，当前${selected.label}页面"
                },
            key = { page -> (transition?.destinationAt(page) ?: destinations[page]).name },
        ) { page ->
            val move = navigationState.transition
            val destination = move?.destinationAt(page) ?: destinations[page]
            val inViewport by remember(pagerState, page) {
                derivedStateOf { abs(pagerState.currentPage - page + pagerState.currentPageOffsetFraction) < 1f }
            }
            // Lazy pager can precompose a speculative slot. Only actual gesture
            // surfaces or the two requested endpoints may mount a page body.
            if (move != null && destination != move.from && destination != move.to) return@HorizontalPager
            if (move == null && !inViewport) return@HorizontalPager
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(destination.pageTag)
                    .semantics {
                        contentDescription = "${destination.label}页面，左右滑动平滑切换 Dock 页面"
                    },
            ) {
                pageContent(destination, navigate)
            }
        }
    }
}

@Composable
internal fun AppBottomDock(
    selected: DockDestination,
    onNavigate: (DockDestination) -> Unit,
) {
    val destinations = DockDestination.entries
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        modifier = Modifier
            .testTag("bottom_dock")
            .semantics {
                contentDescription = "固定底部 Dock：相册、热力图、Agent，左右滑动切换页面"
            },
    ) {
        destinations.forEach { destination ->
            NavigationBarItem(
                selected = destination == selected,
                onClick = { onNavigate(destination) },
                icon = {
                    Icon(
                        imageVector = when (destination) {
                            DockDestination.ALBUM -> ImageVector.vectorResource(R.drawable.ic_photo_library)
                            DockDestination.HEATMAP -> ImageVector.vectorResource(R.drawable.ic_grid_view)
                            DockDestination.AGENT -> ImageVector.vectorResource(R.drawable.ic_smart_toy)
                        },
                        contentDescription = destination.description,
                    )
                },
                label = { Text(destination.label) },
                modifier = Modifier
                    .testTag(destination.tag)
                    .semantics { contentDescription = destination.description },
            )
        }
    }
}
