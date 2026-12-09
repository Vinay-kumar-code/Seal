package com.junkfood.seal.download

import android.app.PendingIntent
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.download.Task.CancelReason
import com.junkfood.seal.download.Task.DownloadState
import com.junkfood.seal.download.Task.DownloadState.Canceled
import com.junkfood.seal.download.Task.DownloadState.Completed
import com.junkfood.seal.download.Task.DownloadState.Error
import com.junkfood.seal.download.Task.DownloadState.FetchingInfo
import com.junkfood.seal.download.Task.DownloadState.Idle
import com.junkfood.seal.download.Task.DownloadState.ReadyWithInfo
import com.junkfood.seal.download.Task.DownloadState.Running
import com.junkfood.seal.download.Task.RestartableAction.Download
import com.junkfood.seal.download.Task.RestartableAction.FetchInfo
import com.junkfood.seal.download.Task.TypeInfo
import com.junkfood.seal.util.AUTO_RETRY_COUNT
import com.junkfood.seal.util.CELLULAR_DOWNLOAD
import com.junkfood.seal.util.DatabaseUtil
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.MAX_CONCURRENCY
import com.junkfood.seal.util.NotificationUtil
import com.junkfood.seal.util.PLAYLIST_SKIP_DOWNLOADED
import com.junkfood.seal.util.PlaylistDownloadTracker
import com.junkfood.seal.util.PreferenceUtil
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.PreferenceUtil.getInt
import com.junkfood.seal.util.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent

private const val TAG = "DownloaderV2"
private const val MAX_LOG_LINES = 600
private const val MAX_LOG_CHARS = 48_000

interface DownloaderV2 {
    fun getTaskStateMap(): SnapshotStateMap<Task, Task.State>

    fun getTaskLogStateMap(): SnapshotStateMap<String, String> = mutableStateMapOf()

    fun getTaskLog(taskId: String): String = getTaskLogStateMap()[taskId].orEmpty()

    val isUpdatingYtdlp: StateFlow<Boolean>

    fun setUpdatingYtdlp(updating: Boolean) {}

    fun hasActiveTasks(): Boolean = false

    fun cancel(task: Task): Boolean

    fun cancel(taskId: String): Boolean {
        return getTaskStateMap().keys.find { it.id == taskId }?.let { cancel(it) } ?: false
    }

    fun cancelAll(): Int = 0

    fun pauseTask(task: Task): Boolean = false

    fun pausePlaylist(playlistUrl: String): Int = 0

    fun resumePlaylist(playlistUrl: String): Int = 0

    fun pauseAll(): Int = 0

    fun resumeAllPaused(): Int = 0

    fun setAllowMeteredOnce(allow: Boolean) {}

    fun restart(task: Task)

    fun resumeAllRetryable(): Int = 0

    fun pauseForNetwork(): Int = 0

    fun resumeNetworkPaused(): Int = 0

    /** Enqueue a [Task] with an empty [Task.State] */
    fun enqueue(task: Task)

    fun enqueue(task: Task, state: Task.State)

    fun enqueue(taskWithState: TaskFactory.TaskWithState) {
        val (task, state) = taskWithState
        enqueue(task, state)
    }

    fun remove(task: Task): Boolean

    fun clearCompleted(): Int = 0

    fun clearCanceledAndError(): Int = 0

    fun refreshQueue() {}
}

internal object FakeDownloaderV2 : DownloaderV2 {
    private val updatingFlow = MutableStateFlow(false)
    override val isUpdatingYtdlp: StateFlow<Boolean> = updatingFlow.asStateFlow()

    override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
        return mutableStateMapOf()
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

@OptIn(FlowPreview::class)
class DownloaderV2Impl(private val appContext: Context) : DownloaderV2, KoinComponent {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val taskStateMap = mutableStateMapOf<Task, Task.State>()
    private val taskLogMap = mutableStateMapOf<String, String>()
    private val retryCountMap = mutableMapOf<String, Int>()
    private var executionSeq = 0L
    @Volatile private var allowMeteredThisSession = false
    private val snapshotFlow = snapshotFlow { synchronized(stateLock) { taskStateMap.toMap() } }

    private val mutableIsUpdatingYtdlp = MutableStateFlow(false)
    override val isUpdatingYtdlp: StateFlow<Boolean> = mutableIsUpdatingYtdlp.asStateFlow()

    init {
        scope.launch(Dispatchers.Default) {
            snapshotFlow
                .onEach { doYourWork() }
                .map { snapshot ->
                    val running = snapshot.countRunning()
                    val pending =
                        snapshot.count { (_, s) ->
                            s.downloadState is Running ||
                                s.downloadState is FetchingInfo ||
                                s.downloadState is Idle ||
                                s.downloadState is ReadyWithInfo
                        }
                    running to pending
                }
                .distinctUntilChanged()
                .collect { (running, pending) ->
                    if (running > 0) {
                        App.startService()
                        NotificationUtil.updateServiceNotificationCount(running, pending)
                    } else {
                        App.stopService()
                    }
                }
        }

        scope.launch(Dispatchers.IO) {
            // don't write before we read
            enqueueFromBackup()

            snapshotFlow
                .map { snapshot ->
                    snapshot
                        .filter { it.value.downloadState !is Completed }
                        .mapValues { (_, state) ->
                            state.copy(videoInfo = state.videoInfo?.toLightweightCopy())
                        }
                }
                .distinctUntilChanged()
                .debounce(350L)
                .collect { lightweightMap -> PreferenceUtil.encodeTaskListBackup(lightweightMap) }
        }

        registerNetworkWatcher()
    }

    private fun registerNetworkWatcher() {
        runCatching {
            val cm =
                appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            var lastPermitted: Boolean? = null
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    private fun evaluateCapabilities(caps: NetworkCapabilities?): Boolean {
                        if (caps == null) return false
                        val hasInternet =
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        val isUnmetered =
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                        if (hasInternet && isUnmetered) {
                            allowMeteredThisSession = false
                        }
                        return hasInternet &&
                            (isUnmetered ||
                                CELLULAR_DOWNLOAD.getBoolean() ||
                                allowMeteredThisSession)
                    }

                    override fun onAvailable(network: Network) {
                        val permitted =
                            evaluateCapabilities(cm.getNetworkCapabilities(network)) ||
                                PreferenceUtil.isNetworkAvailableForDownload() ||
                                allowMeteredThisSession
                        if (permitted) {
                            if (lastPermitted == false) {
                                resumeNetworkPaused()
                            }
                            lastPermitted = true
                        }
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        val permitted = evaluateCapabilities(networkCapabilities)
                        if (!permitted) {
                            if (lastPermitted != false) {
                                pauseForNetwork()
                            }
                            lastPermitted = false
                        } else {
                            if (lastPermitted == false) {
                                resumeNetworkPaused()
                            }
                            lastPermitted = true
                        }
                    }

                    override fun onLost(network: Network) {
                        val active = cm.activeNetwork
                        val caps = active?.let { cm.getNetworkCapabilities(it) }
                        val permitted = evaluateCapabilities(caps)
                        if (!permitted) {
                            if (lastPermitted != false) {
                                pauseForNetwork()
                            }
                            lastPermitted = false
                        }
                    }
                }
            )
        }
    }

    private fun enqueueFromBackup() {
        val taskList =
            PreferenceUtil.decodeTaskListBackup()
                .filter { it.value.downloadState !is Completed }
                .mapValues { (_, state) ->
                    val preState = state.downloadState
                    val downloadState =
                        when (preState) {
                            is FetchingInfo,
                            Idle -> {
                                Canceled(action = FetchInfo, reason = CancelReason.Paused)
                            }
                            is Running -> {
                                Canceled(
                                    action = Download,
                                    progress = preState.progress,
                                    reason = CancelReason.Paused,
                                )
                            }
                            ReadyWithInfo -> {
                                Canceled(
                                    action = Download,
                                    progress = null,
                                    reason = CancelReason.Paused,
                                )
                            }
                            else -> {
                                preState
                            }
                        }
                    state.copy(downloadState = downloadState)
                }
        synchronized(stateLock) { taskList.forEach { (task, state) -> taskStateMap[task] = state } }
    }

    private fun Map<Task, Task.State>.countRunning(): Int = count { (_, state) ->
        state.downloadState is Running || state.downloadState is FetchingInfo
    }

    override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> = taskStateMap

    override fun getTaskLogStateMap(): SnapshotStateMap<String, String> = taskLogMap

    override fun setUpdatingYtdlp(updating: Boolean) {
        mutableIsUpdatingYtdlp.value = updating
        if (updating) {
            synchronized(stateLock) {
                taskStateMap.entries
                    .filter { (_, state) -> state.downloadState is DownloadState.Cancelable }
                    .forEach { (task, _) -> task.cancelImpl(CancelReason.Update) }
            }
        } else {
            doYourWork()
        }
    }

    override fun hasActiveTasks(): Boolean =
        synchronized(stateLock) { taskStateMap.countRunning() > 0 }

    override fun enqueue(task: Task) {
        synchronized(stateLock) {
            taskStateMap[task] =
                Task.State(Idle, null, Task.ViewState(url = task.url, title = task.url))
            retryCountMap.remove(task.id)
        }
    }

    override fun enqueue(task: Task, state: Task.State) {
        synchronized(stateLock) {
            taskStateMap[task] = state
            retryCountMap.remove(task.id)
        }
    }

    /**
     * Noted the caller is responsible for stopping the [task] before removing it
     *
     * @return true if the task was removed
     */
    override fun remove(task: Task): Boolean =
        synchronized(stateLock) {
            val removed = taskStateMap.remove(task) != null
            if (removed) {
                taskLogMap.remove(task.id)
                retryCountMap.remove(task.id)
            }
            removed
        }

    override fun cancel(task: Task): Boolean =
        synchronized(stateLock) { task.cancelImpl(CancelReason.User) }

    override fun cancelAll(): Int =
        synchronized(stateLock) {
            var count = 0
            taskStateMap.entries
                .filter { (_, s) ->
                    s.downloadState is DownloadState.Cancelable ||
                        s.downloadState == Idle ||
                        s.downloadState == ReadyWithInfo
                }
                .map { it.key }
                .forEach { task -> if (task.cancelImpl(CancelReason.User)) count++ }
            count
        }

    override fun pauseTask(task: Task): Boolean =
        synchronized(stateLock) { task.cancelImpl(CancelReason.Paused) }

    override fun pausePlaylist(playlistUrl: String): Int =
        synchronized(stateLock) {
            var count = 0
            taskStateMap.entries
                .filter { (task, s) ->
                    matchesPlaylistUrl(task, s, playlistUrl) &&
                        (s.downloadState is DownloadState.Cancelable ||
                            s.downloadState == Idle ||
                            s.downloadState == ReadyWithInfo)
                }
                .map { it.key }
                .forEach { task -> if (task.cancelImpl(CancelReason.Paused)) count++ }
            count
        }

    override fun resumePlaylist(playlistUrl: String): Int {
        var count = 0
        synchronized(stateLock) {
            taskStateMap.entries
                .filter { (task, s) ->
                    val ds = s.downloadState
                    matchesPlaylistUrl(task, s, playlistUrl) &&
                        ds is Canceled &&
                        ds.reason != CancelReason.Update
                }
                .map { it.key }
                .forEach { task ->
                    retryCountMap[task.id] = 0
                    task.restartImpl()
                    count++
                }
        }
        if (count > 0) doYourWork()
        return count
    }

    override fun pauseAll(): Int =
        synchronized(stateLock) {
            var count = 0
            taskStateMap.entries
                .filter { (_, s) ->
                    s.downloadState is DownloadState.Cancelable ||
                        s.downloadState == Idle ||
                        s.downloadState == ReadyWithInfo
                }
                .map { it.key }
                .forEach { task -> if (task.cancelImpl(CancelReason.Paused)) count++ }
            count
        }

    override fun resumeAllPaused(): Int {
        var count = 0
        synchronized(stateLock) {
            taskStateMap.entries
                .filter { (_, s) ->
                    val ds = s.downloadState
                    ds is Canceled &&
                        (ds.reason == CancelReason.Paused || ds.reason == CancelReason.Network)
                }
                .map { it.key }
                .forEach { task ->
                    retryCountMap[task.id] = 0
                    task.restartImpl()
                    count++
                }
        }
        if (count > 0) doYourWork()
        return count
    }

    override fun setAllowMeteredOnce(allow: Boolean) {
        allowMeteredThisSession = allow
        if (allow) {
            resumeNetworkPaused()
        }
    }

    override fun pauseForNetwork(): Int =
        synchronized(stateLock) {
            var count = 0
            taskStateMap.entries
                .filter { (_, s) ->
                    s.downloadState is DownloadState.Cancelable ||
                        s.downloadState == Idle ||
                        s.downloadState == ReadyWithInfo
                }
                .map { it.key }
                .forEach { task -> if (task.cancelImpl(CancelReason.Network)) count++ }
            count
        }

    override fun resumeNetworkPaused(): Int {
        var count = 0
        synchronized(stateLock) {
            taskStateMap.entries
                .filter { (_, s) ->
                    val ds = s.downloadState
                    ds is Canceled && ds.reason == CancelReason.Network
                }
                .map { it.key }
                .forEach { task ->
                    retryCountMap[task.id] = 0
                    task.restartImpl()
                    count++
                }
        }
        if (count > 0) doYourWork()
        return count
    }

    override fun restart(task: Task) {
        synchronized(stateLock) {
            retryCountMap[task.id] = 0
            task.restartImpl()
        }
        doYourWork()
    }

    override fun resumeAllRetryable(): Int {
        var count = 0
        synchronized(stateLock) {
            taskStateMap.entries
                .filter { (_, s) -> s.downloadState is DownloadState.Restartable }
                .map { it.key }
                .forEach { task ->
                    retryCountMap[task.id] = 0
                    task.restartImpl()
                    count++
                }
        }
        if (count > 0) doYourWork()
        return count
    }

    override fun clearCompleted(): Int =
        synchronized(stateLock) {
            val targets =
                taskStateMap.entries
                    .filter { (_, s) -> s.downloadState is Completed }
                    .map { it.key }
            targets.forEach { task ->
                taskStateMap.remove(task)
                taskLogMap.remove(task.id)
                retryCountMap.remove(task.id)
            }
            targets.size
        }

    override fun clearCanceledAndError(): Int =
        synchronized(stateLock) {
            val targets =
                taskStateMap.entries
                    .filter { (_, s) -> s.downloadState is Canceled || s.downloadState is Error }
                    .map { it.key }
            targets.forEach { task ->
                taskStateMap.remove(task)
                taskLogMap.remove(task.id)
                retryCountMap.remove(task.id)
            }
            targets.size
        }

    override fun refreshQueue() {
        doYourWork()
    }

    private var Task.state: Task.State
        get() = taskStateMap[this]!!
        set(value) {
            taskStateMap[this] = value
        }

    private var Task.downloadState: DownloadState
        get() = synchronized(stateLock) { taskStateMap[this]?.downloadState ?: Idle }
        set(value) {
            synchronized(stateLock) {
                val prevState = taskStateMap[this] ?: return
                taskStateMap[this] = prevState.copy(downloadState = value)
            }
        }

    private var Task.info: VideoInfo?
        get() = synchronized(stateLock) { taskStateMap[this]?.videoInfo }
        set(value) {
            synchronized(stateLock) {
                val prevState = taskStateMap[this] ?: return
                taskStateMap[this] = prevState.copy(videoInfo = value)
            }
        }

    private var Task.viewState: Task.ViewState
        get() = synchronized(stateLock) { taskStateMap[this]?.viewState ?: Task.ViewState() }
        set(value) {
            synchronized(stateLock) {
                val prevState = taskStateMap[this] ?: return
                taskStateMap[this] = prevState.copy(viewState = value)
            }
        }

    private val Task.notificationId: Int
        get() = id.hashCode()

    private fun appendLog(taskId: String, line: String) {
        if (line.isBlank()) return
        synchronized(stateLock) {
            val prev = taskLogMap[taskId].orEmpty()
            val combined = if (prev.isEmpty()) line else "$prev\n$line"
            val trimmed =
                if (combined.length > MAX_LOG_CHARS) {
                    val lines = combined.lineSequence().toList()
                    lines.takeLast(MAX_LOG_LINES).joinToString("\n").takeLast(MAX_LOG_CHARS)
                } else {
                    combined
                }
            taskLogMap[taskId] = trimmed
        }
    }

    private fun matchesPlaylistUrl(
        task: Task,
        state: Task.State,
        targetPlaylistUrl: String,
    ): Boolean {
        if (task.type !is TypeInfo.Playlist) return false
        val rawKey = state.viewState.playlistUrl.ifBlank { task.url }
        if (rawKey == targetPlaylistUrl || task.url == targetPlaylistUrl) return true
        val canonicalTarget =
            PlaylistDownloadTracker.canonicalizeUrl(targetPlaylistUrl, keepListParam = true)
        val canonicalTask = PlaylistDownloadTracker.canonicalizeUrl(rawKey, keepListParam = true)
        return canonicalTarget != null && canonicalTask == canonicalTarget
    }

    private fun nextExecutionIdLocked(taskId: String): String = "${taskId}_ex_${++executionSeq}"

    private fun Task.isOwnedBy(execId: String): Boolean =
        synchronized(stateLock) {
            val cancelable = taskStateMap[this]?.downloadState as? DownloadState.Cancelable
            cancelable?.taskId == execId
        }

    private fun Task.updateStateIfOwned(
        execId: String,
        transform: (Task.State) -> Task.State,
    ): Boolean =
        synchronized(stateLock) {
            val current = taskStateMap[this] ?: return false
            val cancelable = current.downloadState as? DownloadState.Cancelable ?: return false
            if (cancelable.taskId != execId) return false
            taskStateMap[this] = transform(current)
            true
        }

    private suspend fun findDuplicateMatch(
        task: Task,
        videoInfo: VideoInfo,
    ): PlaylistDownloadTracker.PlaylistEntryMatch? {
        val prefs = task.preferences
        if (
            prefs.forceRedownload ||
                prefs.privateMode ||
                prefs.splitByChapter ||
                prefs.videoClips.isNotEmpty()
        ) {
            return null
        }
        if (task.type is TypeInfo.Playlist && !PLAYLIST_SKIP_DOWNLOADED.getBoolean()) {
            return null
        }
        val history =
            runCatching { DatabaseUtil.getDownloadHistoryList() }.getOrDefault(emptyList())
        val queueSnapshot = synchronized(stateLock) { taskStateMap.toMap() }
        return PlaylistDownloadTracker.findExistingFileForVideoInfo(
            context = appContext,
            videoInfo = videoInfo,
            history = history,
            queue = queueSnapshot,
            customTitle = prefs.newTitle,
            excludeTaskId = task.id,
            extractAudio = prefs.extractAudio,
        )
    }

    /** Processes pending tasks up to configured concurrency, prioritizing downloads. */
    private fun doYourWork() {
        if (mutableIsUpdatingYtdlp.value) return
        val maxConcurrency = MAX_CONCURRENCY.getInt().coerceIn(1, 5)
        val jobsToStart = mutableListOf<Job>()
        synchronized(stateLock) {
            val runningCount = taskStateMap.countRunning()
            val availableSlots = (maxConcurrency - runningCount).coerceAtLeast(0)
            if (availableSlots == 0) return
            taskStateMap.entries
                .sortedBy { (_, state) -> state.downloadState }
                .filter { (_, state) ->
                    state.downloadState == ReadyWithInfo || state.downloadState == Idle
                }
                .take(availableSlots)
                .map { it.key to it.value.downloadState }
                .forEach { (task, ds) ->
                    val job =
                        when (ds) {
                            Idle ->
                                if (task.type is TypeInfo.CustomCommand)
                                    task.createExecuteJobLocked()
                                else task.createFetchInfoJobLocked()
                            ReadyWithInfo ->
                                if (task.type is TypeInfo.CustomCommand)
                                    task.createExecuteJobLocked()
                                else task.createDownloadJobLocked()
                            else -> null
                        }
                    if (job != null) jobsToStart.add(job)
                }
        }
        jobsToStart.forEach { it.start() }
    }

    private fun isNonRetryableError(throwable: Throwable): Boolean {
        val msg = throwable.message.orEmpty()
        return msg.contains(appContext.getString(R.string.download_archive_error)) ||
            msg.contains("Unsupported URL", ignoreCase = true) ||
            msg.contains("Video unavailable", ignoreCase = true) ||
            msg.contains("Private video", ignoreCase = true)
    }

    private fun Task.createFetchInfoJobLocked(): Job? {
        val currentState = taskStateMap[this] ?: return null
        if (currentState.downloadState != Idle) return null
        val execId = nextExecutionIdLocked(id)
        val task = this
        val taskInfo = task.type
        val currentView = currentState.viewState
        val directEntryUrl =
            when {
                taskInfo !is TypeInfo.Playlist -> url
                currentView.url.startsWith("http") -> currentView.url
                taskInfo.entryId.isNotBlank() &&
                    (url.contains("youtube.com", ignoreCase = true) ||
                        url.contains("youtu.be", ignoreCase = true)) ->
                    "https://www.youtube.com/watch?v=${taskInfo.entryId}"
                else -> url
            }
        val playlistIndex =
            if (taskInfo is TypeInfo.Playlist && directEntryUrl == url) taskInfo.index else null
        val playlistTitle =
            if (taskInfo is TypeInfo.Playlist) {
                taskInfo.playlistTitle.ifBlank { currentView.playlistTitle }
            } else {
                currentView.playlistTitle
            }
        val playlistUrl =
            if (taskInfo is TypeInfo.Playlist) currentView.playlistUrl.ifBlank { url } else ""

        appendLog(id, "[Seal] Fetching media info: $directEntryUrl")

        val job =
            scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                val jobRef = coroutineContext[Job]
                while (isOwnedBy(execId) && jobRef?.isActive != false) {
                    var result =
                        DownloadUtil.fetchVideoInfoFromUrl(
                            url = directEntryUrl,
                            playlistIndex = playlistIndex,
                            preferences = preferences,
                            taskKey = execId,
                        )
                    // Fallback to playlist + index if direct entry URL lookup fails for playlist
                    // items
                    if (
                        result.isFailure &&
                            isOwnedBy(execId) &&
                            taskInfo is TypeInfo.Playlist &&
                            directEntryUrl != url &&
                            result.exceptionOrNull() !is YoutubeDL.CanceledException
                    ) {
                        appendLog(id, "[Seal] Fallback to playlist index #${taskInfo.index}")
                        result =
                            DownloadUtil.fetchVideoInfoFromUrl(
                                url = url,
                                playlistIndex = taskInfo.index,
                                preferences = preferences,
                                taskKey = execId,
                            )
                    }
                    if (!isOwnedBy(execId) || jobRef?.isActive == false) return@launch
                    result
                        .onSuccess { fetchedInfo ->
                            retryCountMap.remove(id)
                            val updatedViewState =
                                Task.ViewState.fromVideoInfo(
                                    info = fetchedInfo,
                                    playlistTitle =
                                        playlistTitle.ifBlank {
                                            fetchedInfo.playlist
                                                ?.takeUnless { it == "NA" }
                                                .orEmpty()
                                        },
                                    playlistUrl = playlistUrl,
                                )
                            val duplicate = findDuplicateMatch(task, fetchedInfo)
                            if (duplicate != null) {
                                appendLog(
                                    id,
                                    "[Seal] Skipping already downloaded (${duplicate.source}): ${duplicate.matchedPath ?: fetchedInfo.title}",
                                )
                                updateStateIfOwned(execId) { cur ->
                                    cur.copy(
                                        downloadState = Completed(duplicate.matchedPath),
                                        videoInfo = fetchedInfo,
                                        viewState = updatedViewState,
                                    )
                                }
                                return@launch
                            }
                            updateStateIfOwned(execId) { cur ->
                                cur.copy(
                                    downloadState = ReadyWithInfo,
                                    videoInfo = fetchedInfo,
                                    viewState = updatedViewState,
                                )
                            }
                            return@launch
                        }
                        .onFailure { throwable ->
                            if (
                                throwable is YoutubeDL.CanceledException ||
                                    !isOwnedBy(execId) ||
                                    jobRef?.isActive == false
                            ) {
                                return@launch
                            }
                            appendLog(id, "[Error] ${throwable.stackTraceToString()}")
                            val maxRetries = AUTO_RETRY_COUNT.getInt().coerceIn(0, 3)
                            val attempt = synchronized(stateLock) { retryCountMap[id] ?: 0 }
                            if (attempt < maxRetries && !isNonRetryableError(throwable)) {
                                synchronized(stateLock) { retryCountMap[id] = attempt + 1 }
                                val backoffMs = 2_000L * (1 shl attempt)
                                appendLog(
                                    id,
                                    "[Seal] Auto-retry fetch (${attempt + 1}/$maxRetries) in ${backoffMs / 1000}s...",
                                )
                                delay(backoffMs)
                            } else {
                                val applied =
                                    updateStateIfOwned(execId) { cur ->
                                        cur.copy(
                                            downloadState =
                                                Error(
                                                    throwable = throwable,
                                                    action = FetchInfo,
                                                    errorMessage =
                                                        throwable.localizedMessage
                                                            ?: throwable.message
                                                            ?: throwable.toString(),
                                                )
                                        )
                                    }
                                if (applied) {
                                    NotificationUtil.notifyError(
                                        title = viewState.title.ifBlank { url },
                                        textId = R.string.fetch_info_error_msg,
                                        notificationId = notificationId,
                                        report = throwable.stackTraceToString(),
                                    )
                                }
                                return@launch
                            }
                        }
                }
            }
        taskStateMap[this] =
            currentState.copy(downloadState = FetchingInfo(job = job, taskId = execId))
        return job
    }

    private fun Task.createDownloadJobLocked(): Job? {
        val currentState = taskStateMap[this] ?: return null
        val currentInfo = currentState.videoInfo ?: return null
        if (currentState.downloadState != ReadyWithInfo) return null
        val execId = nextExecutionIdLocked(id)
        val task = this
        val currentView = currentState.viewState
        val resolvedPlaylistTitle =
            if (type is TypeInfo.Playlist) {
                type.playlistTitle.ifBlank { currentView.playlistTitle }
            } else {
                currentView.playlistTitle
            }
        val resolvedPlaylistUrl =
            if (type is TypeInfo.Playlist) currentView.playlistUrl.ifBlank { url } else ""

        appendLog(id, "[Seal] Starting download: ${currentInfo.title}")

        val job =
            scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                val jobRef = coroutineContext[Job]
                if (!isOwnedBy(execId) || jobRef?.isActive == false) return@launch

                if (preferences.formatIdString.isEmpty()) {
                    val duplicate = findDuplicateMatch(task, currentInfo)
                    if (duplicate != null) {
                        appendLog(
                            id,
                            "[Seal] Skipping already downloaded (${duplicate.source}): ${duplicate.matchedPath ?: currentInfo.title}",
                        )
                        updateStateIfOwned(execId) { cur ->
                            cur.copy(downloadState = Completed(duplicate.matchedPath))
                        }
                        return@launch
                    }
                }

                while (isOwnedBy(execId) && jobRef?.isActive != false) {
                    DownloadUtil.downloadVideo(
                            videoInfo = currentInfo,
                            taskId = execId,
                            downloadPreferences = preferences,
                            playlistTitle = resolvedPlaylistTitle,
                            playlistUrlMetadata = resolvedPlaylistUrl,
                            progressCallback = { progressPercentage, _, text ->
                                appendLog(id, text)
                                val progress = progressPercentage / 100f
                                val updated =
                                    updateStateIfOwned(execId) { cur ->
                                        val preState = cur.downloadState
                                        if (preState is Running) {
                                            cur.copy(
                                                downloadState =
                                                    preState.copy(
                                                        progress = progress,
                                                        progressText = text,
                                                    )
                                            )
                                        } else {
                                            cur
                                        }
                                    }
                                if (updated) {
                                    NotificationUtil.notifyProgress(
                                        notificationId = notificationId,
                                        progress = progressPercentage.toInt(),
                                        text = text,
                                        title = viewState.title,
                                        taskId = id,
                                    )
                                }
                            },
                        )
                        .onSuccess { pathList ->
                            if (!isOwnedBy(execId) || jobRef?.isActive == false) return@launch
                            retryCountMap.remove(id)
                            updateStateIfOwned(execId) { cur ->
                                cur.copy(downloadState = Completed(pathList.firstOrNull()))
                            }

                            val text =
                                appContext.getString(
                                    if (pathList.isEmpty()) R.string.status_completed
                                    else R.string.download_finish_notification
                                )
                            FileUtil.createIntentForOpeningFile(pathList.firstOrNull()).run {
                                NotificationUtil.finishNotification(
                                    notificationId,
                                    title = viewState.title,
                                    text = text,
                                    intent =
                                        if (this != null)
                                            PendingIntent.getActivity(
                                                appContext,
                                                0,
                                                this,
                                                PendingIntent.FLAG_IMMUTABLE,
                                            )
                                        else null,
                                )
                            }
                            return@launch
                        }
                        .onFailure { throwable ->
                            if (
                                throwable is YoutubeDL.CanceledException ||
                                    !isOwnedBy(execId) ||
                                    jobRef?.isActive == false
                            ) {
                                return@launch
                            }
                            appendLog(id, "[Error] ${throwable.stackTraceToString()}")
                            val maxRetries = AUTO_RETRY_COUNT.getInt().coerceIn(0, 3)
                            val attempt = synchronized(stateLock) { retryCountMap[id] ?: 0 }
                            if (attempt < maxRetries && !isNonRetryableError(throwable)) {
                                synchronized(stateLock) { retryCountMap[id] = attempt + 1 }
                                val backoffMs = 2_000L * (1 shl attempt)
                                val retryMsg =
                                    appContext.getString(
                                        R.string.retrying_attempt,
                                        attempt + 1,
                                        maxRetries,
                                    )
                                appendLog(id, "[Seal] $retryMsg")
                                updateStateIfOwned(execId) { cur ->
                                    val preState = cur.downloadState
                                    if (preState is Running) {
                                        cur.copy(
                                            downloadState =
                                                preState.copy(
                                                    progress = -1f,
                                                    progressText = retryMsg,
                                                )
                                        )
                                    } else {
                                        cur
                                    }
                                }
                                delay(backoffMs)
                            } else {
                                val applied =
                                    updateStateIfOwned(execId) { cur ->
                                        cur.copy(
                                            downloadState =
                                                Error(
                                                    throwable = throwable,
                                                    action = Download,
                                                    errorMessage =
                                                        throwable.localizedMessage
                                                            ?: throwable.message
                                                            ?: throwable.toString(),
                                                )
                                        )
                                    }
                                if (applied) {
                                    NotificationUtil.notifyError(
                                        title = viewState.title.ifBlank { url },
                                        textId = R.string.download_error_msg,
                                        notificationId = notificationId,
                                        report = throwable.stackTraceToString(),
                                    )
                                }
                                return@launch
                            }
                        }
                }
            }
        taskStateMap[this] = currentState.copy(downloadState = Running(job = job, taskId = execId))
        return job
    }

    private fun Task.cancelImpl(reason: CancelReason = CancelReason.User): Boolean {
        val currentState = taskStateMap[this] ?: return false
        when (val preState = currentState.downloadState) {
            is DownloadState.Cancelable -> {
                val killed = YoutubeDL.destroyProcessById(preState.taskId)
                preState.job.cancel()
                val progress = if (preState is Running) preState.progress else null
                NotificationUtil.cancelNotification(notificationId)
                taskStateMap[this] =
                    currentState.copy(
                        downloadState =
                            Canceled(action = preState.action, progress = progress, reason = reason)
                    )
                Log.d(TAG, "Canceled task $id (process killed=$killed, reason=$reason)")
                return true
            }
            Idle -> {
                taskStateMap[this] =
                    currentState.copy(downloadState = Canceled(action = FetchInfo, reason = reason))
            }
            ReadyWithInfo -> {
                taskStateMap[this] =
                    currentState.copy(downloadState = Canceled(action = Download, reason = reason))
            }
            else -> {
                return false
            }
        }
        return true
    }

    private fun Task.restartImpl() {
        val currentState = taskStateMap[this] ?: return
        NotificationUtil.cancelNotification(notificationId)
        when (val preState = currentState.downloadState) {
            is DownloadState.Restartable -> {
                val (nextDownloadState, nextInfo) =
                    if (type is TypeInfo.CustomCommand) {
                        Idle to null
                    } else {
                        when (preState.action) {
                            Download -> {
                                val keepExistingInfo =
                                    preState is Canceled && currentState.videoInfo != null
                                if (keepExistingInfo) {
                                    ReadyWithInfo to currentState.videoInfo
                                } else {
                                    Idle to null
                                }
                            }
                            FetchInfo -> Idle to null
                        }
                    }
                taskStateMap[this] =
                    currentState.copy(downloadState = nextDownloadState, videoInfo = nextInfo)
            }
            else -> {
                Log.w(TAG, "Ignoring restart on non-restartable state $preState")
            }
        }
    }

    /**
     * Execute a custom command task
     *
     * @see Task.TypeInfo.CustomCommand
     */
    private fun Task.createExecuteJobLocked(): Job? {
        val currentState = taskStateMap[this] ?: return null
        if (currentState.downloadState != Idle) return null
        val cmdType = type as? TypeInfo.CustomCommand ?: return null
        val execId = nextExecutionIdLocked(id)
        val template = cmdType.template
        appendLog(id, "[Seal] Executing template \"${template.name}\" on: $url")

        val job =
            scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                val jobRef = coroutineContext[Job]
                if (!isOwnedBy(execId) || jobRef?.isActive == false) return@launch
                DownloadUtil.executeCustomCommandTask(url, execId, template, preferences) {
                        progressPercentage,
                        _,
                        text ->
                        appendLog(id, text)
                        val progress = progressPercentage / 100f
                        val updated =
                            updateStateIfOwned(execId) { cur ->
                                val preState = cur.downloadState
                                if (preState is Running) {
                                    cur.copy(
                                        downloadState =
                                            preState.copy(progress = progress, progressText = text)
                                    )
                                } else {
                                    cur
                                }
                            }
                        if (updated) {
                            NotificationUtil.makeNotificationForCustomCommand(
                                notificationId = notificationId,
                                taskId = id,
                                progress = progressPercentage.toInt(),
                                templateName = template.name,
                                taskUrl = url,
                                text = text,
                            )
                        }
                    }
                    .onFailure { throwable ->
                        if (
                            throwable is YoutubeDL.CanceledException ||
                                !isOwnedBy(execId) ||
                                jobRef?.isActive == false
                        ) {
                            return@onFailure
                        }
                        appendLog(id, "[Error] ${throwable.stackTraceToString()}")
                        val applied =
                            updateStateIfOwned(execId) { cur ->
                                cur.copy(
                                    downloadState =
                                        Error(
                                            throwable = throwable,
                                            action = FetchInfo,
                                            errorMessage =
                                                throwable.localizedMessage
                                                    ?: throwable.message
                                                    ?: throwable.toString(),
                                        )
                                )
                            }
                        if (applied) {
                            NotificationUtil.notifyError(
                                title = viewState.title.ifBlank { template.name },
                                textId = R.string.download_error_msg,
                                notificationId = notificationId,
                                report = throwable.stackTraceToString(),
                            )
                        }
                    }
                    .onSuccess { response ->
                        if (!isOwnedBy(execId) || jobRef?.isActive == false) return@onSuccess
                        if (response.out.isNotBlank()) appendLog(id, response.out)
                        if (response.err.isNotBlank()) appendLog(id, response.err)
                        updateStateIfOwned(execId) { cur ->
                            cur.copy(downloadState = Completed(null))
                        }

                        val text = appContext.getString(R.string.status_completed)

                        NotificationUtil.finishNotification(
                            notificationId = notificationId,
                            title = viewState.title.ifBlank { template.name },
                            text = text,
                            intent = null,
                        )
                    }
            }
        taskStateMap[this] = currentState.copy(downloadState = Running(job = job, taskId = execId))
        return job
    }
}
