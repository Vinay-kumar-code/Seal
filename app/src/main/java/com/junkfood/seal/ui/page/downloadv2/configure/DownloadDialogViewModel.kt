package com.junkfood.seal.ui.page.downloadv2.configure

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.download.DownloaderV2
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.TaskFactory
import com.junkfood.seal.util.DatabaseUtil
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.PlaylistDownloadTracker
import com.junkfood.seal.util.PlaylistResult
import com.junkfood.seal.util.ToastUtil
import com.junkfood.seal.util.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "DownloadDialogViewModel"

class DownloadDialogViewModel(private val downloader: DownloaderV2) : ViewModel() {

    sealed interface SelectionState {
        data object Idle : SelectionState

        data class PlaylistSelection(val result: PlaylistResult) : SelectionState

        data class FormatSelection(val info: VideoInfo) : SelectionState
    }

    sealed interface SheetState {
        data object InputUrl : SheetState

        data class Configure(val urlList: List<String>, val forceRedownload: Boolean = false) :
            SheetState

        data class Loading(val taskKey: String, val job: Job) : SheetState

        data class Error(val action: Action, val throwable: Throwable) : SheetState
    }

    sealed interface SheetValue {
        data object Expanded : SheetValue

        data object Hidden : SheetValue
    }

    sealed interface Action {
        data object HideSheet : Action

        data class ShowSheet(
            val urlList: List<String>? = null,
            val forceRedownload: Boolean = false,
        ) : Action

        data class ProceedWithURLs(val urlList: List<String>) : Action

        data object Reset : Action

        data class FetchPlaylist(
            val url: String,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class FetchFormats(
            val url: String,
            val audioOnly: Boolean,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class DownloadWithPreset(
            val urlList: List<String>,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class RunCommand(
            val url: String,
            val template: CommandTemplate,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class DownloadRemainingPlaylist(
            val playlistUrl: String,
            val preferences: DownloadUtil.DownloadPreferences,
            val context: Context = App.context,
        ) : Action

        data object Cancel : Action
    }

    private val mSelectionStateFlow: MutableStateFlow<SelectionState> =
        MutableStateFlow(SelectionState.Idle)
    private val mSheetStateFlow: MutableStateFlow<SheetState> =
        MutableStateFlow(SheetState.InputUrl)
    private val mSheetValueFlow: MutableStateFlow<SheetValue> = MutableStateFlow(SheetValue.Hidden)

    val selectionStateFlow = mSelectionStateFlow.asStateFlow()
    val sheetStateFlow = mSheetStateFlow.asStateFlow()
    val sheetValueFlow = mSheetValueFlow.asStateFlow()

    private val sheetState
        get() = sheetStateFlow.value

    fun postAction(action: Action) {
        with(action) {
            when (this) {
                is Action.ProceedWithURLs -> proceedWithUrls(this)
                is Action.FetchFormats -> fetchFormat(this)
                is Action.FetchPlaylist -> fetchPlaylist(this)
                is Action.DownloadWithPreset -> downloadWithPreset(urlList, preferences)
                is Action.RunCommand -> runCommand(url, template, preferences)
                is Action.DownloadRemainingPlaylist -> downloadRemainingPlaylist(this)
                Action.HideSheet -> hideDialog()
                is Action.ShowSheet -> showDialog(this)
                Action.Cancel -> cancel()
                Action.Reset -> resetSelectionState()
            }
        }
    }

    private fun proceedWithUrls(action: Action.ProceedWithURLs) {
        mSheetStateFlow.update { SheetState.Configure(action.urlList) }
    }

    private fun fetchPlaylist(action: Action.FetchPlaylist) {
        val (url, preferences) = action

        val job =
            viewModelScope.launch(Dispatchers.IO) {
                DownloadUtil.getPlaylistOrVideoInfo(
                        playlistURL = url,
                        downloadPreferences = preferences,
                    )
                    .onSuccess { info ->
                        if (!coroutineContext.isActive) return@onSuccess
                        withContext(Dispatchers.Main) {
                            when (info) {
                                is PlaylistResult -> {
                                    mSelectionStateFlow.update {
                                        SelectionState.PlaylistSelection(result = info)
                                    }
                                }

                                is VideoInfo -> {
                                    mSelectionStateFlow.update {
                                        SelectionState.FormatSelection(info = info)
                                    }
                                }
                            }
                            hideDialog()
                        }
                    }
                    .onFailure { th ->
                        if (!coroutineContext.isActive) return@onFailure
                        withContext(Dispatchers.Main) {
                            mSheetStateFlow.update {
                                SheetState.Error(action = action, throwable = th)
                            }
                        }
                    }
            }
        mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchPlaylist_$url", job = job) }
    }

    private fun fetchFormat(action: Action.FetchFormats) {
        val (url, audioOnly, preferences) = action

        val job =
            viewModelScope.launch(Dispatchers.IO) {
                DownloadUtil.fetchVideoInfoFromUrl(
                        url = url,
                        preferences = preferences.copy(extractAudio = audioOnly),
                        taskKey = "FetchFormat_$url",
                    )
                    .onSuccess { info ->
                        if (!coroutineContext.isActive) return@onSuccess
                        withContext(Dispatchers.Main) {
                            mSelectionStateFlow.update {
                                SelectionState.FormatSelection(info = info)
                            }
                            hideDialog()
                        }
                    }
                    .onFailure { th ->
                        if (!coroutineContext.isActive) return@onFailure
                        withContext(Dispatchers.Main) {
                            mSheetStateFlow.update { SheetState.Error(action, throwable = th) }
                        }
                    }
            }

        mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchFormat_$url", job = job) }
    }

    private fun downloadWithPreset(
        urlList: List<String>,
        preferences: DownloadUtil.DownloadPreferences,
    ) {
        urlList.forEach { downloader.enqueue(Task(url = it, preferences = preferences)) }
        hideDialog()
    }

    private fun runCommand(
        url: String,
        template: CommandTemplate,
        preferences: DownloadUtil.DownloadPreferences,
    ) {
        val task =
            Task(
                url = url,
                type = Task.TypeInfo.CustomCommand(template = template),
                preferences = preferences,
            )
        downloader.enqueue(task)
        hideDialog()
    }

    private fun downloadRemainingPlaylist(action: Action.DownloadRemainingPlaylist) {
        viewModelScope.launch(Dispatchers.IO) {
            DownloadUtil.getPlaylistOrVideoInfo(
                    playlistURL = action.playlistUrl,
                    downloadPreferences = action.preferences,
                )
                .onSuccess { info ->
                    when (info) {
                        is PlaylistResult -> {
                            val totalCount = info.entries.orEmpty().size
                            val history = DatabaseUtil.getDownloadHistoryList()
                            val snapshot =
                                PlaylistDownloadTracker.buildDownloadSnapshot(
                                    context = action.context,
                                    history = history,
                                    queue = downloader.getTaskStateMap().toMap(),
                                    playlistTitle = info.title,
                                )
                            val matches = PlaylistDownloadTracker.evaluatePlaylist(info, snapshot)
                            val missingIndices =
                                PlaylistDownloadTracker.selectUndownloadedIndices(
                                    playlistResult = info,
                                    matches = matches,
                                    skipInQueue = true,
                                )
                            val alreadyDownloadedCount =
                                matches.values.count { it.status.isAlreadyDownloaded }
                            if (missingIndices.isEmpty()) {
                                ToastUtil.makeToastSuspend(
                                    action.context.getString(
                                        R.string.playlist_all_downloaded_msg,
                                        totalCount,
                                    )
                                )
                            } else {
                                TaskFactory.createWithPlaylistResult(
                                        playlistUrl =
                                            info.originalUrl
                                                ?: info.webpageUrl
                                                ?: action.playlistUrl,
                                        indexList = missingIndices,
                                        playlistResult = info,
                                        preferences = action.preferences,
                                    )
                                    .forEach(downloader::enqueue)
                                ToastUtil.makeToastSuspend(
                                    action.context.getString(
                                        R.string.playlist_queued_remaining_msg,
                                        missingIndices.size,
                                        alreadyDownloadedCount,
                                    )
                                )
                            }
                        }

                        is VideoInfo -> {
                            downloader.enqueue(
                                Task(url = action.playlistUrl, preferences = action.preferences)
                            )
                        }
                    }
                }
                .onFailure { th ->
                    ToastUtil.makeToastSuspend(
                        th.localizedMessage
                            ?: action.context.getString(R.string.fetch_info_error_msg)
                    )
                }
        }
    }

    private fun hideDialog() {
        mSheetValueFlow.update { SheetValue.Hidden }
        when (sheetState) {
            is SheetState.Loading -> {
                cancel()
            }

            else -> {}
        }
    }

    private fun showDialog(action: Action.ShowSheet) {
        val urlList = action.urlList
        if (!urlList.isNullOrEmpty()) {
            mSheetStateFlow.update {
                SheetState.Configure(urlList, forceRedownload = action.forceRedownload)
            }
        } else {
            mSheetStateFlow.update { SheetState.InputUrl }
        }
        mSheetValueFlow.update { SheetValue.Expanded }
    }

    private fun cancel(): Boolean {
        return when (val state = sheetState) {
            is SheetState.Loading -> {
                val res = YoutubeDL.destroyProcessById(id = state.taskKey)
                state.job.cancel()
                return res || true
            }
            else -> false
        }
    }

    private fun resetSelectionState() {
        mSelectionStateFlow.update { SelectionState.Idle }
    }
}
