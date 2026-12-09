package com.junkfood.seal.ui.page.videolist

import android.content.Context
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.junkfood.seal.R
import com.junkfood.seal.database.backup.BackupUtil
import com.junkfood.seal.database.backup.BackupUtil.BackupType
import com.junkfood.seal.database.backup.BackupUtil.decodeToBackup
import com.junkfood.seal.database.backup.BackupUtil.toJsonString
import com.junkfood.seal.database.backup.BackupUtil.toURLListString
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.util.DatabaseUtil
import com.junkfood.seal.util.FileUtil.getFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "VideoListViewModel"

enum class LibrarySortMode {
    Newest,
    Oldest,
    Title,
    Size,
}

class VideoListViewModel : ViewModel() {

    private val mutableStateFlow = MutableStateFlow(VideoListViewState())
    val stateFlow = mutableStateFlow.asStateFlow()
    private val viewState
        get() = stateFlow.value

    private val _mediaInfoFlow = DatabaseUtil.getDownloadHistoryFlow()

    val fileSizeMapFlow =
        _mediaInfoFlow.flowOn(Dispatchers.IO).map { list ->
            list.associate { it.id to it.videoPath.getFileSize() }
        }

    val videoListFlow: Flow<List<DownloadedVideoInfo>> =
        combine(_mediaInfoFlow, stateFlow, fileSizeMapFlow) { list, state, sizeMap ->
            when (state.sortMode) {
                LibrarySortMode.Newest ->
                    list.sortedWith(
                        compareByDescending<DownloadedVideoInfo> {
                                if (it.timestamp > 0L) it.timestamp else it.id.toLong()
                            }
                            .thenByDescending { it.id }
                    )
                LibrarySortMode.Oldest ->
                    list.sortedWith(
                        compareBy<DownloadedVideoInfo> {
                                if (it.timestamp > 0L) it.timestamp else it.id.toLong()
                            }
                            .thenBy { it.id }
                    )
                LibrarySortMode.Title -> list.sortedBy { it.videoTitle.lowercase() }
                LibrarySortMode.Size ->
                    list.sortedByDescending { info ->
                        sizeMap[info.id]?.takeIf { it > 0L } ?: info.fileSize
                    }
            }.sortedBy { info -> info.filterByType() }
        }

    val searchedVideoListFlow =
        videoListFlow.combine(stateFlow) { list, state ->
            if (!state.isSearching || state.searchText.isBlank()) list
            else
                list.filter { info ->
                    val text = state.searchText
                    info.videoTitle.contains(text, ignoreCase = true) ||
                        info.videoAuthor.contains(text, ignoreCase = true) ||
                        info.extractor.contains(text, ignoreCase = true) ||
                        info.playlistTitle.contains(text, ignoreCase = true) ||
                        info.videoPath.contains(text, ignoreCase = true)
                }
        }

    val filterSetFlow =
        searchedVideoListFlow.map { infoList ->
            mutableSetOf<String>().apply { infoList.forEach { this.add(it.extractor) } }
        }

    fun clickVideoFilter() {
        if (mutableStateFlow.value.videoFilter)
            mutableStateFlow.update { it.copy(videoFilter = false) }
        else mutableStateFlow.update { it.copy(videoFilter = true, audioFilter = false) }
    }

    fun clickAudioFilter() {
        if (mutableStateFlow.value.audioFilter)
            mutableStateFlow.update { it.copy(audioFilter = false) }
        else mutableStateFlow.update { it.copy(audioFilter = true, videoFilter = false) }
    }

    fun clickExtractorFilter(index: Int) {
        if (mutableStateFlow.value.activeFilterIndex == index)
            mutableStateFlow.update { it.copy(activeFilterIndex = -1) }
        else mutableStateFlow.update { it.copy(activeFilterIndex = index) }
    }

    fun updateSortMode(sortMode: LibrarySortMode) {
        mutableStateFlow.update { it.copy(sortMode = sortMode) }
    }

    fun toggleSearch(isSearching: Boolean = !viewState.isSearching) {
        mutableStateFlow.update { it.copy(isSearching = isSearching, searchText = "") }
    }

    fun updateSearchText(text: String) {
        mutableStateFlow.update { it.copy(searchText = text) }
    }

    fun deleteDownloadHistory(infoList: List<DownloadedVideoInfo>, deleteFile: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            DatabaseUtil.deleteInfoList(infoList = infoList, deleteFile = deleteFile)
        }
    }

    fun exportBackup(
        infoList: List<DownloadedVideoInfo>,
        type: BackupType,
        onComplete: (String) -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result =
                when (type) {
                    BackupType.DownloadHistory -> infoList.reversed().toJsonString()
                    BackupType.URLList -> infoList.toURLListString()
                    BackupType.FullBackup ->
                        BackupUtil.exportFullBackupToJson(
                            downloadHistory = infoList.reversed(),
                            includeTemplates = true,
                            includeCookies = false,
                            includePreferences = true,
                        )
                    else -> infoList.reversed().toJsonString()
                }
            withContext(Dispatchers.Main) { onComplete(result) }
        }
    }

    fun importBackupFromUri(context: Context, uri: Uri, onComplete: suspend (Int) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            var res = 0
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.bufferedReader(Charsets.UTF_8).readText().let {
                    res = importBackupFromText(it)
                }
            }
            withContext(Dispatchers.Main) { onComplete(res) }
        }
    }

    fun importBackupFromText(string: String, onComplete: suspend (Int) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = importBackupFromText(string)
            withContext(Dispatchers.Main) { onComplete(res) }
        }
    }

    private suspend fun importBackupFromText(string: String): Int {
        string.decodeToBackup().onSuccess {
            return DatabaseUtil.importBackup(backup = it, types = setOf(BackupType.FullBackup))
        }
        return 0
    }

    fun showImportedSnackbar(hostState: SnackbarHostState, context: Context, importedCount: Int) {
        viewModelScope.launch(Dispatchers.Main) {
            hostState.showSnackbar(
                message =
                    context
                        .getString(R.string.download_history_imported)
                        .format(
                            context.resources
                                .getQuantityString(R.plurals.item_count, importedCount)
                                .format(importedCount)
                        )
            )
        }
    }

    data class VideoListViewState(
        val activeFilterIndex: Int = -1,
        val videoFilter: Boolean = false,
        val audioFilter: Boolean = false,
        val isSearching: Boolean = false,
        val searchText: String = "",
        val sortMode: LibrarySortMode = LibrarySortMode.Newest,
    )
}
