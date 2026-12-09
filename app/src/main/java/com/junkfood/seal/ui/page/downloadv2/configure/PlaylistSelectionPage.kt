package com.junkfood.seal.ui.page.downloadv2.configure

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.junkfood.seal.R
import com.junkfood.seal.download.DownloaderV2
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.TaskFactory
import com.junkfood.seal.ui.common.HapticFeedback.slightHapticFeedback
import com.junkfood.seal.ui.component.PlaylistItem
import com.junkfood.seal.ui.component.SealModalBottomSheet
import com.junkfood.seal.ui.component.SealSearchBar
import com.junkfood.seal.ui.page.download.PlaylistSelectionDialog
import com.junkfood.seal.ui.page.downloadv2.configure.DownloadDialogViewModel.SelectionState
import com.junkfood.seal.ui.page.settings.format.AudioQuickSettingsDialog
import com.junkfood.seal.ui.page.settings.format.VideoQuickSettingsDialog
import com.junkfood.seal.util.AUDIO_CONVERSION_FORMAT
import com.junkfood.seal.util.AUDIO_CONVERT
import com.junkfood.seal.util.AUDIO_FORMAT
import com.junkfood.seal.util.AUDIO_QUALITY
import com.junkfood.seal.util.DatabaseUtil
import com.junkfood.seal.util.DownloadType.Audio
import com.junkfood.seal.util.DownloadType.Video
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.PLAYLIST_SKIP_DOWNLOADED
import com.junkfood.seal.util.PlaylistDownloadTracker
import com.junkfood.seal.util.PlaylistDownloadTracker.PlaylistEntryStatus
import com.junkfood.seal.util.PlaylistResult
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.PreferenceUtil.updateBoolean
import com.junkfood.seal.util.PreferenceUtil.updateInt
import com.junkfood.seal.util.USE_CUSTOM_AUDIO_PRESET
import com.junkfood.seal.util.VIDEO_FORMAT
import com.junkfood.seal.util.VIDEO_QUALITY
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private enum class PlaylistFilterMode {
    All,
    Remaining,
    Downloaded,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSelectionPage(
    state: SelectionState.PlaylistSelection,
    downloader: DownloaderV2 = koinInject(),
    onDismissRequest: () -> Unit = {},
) {
    var preferences by remember {
        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
    }
    var showVideoPresetDialog by remember { mutableStateOf(false) }
    var showAudioPresetDialog by remember { mutableStateOf(false) }

    var taskList by remember { mutableStateOf(emptyList<TaskFactory.TaskWithState>()) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val onBack: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() }
    }

    var showConfigurationSheet by remember { mutableStateOf(false) }
    val configureSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    SealModalBottomSheet(
        sheetState = sheetState,
        contentPadding = PaddingValues(),
        onDismissRequest = onBack,
    ) {
        PlaylistSelectionPageImpl(
            result = state.result,
            downloader = downloader,
            onDismissRequest = onBack,
        ) {
            taskList = it
            showConfigurationSheet = true
        }
    }

    val onDismissConfigurationSheet: () -> Unit = {
        scope
            .launch { configureSheetState.hide() }
            .invokeOnCompletion { showConfigurationSheet = false }
    }

    if (showConfigurationSheet) {
        SealModalBottomSheet(
            sheetState = configureSheetState,
            contentPadding = PaddingValues(),
            onDismissRequest = onDismissConfigurationSheet,
        ) {
            ConfigurePagePlaylistVariant(
                modifier = Modifier,
                initialDownloadType = Video,
                preferences = preferences,
                onPreferencesUpdate = { preferences = it },
                onPresetEdit = { type ->
                    when (type) {
                        Audio -> showAudioPresetDialog = true
                        Video -> showVideoPresetDialog = true
                        else -> {}
                    }
                },
                onDismissRequest = onDismissConfigurationSheet,
                onDownload = {
                    val downloadPrefs =
                        preferences.copy(
                            extractAudio = it == Audio,
                            forceRedownload = !PLAYLIST_SKIP_DOWNLOADED.getBoolean(),
                        )
                    taskList
                        .map { item ->
                            item.copy(task = item.task.copy(preferences = downloadPrefs))
                        }
                        .forEach(downloader::enqueue)
                    onDismissConfigurationSheet()
                    onBack()
                },
            )
        }
    }

    if (showVideoPresetDialog) {
        var res by remember(preferences) { mutableIntStateOf(preferences.videoResolution) }
        var format by remember(preferences) { mutableIntStateOf(preferences.videoFormat) }

        VideoQuickSettingsDialog(
            videoResolution = res,
            videoFormatPreference = format,
            onResolutionSelect = { res = it },
            onFormatSelect = { format = it },
            onDismissRequest = { showVideoPresetDialog = false },
            onSave = {
                VIDEO_FORMAT.updateInt(format)
                VIDEO_QUALITY.updateInt(res)
                preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
            },
        )
    }

    if (showAudioPresetDialog) {
        var quality by remember(preferences) { mutableIntStateOf(preferences.audioQuality) }
        var customPreset by
            remember(preferences) { mutableStateOf(preferences.useCustomAudioPreset) }
        var conversionFmt by
            remember(preferences) { mutableIntStateOf(preferences.audioConvertFormat) }
        var convertAudio by remember(preferences) { mutableStateOf(preferences.convertAudio) }
        var preferredFormat by remember(preferences) { mutableIntStateOf(preferences.audioFormat) }

        AudioQuickSettingsDialog(
            modifier = Modifier,
            preferences = preferences,
            audioQuality = quality,
            onQualitySelect = { quality = it },
            useCustomAudioPreset = customPreset,
            onCustomPresetToggle = { customPreset = it },
            convertAudio = convertAudio,
            onConvertToggled = { convertAudio = it },
            conversionFormat = conversionFmt,
            onConversionSelect = { conversionFmt = it },
            preferredFormat = preferredFormat,
            onPreferredSelect = { preferredFormat = it },
            onDismissRequest = { showAudioPresetDialog = false },
            onSave = {
                AUDIO_QUALITY.updateInt(quality)
                USE_CUSTOM_AUDIO_PRESET.updateBoolean(customPreset)
                AUDIO_CONVERSION_FORMAT.updateInt(conversionFmt)
                AUDIO_CONVERT.updateBoolean(convertAudio)
                AUDIO_FORMAT.updateInt(preferredFormat)
                preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSelectionPageImpl(
    result: PlaylistResult,
    downloader: DownloaderV2 = koinInject(),
    onDismissRequest: () -> Unit = {},
    onConfirmSelection: (List<TaskFactory.TaskWithState>) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    val selectedItems =
        rememberSaveable(
            saver =
                listSaver<MutableList<Int>, Int>(
                    save = { if (it.isNotEmpty()) it.toList() else emptyList() },
                    restore = { it.toMutableStateList() },
                )
        ) {
            mutableStateListOf()
        }
    var hasInitializedSelection by rememberSaveable { mutableStateOf(false) }
    var skipDownloaded by rememberSaveable { mutableStateOf(PLAYLIST_SKIP_DOWNLOADED.getBoolean()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filterMode by rememberSaveable { mutableStateOf(PlaylistFilterMode.All) }

    val history by DatabaseUtil.getDownloadHistoryFlow().collectAsStateWithLifecycle(emptyList())
    val queueStateMap = downloader.getTaskStateMap()
    val queueStatusKey =
        queueStateMap.entries.map { (task, st) ->
            task.id to
                when (st.downloadState) {
                    is Task.DownloadState.Running -> "Running"
                    else -> st.downloadState::class.simpleName
                }
        }

    val matches by
        produceState(
            initialValue = emptyMap<Int, PlaylistDownloadTracker.PlaylistEntryMatch>(),
            key1 = result,
            key2 = history,
            key3 = queueStatusKey,
        ) {
            val queueSnapshot = queueStateMap.toMap()
            value =
                withContext(Dispatchers.IO) {
                    val snapshot =
                        PlaylistDownloadTracker.buildDownloadSnapshot(
                            context = context,
                            history = history,
                            queue = queueSnapshot,
                            playlistTitle = result.title,
                        )
                    PlaylistDownloadTracker.evaluatePlaylist(result, snapshot)
                }
        }

    val entries = result.entries.orEmpty()
    val playlistCount = entries.size

    val downloadedCount = matches.values.count { it.status == PlaylistEntryStatus.Downloaded }
    val inQueueCount = matches.values.count { it.status == PlaylistEntryStatus.InQueue }
    val remainingCount = (playlistCount - downloadedCount - inQueueCount).coerceAtLeast(0)

    LaunchedEffect(matches, playlistCount) {
        if (!hasInitializedSelection && (playlistCount == 0 || matches.size == playlistCount)) {
            hasInitializedSelection = true
            selectedItems.clear()
            if (skipDownloaded) {
                selectedItems.addAll(
                    PlaylistDownloadTracker.selectUndownloadedIndices(
                        playlistResult = result,
                        matches = matches,
                        skipInQueue = true,
                    )
                )
            } else {
                selectedItems.addAll(1..playlistCount)
            }
        }
    }

    val filteredIndexedEntries =
        remember(entries, matches, searchQuery, filterMode) {
            val query = searchQuery.trim().lowercase()
            entries.mapIndexedNotNull { zeroIndex, entry ->
                val index = zeroIndex + 1
                val status = matches[index]?.status ?: PlaylistEntryStatus.NotDownloaded
                val passesFilter =
                    when (filterMode) {
                        PlaylistFilterMode.All -> true
                        PlaylistFilterMode.Remaining -> !status.isPendingOrDownloaded
                        PlaylistFilterMode.Downloaded -> status == PlaylistEntryStatus.Downloaded
                    }
                val passesSearch =
                    query.isEmpty() ||
                        entry.title?.lowercase()?.contains(query) == true ||
                        entry.channel?.lowercase()?.contains(query) == true ||
                        entry.uploader?.lowercase()?.contains(query) == true
                if (passesFilter && passesSearch) index to entry else null
            }
        }

    val selectAllTargets =
        remember(filteredIndexedEntries, matches, skipDownloaded, filterMode) {
            filteredIndexedEntries
                .map { it.first }
                .filter { idx ->
                    if (skipDownloaded && filterMode != PlaylistFilterMode.Downloaded) {
                        !(matches[idx]?.status?.isPendingOrDownloaded ?: false)
                    } else {
                        true
                    }
                }
        }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var showDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text =
                            if (selectedItems.isEmpty())
                                stringResource(id = R.string.download_playlist)
                            else
                                stringResource(id = R.string.selected_item_count)
                                    .format(selectedItems.size),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onDismissRequest) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.close))
                    }
                },
                actions = {
                    TextButton(
                        modifier = Modifier.padding(end = 8.dp),
                        onClick = {
                            view.slightHapticFeedback()
                            onConfirmSelection(
                                TaskFactory.createWithPlaylistResult(
                                    playlistUrl = result.originalUrl ?: result.webpageUrl ?: "",
                                    indexList = selectedItems.sorted(),
                                    playlistResult = result,
                                    preferences = DownloadUtil.DownloadPreferences.EMPTY,
                                )
                            )
                        },
                        enabled = selectedItems.isNotEmpty(),
                    ) {
                        Text(text = stringResource(R.string.start_download))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.Center,
            ) {
                HorizontalDivider(modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val allTargetsSelected =
                        selectAllTargets.isNotEmpty() &&
                            selectAllTargets.all { selectedItems.contains(it) }
                    Row(
                        modifier =
                            Modifier.selectable(
                                selected = allTargetsSelected,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                                onClick = {
                                    view.slightHapticFeedback()
                                    if (allTargetsSelected) {
                                        selectedItems.removeAll(selectAllTargets.toSet())
                                    } else {
                                        selectAllTargets.forEach { idx ->
                                            if (!selectedItems.contains(idx)) {
                                                selectedItems.add(idx)
                                            }
                                        }
                                    }
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            modifier = Modifier.padding(16.dp),
                            checked = allTargetsSelected,
                            onCheckedChange = null,
                        )
                        Text(
                            text = stringResource(R.string.select_all),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(
                        modifier = Modifier.padding(end = 4.dp),
                        onClick = {
                            view.slightHapticFeedback()
                            showDialog = true
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                            contentDescription = stringResource(R.string.download_range_selection),
                        )
                    }
                }
            }
        },
    ) { paddings ->
        Column(modifier = Modifier.padding(paddings)) {
            LazyColumn {
                item(key = "header_summary") {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(
                            text =
                                stringResource(R.string.download_selection_desc)
                                    .format(result.title.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (playlistCount > 0) {
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Row(
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.playlist_summary_counts,
                                                downloadedCount,
                                                remainingCount,
                                            ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (inQueueCount > 0) {
                                        Text(
                                            text =
                                                "$inQueueCount ${stringResource(R.string.status_in_queue)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }

                        SealSearchBar(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            text = searchQuery,
                            placeholderText = stringResource(R.string.search_in_playlist),
                            onValueChange = { searchQuery = it },
                        )

                        Row(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = skipDownloaded,
                                onClick = {
                                    val newSkip = !skipDownloaded
                                    skipDownloaded = newSkip
                                    PLAYLIST_SKIP_DOWNLOADED.updateBoolean(newSkip)
                                    if (newSkip) {
                                        selectedItems.removeAll { idx ->
                                            matches[idx]?.status?.isPendingOrDownloaded == true
                                        }
                                    }
                                },
                                leadingIcon = {
                                    if (skipDownloaded) {
                                        Icon(
                                            imageVector = Icons.Outlined.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                                        )
                                    }
                                },
                                label = { Text(stringResource(R.string.skip_already_downloaded)) },
                            )

                            if (downloadedCount > 0 && remainingCount > 0) {
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        selectedItems.clear()
                                        selectedItems.addAll(
                                            PlaylistDownloadTracker.selectUndownloadedIndices(
                                                playlistResult = result,
                                                matches = matches,
                                                skipInQueue = true,
                                            )
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.AutoAwesome,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                                        )
                                    },
                                    label = { Text(stringResource(R.string.select_missing)) },
                                )
                            }

                            FilterChip(
                                selected = filterMode == PlaylistFilterMode.All,
                                onClick = { filterMode = PlaylistFilterMode.All },
                                label = {
                                    Text("${stringResource(R.string.filter_all)} ($playlistCount)")
                                },
                            )
                            FilterChip(
                                selected = filterMode == PlaylistFilterMode.Remaining,
                                onClick = { filterMode = PlaylistFilterMode.Remaining },
                                label = {
                                    Text(
                                        "${stringResource(R.string.filter_remaining)} ($remainingCount)"
                                    )
                                },
                            )
                            FilterChip(
                                selected = filterMode == PlaylistFilterMode.Downloaded,
                                onClick = { filterMode = PlaylistFilterMode.Downloaded },
                                label = {
                                    Text(
                                        "${stringResource(R.string.filter_downloaded)} ($downloadedCount)"
                                    )
                                },
                            )
                        }
                    }
                }

                items(
                    items = filteredIndexedEntries,
                    key = { (index, entry) -> "${index}_${entry.id.orEmpty()}" },
                ) { (index, entry) ->
                    val status = matches[index]?.status ?: PlaylistEntryStatus.NotDownloaded
                    TooltipBox(
                        state = rememberTooltipState(),
                        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
                        tooltip = { PlainTooltip { Text(text = entry.title ?: index.toString()) } },
                    ) {
                        PlaylistItem(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            imageModel = entry.thumbnails?.lastOrNull()?.url ?: "",
                            title = entry.title ?: index.toString(),
                            author =
                                entry.channel
                                    ?: entry.uploader
                                    ?: result.channel
                                    ?: result.uploader,
                            entryStatus = status,
                            selected = selectedItems.contains(index),
                            onClick = {
                                if (selectedItems.contains(index)) selectedItems.remove(index)
                                else selectedItems.add(index)
                            },
                        )
                    }
                }
            }
        }
    }
    if (showDialog) {
        PlaylistSelectionDialog(
            playlistInfo = result,
            onDismissRequest = { showDialog = false },
            onConfirm = {
                selectedItems.clear()
                selectedItems.addAll(it)
            },
        )
    }
}
