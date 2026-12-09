package com.junkfood.seal.ui.page.downloadv2

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SignalCellularConnectedNoInternet4Bar
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.junkfood.seal.R
import com.junkfood.seal.download.DownloaderV2
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.Task.CancelReason
import com.junkfood.seal.download.Task.DownloadState.Canceled
import com.junkfood.seal.download.Task.DownloadState.Completed
import com.junkfood.seal.download.Task.DownloadState.Error
import com.junkfood.seal.download.Task.DownloadState.FetchingInfo
import com.junkfood.seal.download.Task.DownloadState.Idle
import com.junkfood.seal.download.Task.DownloadState.ReadyWithInfo
import com.junkfood.seal.download.Task.DownloadState.Running
import com.junkfood.seal.download.Task.TypeInfo
import com.junkfood.seal.ui.common.HapticFeedback.slightHapticFeedback
import com.junkfood.seal.ui.common.LocalDarkTheme
import com.junkfood.seal.ui.common.LocalFixedColorRoles
import com.junkfood.seal.ui.common.LocalWindowWidthState
import com.junkfood.seal.ui.component.SealModalBottomSheet
import com.junkfood.seal.ui.component.SealSearchBar
import com.junkfood.seal.ui.component.SelectionGroupDefaults
import com.junkfood.seal.ui.component.SelectionGroupItem
import com.junkfood.seal.ui.component.SelectionGroupRow
import com.junkfood.seal.ui.page.download.MeteredNetworkDialog
import com.junkfood.seal.ui.page.download.NotificationPermissionDialog
import com.junkfood.seal.ui.page.downloadv2.configure.Config
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialog
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel.Action
import com.junkfood.seal.ui.page.downloadv2.configure.FormatPage
import com.junkfood.seal.ui.page.downloadv2.configure.PlaylistSelectionPage
import com.junkfood.seal.ui.page.downloadv2.configure.PreferencesMock
import com.junkfood.seal.ui.svg.DynamicColorImageVectors
import com.junkfood.seal.ui.svg.drawablevectors.download
import com.junkfood.seal.ui.theme.SealTheme
import com.junkfood.seal.util.CELLULAR_DOWNLOAD
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.NOTIFICATION
import com.junkfood.seal.util.PreferenceUtil
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.PreferenceUtil.updateBoolean
import com.junkfood.seal.util.getErrorReport
import com.junkfood.seal.util.makeToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private const val TAG = "DownloadPageV2"

enum class Filter {
    All,
    Downloading,
    Canceled,
    Finished;

    @Composable
    @ReadOnlyComposable
    fun label(): String =
        when (this) {
            All -> stringResource(R.string.all)
            Downloading -> stringResource(R.string.status_downloading)
            Canceled -> stringResource(R.string.status_canceled)
            Finished -> stringResource(R.string.status_completed)
        }

    fun predict(entry: Pair<Task, Task.State>): Boolean {
        if (this == All) return true
        val state = entry.second.downloadState
        return when (this) {
            Downloading -> {
                when (state) {
                    is FetchingInfo,
                    Idle,
                    ReadyWithInfo,
                    is Running -> true
                    else -> false
                }
            }
            Canceled -> {
                state is Error || state is Task.DownloadState.Canceled
            }
            Finished -> {
                state is Completed
            }
            else -> {
                true
            }
        }
    }
}

enum class QueueSortMode {
    Status,
    Newest,
    Oldest,
    Title,
}

private data class PlaylistQueueSummary(
    val playlistUrl: String,
    val title: String,
    val totalInQueue: Int,
    val completedCount: Int,
    val activeCount: Int,
    val pausedCount: Int,
    val errorTasks: List<Task>,
    val retryableTasks: List<Task>,
)

sealed interface UiAction {
    data class OpenFile(val filePath: String?) : UiAction

    data class ShareFile(val filePath: String?) : UiAction

    data class OpenThumbnailURL(val url: String) : UiAction

    data object CopyVideoURL : UiAction

    data class OpenVideoURL(val url: String) : UiAction

    data object Pause : UiAction

    data object Cancel : UiAction

    data object Delete : UiAction

    data object Resume : UiAction

    data object ShowLogs : UiAction

    data class CopyErrorReport(val throwable: Throwable) : UiAction
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadPageV2(
    modifier: Modifier = Modifier,
    onMenuOpen: (() -> Unit) = {},
    onNavigateToLogs: ((String) -> Unit) = {},
    dialogViewModel: DownloadDialogViewModel,
    downloader: DownloaderV2 = koinInject(),
) {
    val view = LocalView.current
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current

    var showMeteredNetworkDialog by remember { mutableStateOf(false) }
    var showNotificationPermissionDialog by remember { mutableStateOf(false) }
    var askedNotificationThisSession by rememberSaveable { mutableStateOf(false) }
    var pendingDownloadAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val notificationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                NOTIFICATION.updateBoolean(false)
            }
            pendingDownloadAction?.invoke()
            pendingDownloadAction = null
        }

    fun checkPermissionsAndRun(afterChecks: () -> Unit) {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                NOTIFICATION.getBoolean() &&
                !askedNotificationThisSession &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotificationThisSession = true
            pendingDownloadAction = afterChecks
            showNotificationPermissionDialog = true
            return
        }
        if (!PreferenceUtil.isNetworkAvailableForDownload()) {
            pendingDownloadAction = afterChecks
            showMeteredNetworkDialog = true
            return
        }
        afterChecks()
    }

    var preferences by remember {
        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
    }
    var dialogConfig by remember { mutableStateOf(Config()) }

    DownloadPageImplV2(
        modifier = modifier,
        taskDownloadStateMap = downloader.getTaskStateMap(),
        downloadCallback = {
            view.slightHapticFeedback()
            checkPermissionsAndRun { dialogViewModel.postAction(Action.ShowSheet()) }
        },
        onMenuOpen = onMenuOpen,
        onCancelAll = {
            val count = downloader.cancelAll()
            if (count > 0) context.makeToast(context.getString(R.string.canceled_count, count))
        },
        onPauseAll = {
            val count = downloader.pauseAll()
            if (count > 0) context.makeToast(context.getString(R.string.paused_count, count))
        },
        onResumeAllPaused = {
            checkPermissionsAndRun {
                val count = downloader.resumeAllPaused()
                if (count > 0) context.makeToast(context.getString(R.string.resumed_count, count))
            }
        },
        onResumeAll = {
            checkPermissionsAndRun {
                val count = downloader.resumeAllRetryable()
                if (count > 0) context.makeToast(context.getString(R.string.resumed_count, count))
            }
        },
        onClearCompleted = { downloader.clearCompleted() },
        onClearFailed = { downloader.clearCanceledAndError() },
        onDownloadRemainingPlaylist = { playlistUrl ->
            checkPermissionsAndRun {
                dialogViewModel.postAction(
                    Action.DownloadRemainingPlaylist(
                        playlistUrl = playlistUrl,
                        preferences = DownloadUtil.DownloadPreferences.createFromPreferences(),
                        context = context,
                    )
                )
            }
        },
        onPausePlaylist = { playlistUrl ->
            val count = downloader.pausePlaylist(playlistUrl)
            if (count > 0) context.makeToast(context.getString(R.string.paused_count, count))
        },
        onResumePlaylist = { playlistUrl ->
            checkPermissionsAndRun {
                val count = downloader.resumePlaylist(playlistUrl)
                if (count > 0) context.makeToast(context.getString(R.string.resumed_count, count))
            }
        },
        onRetryTasks = { tasks -> checkPermissionsAndRun { tasks.forEach(downloader::restart) } },
        onResumeMeteredClick = {
            pendingDownloadAction = { downloader.resumeNetworkPaused() }
            showMeteredNetworkDialog = true
        },
    ) { task, action ->
        view.slightHapticFeedback()
        when (action) {
            UiAction.Pause -> downloader.pauseTask(task)
            UiAction.Cancel -> downloader.cancel(task)
            UiAction.Delete -> downloader.remove(task)
            UiAction.Resume -> {
                val ds = downloader.getTaskStateMap()[task]?.downloadState
                if (
                    ds is Canceled &&
                        ds.reason == CancelReason.Network &&
                        !PreferenceUtil.isNetworkAvailableForDownload()
                ) {
                    pendingDownloadAction = { downloader.restart(task) }
                    showMeteredNetworkDialog = true
                } else {
                    downloader.restart(task)
                }
            }
            UiAction.ShowLogs -> onNavigateToLogs(task.id)
            is UiAction.CopyErrorReport -> {
                clipboardManager.setText(
                    AnnotatedString(getErrorReport(action.throwable, task.url))
                )
                context.makeToast(R.string.error_copied)
            }
            UiAction.CopyVideoURL -> {
                clipboardManager.setText(AnnotatedString(task.url))
                context.makeToast(R.string.link_copied)
            }
            is UiAction.OpenFile -> {
                action.filePath?.let {
                    FileUtil.openFile(path = it) { context.makeToast(R.string.file_unavailable) }
                }
            }
            is UiAction.OpenThumbnailURL -> {
                uriHandler.openUri(action.url)
            }
            is UiAction.OpenVideoURL -> {
                uriHandler.openUri(action.url)
            }
            is UiAction.ShareFile -> {
                val shareTitle = context.getString(R.string.share)
                FileUtil.createIntentForSharingFile(action.filePath)?.let {
                    context.startActivity(Intent.createChooser(it, shareTitle))
                }
            }
        }
    }

    val sheetValue by dialogViewModel.sheetValueFlow.collectAsStateWithLifecycle()
    val state by dialogViewModel.sheetStateFlow.collectAsStateWithLifecycle()

    val selectionState = dialogViewModel.selectionStateFlow.collectAsStateWithLifecycle().value

    var showDialog by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(sheetValue) {
        if (sheetValue == DownloadDialogViewModel.SheetValue.Expanded) {
            preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
            dialogConfig = Config()
            showDialog = true
        } else {
            launch { sheetState.hide() }.invokeOnCompletion { showDialog = false }
        }
    }

    if (showDialog) {
        DownloadDialog(
            state = state,
            sheetState = sheetState,
            config = dialogConfig,
            preferences = preferences,
            onPreferencesUpdate = { preferences = it },
            onActionPost = { dialogViewModel.postAction(it) },
        )
    }
    when (selectionState) {
        is DownloadDialogViewModel.SelectionState.FormatSelection ->
            FormatPage(
                state = selectionState,
                onDismissRequest = { dialogViewModel.postAction(Action.Reset) },
            )

        is DownloadDialogViewModel.SelectionState.PlaylistSelection -> {
            PlaylistSelectionPage(
                state = selectionState,
                onDismissRequest = { dialogViewModel.postAction(Action.Reset) },
            )
        }

        DownloadDialogViewModel.SelectionState.Idle -> {}
    }

    if (showNotificationPermissionDialog) {
        NotificationPermissionDialog(
            onDismissRequest = {
                showNotificationPermissionDialog = false
                NOTIFICATION.updateBoolean(false)
                pendingDownloadAction?.invoke()
                pendingDownloadAction = null
            },
            onPermissionGranted = {
                showNotificationPermissionDialog = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    pendingDownloadAction?.invoke()
                    pendingDownloadAction = null
                }
            },
        )
    }

    if (showMeteredNetworkDialog) {
        MeteredNetworkDialog(
            onDismissRequest = {
                showMeteredNetworkDialog = false
                pendingDownloadAction = null
            },
            onAllowOnceConfirm = {
                downloader.setAllowMeteredOnce(true)
                showMeteredNetworkDialog = false
                pendingDownloadAction?.invoke()
                pendingDownloadAction = null
            },
            onAllowAlwaysConfirm = {
                CELLULAR_DOWNLOAD.updateBoolean(true)
                downloader.resumeNetworkPaused()
                showMeteredNetworkDialog = false
                pendingDownloadAction?.invoke()
                pendingDownloadAction = null
            },
        )
    }
}

@Composable
private operator fun PaddingValues.plus(other: PaddingValues): PaddingValues {
    val layoutDirection = LocalLayoutDirection.current
    return PaddingValues(
        top = calculateTopPadding() + other.calculateTopPadding(),
        bottom = calculateBottomPadding() + other.calculateBottomPadding(),
        start =
            calculateStartPadding(layoutDirection) + other.calculateStartPadding(layoutDirection),
        end = calculateEndPadding(layoutDirection) + other.calculateEndPadding(layoutDirection),
    )
}

private const val HeaderSpacingDp = 28

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadPageImplV2(
    modifier: Modifier = Modifier,
    taskDownloadStateMap: SnapshotStateMap<Task, Task.State>,
    downloadCallback: () -> Unit = {},
    onMenuOpen: (() -> Unit) = {},
    onCancelAll: () -> Unit = {},
    onPauseAll: () -> Unit = {},
    onResumeAllPaused: () -> Unit = {},
    onResumeAll: () -> Unit = {},
    onClearCompleted: () -> Unit = {},
    onClearFailed: () -> Unit = {},
    onDownloadRemainingPlaylist: (String) -> Unit = {},
    onPausePlaylist: (String) -> Unit = {},
    onResumePlaylist: (String) -> Unit = {},
    onRetryTasks: (List<Task>) -> Unit = {},
    onResumeMeteredClick: () -> Unit = {},
    onActionPost: (Task, UiAction) -> Unit,
) {
    var activeFilter by remember { mutableStateOf(Filter.All) }
    var sortMode by rememberSaveable { mutableStateOf(QueueSortMode.Status) }
    var showSearchBar by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val filteredList by
        remember(activeFilter, sortMode, searchQuery) {
            derivedStateOf {
                val query = searchQuery.trim().lowercase()
                val base =
                    taskDownloadStateMap.entries
                        .asSequence()
                        .filter { activeFilter.predict(it.toPair()) }
                        .filter { (task, state) ->
                            query.isEmpty() ||
                                state.viewState.title.lowercase().contains(query) ||
                                state.viewState.uploader.lowercase().contains(query) ||
                                state.viewState.playlistTitle.lowercase().contains(query) ||
                                task.url.lowercase().contains(query)
                        }
                        .map { it.toPair() }
                val comparator: Comparator<Pair<Task, Task.State>> =
                    when (sortMode) {
                        QueueSortMode.Status -> compareBy { it.second.downloadState }
                        QueueSortMode.Newest -> compareByDescending { it.first.timeCreated }
                        QueueSortMode.Oldest -> compareBy { it.first.timeCreated }
                        QueueSortMode.Title -> compareBy { it.second.viewState.title.lowercase() }
                    }
                base.sortedWith(comparator).toList()
            }
        }

    val playlistGroups =
        remember(taskDownloadStateMap.toMap()) {
            taskDownloadStateMap.entries
                .filter { it.key.type is TypeInfo.Playlist }
                .groupBy { (task, state) -> state.viewState.playlistUrl.ifBlank { task.url } }
                .map { (playlistUrl, items) ->
                    val title =
                        items.firstNotNullOfOrNull { (task, state) ->
                            state.viewState.playlistTitle
                                .ifBlank {
                                    (task.type as? TypeInfo.Playlist)?.playlistTitle.orEmpty()
                                }
                                .takeIf { it.isNotBlank() }
                        } ?: playlistUrl
                    val completedCount = items.count { it.value.downloadState is Completed }
                    val activeCount =
                        items.count {
                            val ds = it.value.downloadState
                            ds is Running || ds is FetchingInfo || ds is Idle || ds is ReadyWithInfo
                        }
                    val pausedCount =
                        items.count {
                            val ds = it.value.downloadState
                            ds is Canceled && ds.reason != CancelReason.Update
                        }
                    val errorTasks = items.filter { it.value.downloadState is Error }.map { it.key }
                    val retryableTasks =
                        items
                            .filter { it.value.downloadState is Task.DownloadState.Restartable }
                            .map { it.key }
                    PlaylistQueueSummary(
                        playlistUrl = playlistUrl,
                        title = title,
                        totalInQueue = items.size,
                        completedCount = completedCount,
                        activeCount = activeCount,
                        pausedCount = pausedCount,
                        errorTasks = errorTasks,
                        retryableTasks = retryableTasks,
                    )
                }
        }

    val pausedOnMeteredCount =
        taskDownloadStateMap.values.count {
            val ds = it.downloadState
            ds is Canceled && ds.reason == CancelReason.Network
        }

    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var selectedTask by remember { mutableStateOf<Task?>(null) }
    val view = LocalView.current

    fun showActionSheet(task: Task) {
        view.slightHapticFeedback()
        scope.launch {
            selectedTask = task
            delay(50)
            sheetState.show()
        }
    }

    LaunchedEffect(selectedTask, taskDownloadStateMap.size) {
        if (selectedTask != null && !taskDownloadStateMap.contains(selectedTask)) {
            selectedTask = null
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize().statusBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surface,
        floatingActionButton = { FABs(modifier = Modifier, downloadCallback = downloadCallback) },
    ) { windowInsetsPadding ->
        val lazyListState = rememberLazyGridState()
        val windowWidthSizeClass = LocalWindowWidthState.current
        val spacerHeight =
            with(LocalDensity.current) {
                if (windowWidthSizeClass != WindowWidthSizeClass.Compact) 0f
                else HeaderSpacingDp.dp.toPx()
            }
        var headerOffset by remember { mutableFloatStateOf(spacerHeight) }
        var isGridView by rememberSaveable { mutableStateOf(true) }

        Column(
            modifier =
                Modifier.fillMaxSize()
                    .then(
                        if (windowWidthSizeClass != WindowWidthSizeClass.Compact) Modifier
                        else
                            Modifier.nestedScroll(
                                connection =
                                    TopBarNestedScrollConnection(
                                        maxOffset = spacerHeight,
                                        flingAnimationSpec = rememberSplineBasedDecay(),
                                        offset = { headerOffset },
                                        onOffsetUpdate = { headerOffset = it },
                                    )
                            )
                    )
        ) {
            CompositionLocalProvider(LocalOverscrollFactory provides null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(with(LocalDensity.current) { headerOffset.toDp() }))
                    Header(
                        onMenuOpen = onMenuOpen,
                        showSearch = showSearchBar,
                        onToggleSearch = {
                            showSearchBar = !showSearchBar
                            if (!showSearchBar) searchQuery = ""
                        },
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    SelectionGroupRow(
                        modifier =
                            Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp)
                    ) {
                        Filter.entries.forEach { filter ->
                            SelectionGroupItem(
                                colors =
                                    SelectionGroupDefaults.colors(
                                        activeContainerColor =
                                            LocalFixedColorRoles.current.tertiaryFixed,
                                        activeContentColor =
                                            LocalFixedColorRoles.current.onTertiaryFixed,
                                    ),
                                selected = activeFilter == filter,
                                onClick = {
                                    if (activeFilter == filter) {
                                        scope.launch { lazyListState.animateScrollToItem(0) }
                                        scope.launch {
                                            val initialValue = headerOffset
                                            AnimationState(initialValue = initialValue).animateTo(
                                                spacerHeight
                                            ) {
                                                headerOffset = value
                                            }
                                        }
                                    } else {
                                        activeFilter = filter
                                    }
                                },
                            ) {
                                Text(filter.label())
                            }
                        }
                    }
                    AnimatedVisibility(visible = showSearchBar) {
                        SealSearchBar(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                            text = searchQuery,
                            placeholderText = stringResource(R.string.search_queue_hint),
                            onValueChange = { searchQuery = it },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (headerOffset <= 0.1f && spacerHeight > 0f) {
                        HorizontalDivider(thickness = Dp.Hairline)
                    }
                }

                LazyVerticalGrid(
                    modifier = Modifier,
                    state = lazyListState,
                    columns = GridCells.Adaptive(240.dp),
                    contentPadding =
                        windowInsetsPadding +
                            PaddingValues(start = 20.dp, end = 20.dp, bottom = 80.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    if (pausedOnMeteredCount > 0 && !CELLULAR_DOWNLOAD.getBoolean()) {
                        item(key = "metered_banner", span = { GridItemSpan(maxLineSpan) }) {
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Row(
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector =
                                            Icons.Outlined.SignalCellularConnectedNoInternet4Bar,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                                        text =
                                            stringResource(
                                                R.string.paused_metered_network_banner,
                                                pausedOnMeteredCount,
                                            ),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    TextButton(onClick = onResumeMeteredClick) {
                                        Text(stringResource(R.string.resume))
                                    }
                                }
                            }
                        }
                    }

                    if (playlistGroups.isNotEmpty()) {
                        items(
                            items = playlistGroups,
                            key = { "playlist_summary_${it.playlistUrl}" },
                            span = { GridItemSpan(maxLineSpan) },
                        ) { summary ->
                            PlaylistQueueSummaryBanner(
                                summary = summary,
                                onPause = { onPausePlaylist(summary.playlistUrl) },
                                onResume = { onResumePlaylist(summary.playlistUrl) },
                                onDownloadRemaining = {
                                    onDownloadRemainingPlaylist(summary.playlistUrl)
                                },
                                onRetryFailed = { onRetryTasks(summary.errorTasks) },
                            )
                        }
                    }

                    if (filteredList.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val videoCount =
                                filteredList.count {
                                    !it.second.viewState.videoFormats.isNullOrEmpty()
                                }
                            val hasActive =
                                taskDownloadStateMap.values.any {
                                    val ds = it.downloadState
                                    ds is Running ||
                                        ds is FetchingInfo ||
                                        ds is Idle ||
                                        ds is ReadyWithInfo
                                }
                            val hasPaused =
                                taskDownloadStateMap.values.any {
                                    val ds = it.downloadState
                                    ds is Canceled &&
                                        (ds.reason == CancelReason.Paused ||
                                            ds.reason == CancelReason.Network)
                                }
                            val hasRetryable =
                                taskDownloadStateMap.values.any {
                                    it.downloadState is Task.DownloadState.Restartable
                                }
                            val hasCompleted =
                                taskDownloadStateMap.values.any { it.downloadState is Completed }
                            val hasFailedOrCanceled =
                                taskDownloadStateMap.values.any {
                                    it.downloadState is Error || it.downloadState is Canceled
                                }
                            SubHeader(
                                modifier = Modifier,
                                videoCount = videoCount,
                                audioCount = filteredList.size - videoCount,
                                isGridView = isGridView,
                                sortMode = sortMode,
                                hasActive = hasActive,
                                hasPaused = hasPaused,
                                hasRetryable = hasRetryable,
                                hasCompleted = hasCompleted,
                                hasFailedOrCanceled = hasFailedOrCanceled,
                                onToggleView = { isGridView = !isGridView },
                                onPauseAll = onPauseAll,
                                onResumeAllPaused = onResumeAllPaused,
                                onCancelAll = onCancelAll,
                                onResumeAll = onResumeAll,
                                onClearCompleted = onClearCompleted,
                                onClearFailed = onClearFailed,
                                onSortModeChange = { sortMode = it },
                            )
                        }
                    }

                    if (isGridView) {
                        items(items = filteredList, key = { (task, _) -> task.id }) { (task, state)
                            ->
                            with(state.viewState) {
                                VideoCardV2(
                                    modifier = Modifier.padding(bottom = 20.dp),
                                    viewState = this,
                                    actionButton = {
                                        ActionButton(
                                            modifier = Modifier,
                                            downloadState = state.downloadState,
                                        ) {
                                            onActionPost(task, it)
                                        }
                                    },
                                    stateIndicator = {
                                        CardStateIndicator(
                                            modifier = Modifier,
                                            downloadState = state.downloadState,
                                        )
                                    },
                                    onButtonClick = { showActionSheet(task) },
                                )
                            }
                        }
                    } else {
                        items(
                            items = filteredList,
                            key = { (task, _) -> task.id },
                            span = { GridItemSpan(maxLineSpan) },
                        ) { (task, state) ->
                            VideoListItem(
                                modifier = Modifier.padding(bottom = 16.dp),
                                viewState = state.viewState,
                                stateIndicator = {
                                    ListItemStateText(
                                        modifier = Modifier.padding(top = 3.dp),
                                        downloadState = state.downloadState,
                                    )
                                },
                                actionButton = {
                                    ListItemActionButton(downloadState = state.downloadState) {
                                        onActionPost(task, it)
                                    }
                                },
                                onButtonClick = { showActionSheet(task) },
                            )
                        }
                    }
                }
            }
        }
        if (filteredList.isEmpty() && playlistGroups.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize()) {
                DownloadQueuePlaceholder(
                    modifier =
                        Modifier.fillMaxHeight(0.4f).widthIn(max = 360.dp).align(Alignment.Center)
                )
            }
        }
    }
    if (selectedTask != null) {
        val task = selectedTask!!
        val (downloadState, _, viewState) = taskDownloadStateMap[task] ?: return
        SealModalBottomSheet(
            sheetState = sheetState,
            contentPadding = PaddingValues(),
            onDismissRequest = {
                scope.launch { sheetState.hide() }.invokeOnCompletion { selectedTask = null }
            },
        ) {
            SheetContent(
                task = task,
                downloadState = downloadState,
                viewState = viewState,
                onDismissRequest = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion { selectedTask = null }
                },
                onActionPost = onActionPost,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistQueueSummaryBanner(
    summary: PlaylistQueueSummary,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDownloadRemaining: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    val progress =
        if (summary.totalInQueue > 0) summary.completedCount.toFloat() / summary.totalInQueue
        else 0f
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = summary.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (summary.activeCount == 0 && summary.pausedCount > 0) {
                    Text(
                        text = stringResource(R.string.playlist_paused_count, summary.pausedCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "${summary.completedCount}/${summary.totalInQueue}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                if (summary.activeCount > 0) {
                    TextButton(onClick = onPause) {
                        Icon(
                            imageVector = Icons.Rounded.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(text = stringResource(R.string.pause))
                    }
                } else if (summary.pausedCount > 0) {
                    TextButton(onClick = onResume) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(text = stringResource(R.string.resume))
                    }
                }
                if (summary.errorTasks.isNotEmpty()) {
                    TextButton(onClick = onRetryFailed) {
                        Text(
                            text =
                                stringResource(
                                    R.string.retry_interrupted_count,
                                    summary.errorTasks.size,
                                )
                        )
                    }
                }
                TextButton(onClick = onDownloadRemaining) {
                    Text(text = stringResource(R.string.download_remaining_playlist))
                }
            }
        }
    }
}

@Composable
fun Header(
    modifier: Modifier = Modifier,
    showSearch: Boolean = false,
    onToggleSearch: () -> Unit = {},
    onMenuOpen: () -> Unit = {},
) {
    val windowWidthSizeClass = LocalWindowWidthState.current
    when (windowWidthSizeClass) {
        WindowWidthSizeClass.Expanded -> {
            HeaderExpanded(
                modifier = modifier,
                showSearch = showSearch,
                onToggleSearch = onToggleSearch,
            )
        }
        else -> {
            HeaderCompact(
                modifier = modifier,
                showSearch = showSearch,
                onToggleSearch = onToggleSearch,
                onMenuOpen = onMenuOpen,
            )
        }
    }
}

@Composable
private fun HeaderCompact(
    modifier: Modifier = Modifier,
    showSearch: Boolean,
    onToggleSearch: () -> Unit,
    onMenuOpen: () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().height(64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenuOpen) {
            Icon(
                imageVector = Icons.Outlined.Menu,
                contentDescription = stringResource(R.string.show_navigation_drawer),
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.download_queue),
            style =
                MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                ),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onToggleSearch) {
            Icon(
                imageVector = if (showSearch) Icons.Outlined.Close else Icons.Outlined.Search,
                contentDescription = stringResource(R.string.search),
            )
        }
    }
}

@Composable
private fun HeaderExpanded(
    modifier: Modifier = Modifier,
    showSearch: Boolean,
    onToggleSearch: () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().height(64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.download_queue),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onToggleSearch) {
            Icon(
                imageVector = if (showSearch) Icons.Outlined.Close else Icons.Outlined.Search,
                contentDescription = stringResource(R.string.search),
            )
        }
    }
    Spacer(Modifier.height(4.dp))
}

@Composable
fun FABs(modifier: Modifier = Modifier, downloadCallback: () -> Unit = {}) {
    val expanded = LocalWindowWidthState.current != WindowWidthSizeClass.Compact
    Column(modifier = modifier.padding(6.dp), horizontalAlignment = Alignment.End) {
        FloatingActionButton(
            onClick = downloadCallback,
            content = {
                if (expanded) {
                    Row(
                        modifier = Modifier.widthIn(min = 80.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.FileDownload, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.download))
                    }
                } else {
                    Icon(
                        Icons.Outlined.FileDownload,
                        contentDescription = stringResource(R.string.download),
                    )
                }
            },
            modifier = Modifier.padding(vertical = 12.dp),
        )
    }
}

@Composable
@Preview
private fun DownloadQueuePlaceholder(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier = modifier) {
        ConstraintLayout {
            val (image, text) = createRefs()
            val showImage =
                with(LocalDensity.current) {
                    this@BoxWithConstraints.constraints.maxHeight >= 240.dp.toPx()
                }
            if (showImage) {
                Image(
                    painter = rememberVectorPainter(image = DynamicColorImageVectors.download()),
                    contentDescription = null,
                    modifier =
                        Modifier.fillMaxHeight(0.5f).widthIn(max = 240.dp).constrainAs(image) {
                            top.linkTo(parent.top)
                            bottom.linkTo(parent.bottom)
                            start.linkTo(parent.start)
                            end.linkTo(parent.end)
                        },
                )
            } else {
                Spacer(Modifier.height(72.dp).constrainAs(image) { top.linkTo(parent.top) })
            }
            Column(
                modifier = Modifier.constrainAs(text) { top.linkTo(image.bottom, margin = 36.dp) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.you_ll_find_your_downloads_here),
                    modifier = Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.download_hint),
                    modifier = Modifier.padding(top = 4.dp).padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun SubHeader(
    modifier: Modifier = Modifier,
    containerColor: Color =
        MaterialTheme.colorScheme.run {
            if (LocalDarkTheme.current.isDarkTheme()) surfaceContainer else surfaceContainerLowest
        },
    videoCount: Int = 0,
    audioCount: Int = 0,
    isGridView: Boolean = true,
    sortMode: QueueSortMode = QueueSortMode.Status,
    hasActive: Boolean = false,
    hasPaused: Boolean = false,
    hasRetryable: Boolean = false,
    hasCompleted: Boolean = false,
    hasFailedOrCanceled: Boolean = false,
    onToggleView: () -> Unit,
    onPauseAll: () -> Unit = {},
    onResumeAllPaused: () -> Unit = {},
    onCancelAll: () -> Unit = {},
    onResumeAll: () -> Unit = {},
    onClearCompleted: () -> Unit = {},
    onClearFailed: () -> Unit = {},
    onSortModeChange: (QueueSortMode) -> Unit = {},
) {
    var showMenu by remember { mutableStateOf(false) }

    val text = buildString {
        if (videoCount > 0) {
            append(pluralStringResource(R.plurals.video_count, videoCount).format(videoCount))
            if (audioCount > 0) {
                append(", ")
            }
        }
        if (audioCount > 0) {
            append(pluralStringResource(R.plurals.audio_count, audioCount).format(audioCount))
        }
    }

    Row(
        modifier = modifier.padding(top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = text, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(4.dp))
        }

        Spacer(modifier = Modifier.weight(1f))

        FilledIconButton(
            onClick = onToggleView,
            modifier = Modifier.clearAndSetSemantics {}.size(32.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = containerColor),
        ) {
            Icon(
                imageVector =
                    if (isGridView) Icons.AutoMirrored.Outlined.List else Icons.Outlined.GridView,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        }

        Spacer(Modifier.width(4.dp))

        Box {
            FilledIconButton(
                onClick = { showMenu = true },
                modifier = Modifier.size(32.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = containerColor),
            ) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = stringResource(R.string.show_more_actions),
                    modifier = Modifier.size(16.dp),
                )
            }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                if (hasActive) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.pause_all)) },
                        leadingIcon = { Icon(Icons.Rounded.Pause, null) },
                        onClick = {
                            showMenu = false
                            onPauseAll()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.cancel_all)) },
                        leadingIcon = { Icon(Icons.Outlined.Cancel, null) },
                        onClick = {
                            showMenu = false
                            onCancelAll()
                        },
                    )
                }
                if (hasPaused) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.resume_all_paused)) },
                        leadingIcon = { Icon(Icons.Rounded.PlayArrow, null) },
                        onClick = {
                            showMenu = false
                            onResumeAllPaused()
                        },
                    )
                }
                if (hasRetryable) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.retry_all_failed)) },
                        leadingIcon = { Icon(Icons.Outlined.RestartAlt, null) },
                        onClick = {
                            showMenu = false
                            onResumeAll()
                        },
                    )
                }
                if (hasCompleted) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.clear_completed)) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) },
                        onClick = {
                            showMenu = false
                            onClearCompleted()
                        },
                    )
                }
                if (hasFailedOrCanceled) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.clear_failed)) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) },
                        onClick = {
                            showMenu = false
                            onClearFailed()
                        },
                    )
                }
                if (hasActive || hasPaused || hasRetryable || hasCompleted || hasFailedOrCanceled) {
                    HorizontalDivider()
                }
                val sortEntries =
                    listOf(
                        QueueSortMode.Status to R.string.sort_by_status,
                        QueueSortMode.Newest to R.string.sort_newest_first,
                        QueueSortMode.Oldest to R.string.sort_oldest_first,
                        QueueSortMode.Title to R.string.sort_by_title,
                    )
                sortEntries.forEach { (mode, labelRes) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(labelRes)) },
                        trailingIcon = {
                            if (sortMode == mode) {
                                Icon(Icons.Outlined.Check, null)
                            }
                        },
                        onClick = {
                            showMenu = false
                            onSortModeChange(mode)
                        },
                    )
                }
            }
        }
    }
}

internal class DownloadPageV2Test {
    private val mockDownloader =
        object : DownloaderV2 {
            private val map = mutableStateMapOf<Task, Task.State>()
            override val isUpdatingYtdlp: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

            init {
                val viewState =
                    Task.ViewState(title = "Sample title", uploader = "dummy video uploader")
                val list =
                    listOf(
                        Task.State(Idle, null, viewState),
                        Task.State(Canceled(Task.RestartableAction.Download), null, viewState),
                        Task.State(Completed(null), null, viewState),
                    )
                map.run {
                    repeat(9) {
                        put(Task(url = "$it", preferences = PreferencesMock), list[it % 3])
                    }
                }
                val scope = CoroutineScope(SupervisorJob())

                scope.launch(Dispatchers.Default) {
                    while (true) {
                        delay(1000)
                        val newEntries =
                            map.toMap().map { (task, state) ->
                                val newDownloadState =
                                    when (state.downloadState) {
                                        is Canceled -> Idle
                                        is Completed -> Idle
                                        is Error -> Idle
                                        is FetchingInfo -> ReadyWithInfo
                                        Idle -> FetchingInfo(Job(), task.id)
                                        ReadyWithInfo -> Running(Job(), task.id)
                                        is Running -> {
                                            val preState: Running = state.downloadState
                                            if (preState.progress >= 1f) Completed(null)
                                            else preState.copy(progress = preState.progress + 0.1f)
                                        }
                                    }
                                task to state.copy(downloadState = newDownloadState)
                            }
                        Snapshot.withMutableSnapshot {
                            newEntries.forEach { (task, state) ->
                                delay(100)
                                map[task] = state
                            }
                        }
                    }
                }
            }

            override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
                return map
            }

            override fun cancel(task: Task): Boolean {
                return false
            }

            override fun restart(task: Task) {}

            override fun enqueue(task: Task) {}

            override fun enqueue(task: Task, state: Task.State) {}

            override fun remove(task: Task): Boolean {
                return true
            }
        }

    @Composable
    @Preview(name = "Light", uiMode = Configuration.UI_MODE_NIGHT_NO)
    @Preview(name = "Tablet", device = "spec:width=600dp,height=800dp,dpi=240")
    private fun Preview() {
        val downloader: DownloaderV2 = mockDownloader
        SealTheme {
            Column {
                DownloadPageImplV2(
                    taskDownloadStateMap = downloader.getTaskStateMap(),
                    onActionPost = { _, _ -> },
                    onMenuOpen = {},
                )
            }
        }
    }
}
