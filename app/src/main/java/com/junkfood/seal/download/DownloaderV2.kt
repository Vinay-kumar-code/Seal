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
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.MAX_CONCURRENCY
import com.junkfood.seal.util.NotificationUtil
import com.junkfood.seal.util.PreferenceUtil
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.PreferenceUtil.getInt
import com.junkfood.seal.util.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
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
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (PreferenceUtil.isNetworkAvailableForDownload()) {
                            resumeNetworkPaused()
                        }
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        val isValidated =
                            networkCapabilities.hasCapability(
                                NetworkCapabilities.NET_CAPABILITY_INTERNET
                            )
                        val isUnmetered =
                            networkCapabilities.hasCapability(
                                NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                            )
                        if (!isValidated || (!isUnmetered && !CELLULAR_DOWNLOAD.getBoolean())) {
                            pauseForNetwork()
                        } else {
                            resumeNetworkPaused()
                        }
                    }

                    override fun onLost(network: Network) {
                        val active = cm.activeNetwork
                        val caps = active?.let { cm.getNetworkCapabilities(it) }
                        if (
                            caps == null ||
                                (!caps.hasCapability(
                                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                                ) && !CELLULAR_DOWNLOAD.getBoolean())
                        ) {
                            pauseForNetwork()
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
                                Canceled(action = FetchInfo)
                            }
                            is Running -> {
                                Canceled(action = Download, progress = preState.progress)
                            }
                            ReadyWithInfo -> {
                                Canceled(action = Download, progress = null)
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

    /** Processes pending tasks up to configured concurrency, prioritizing downloads. */
    private fun doYourWork() {
        if (mutableIsUpdatingYtdlp.value) return
        val maxConcurrency = MAX_CONCURRENCY.getInt().coerceIn(1, 5)
        val tasksToStart =
            synchronized(stateLock) {
                val runningCount = taskStateMap.countRunning()
                val availableSlots = (maxConcurrency - runningCount).coerceAtLeast(0)
                if (availableSlots == 0) {
                    emptyList()
                } else {
                    taskStateMap.entries
                        .sortedBy { (_, state) -> state.downloadState }
                        .filter { (_, state) ->
                            state.downloadState == ReadyWithInfo || state.downloadState == Idle
                        }
                        .take(availableSlots)
                        .map { it.key to it.value.downloadState }
                }
            }

        tasksToStart.forEach { (task, ds) ->
            when (ds) {
                Idle -> task.prepare()
                ReadyWithInfo -> task.download()
                else -> {}
            }
        }
    }

    private fun Task.prepare() {
        if (downloadState != Idle) return
        if (type is TypeInfo.CustomCommand) {
            execute()
        } else {
            fetchInfo()
        }
    }

    private fun isNonRetryableError(throwable: Throwable): Boolean {
        val msg = throwable.message.orEmpty()
        return msg.contains(appContext.getString(R.string.download_archive_error)) ||
            msg.contains("Unsupported URL", ignoreCase = true) ||
            msg.contains("Video unavailable", ignoreCase = true) ||
            msg.contains("Private video", ignoreCase = true)
    }

    private fun Task.fetchInfo() {
        if (downloadState != Idle) return
        val task = this
        val taskInfo = task.type
        val currentView = viewState
        val directEntryUrl =
            if (taskInfo is TypeInfo.Playlist && currentView.url.startsWith("http")) {
                currentView.url
            } else {
                url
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

        scope
            .launch(Dispatchers.Default) {
                val jobRef = coroutineContext[kotlinx.coroutines.Job]
                while (true) {
                    var result =
                        DownloadUtil.fetchVideoInfoFromUrl(
                            url = directEntryUrl,
                            playlistIndex = playlistIndex,
                            preferences = preferences,
                            taskKey = id,
                        )
                    // Fallback to playlist + index if direct entry URL lookup fails for playlist
                    // items
                    if (
                        result.isFailure &&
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
                                taskKey = id,
                            )
                    }
                    result
                        .onSuccess { fetchedInfo ->
                            retryCountMap.remove(id)
                            info = fetchedInfo
                            downloadState = ReadyWithInfo
                            viewState =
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
                            return@launch
                        }
                        .onFailure { throwable ->
                            if (
                                throwable is YoutubeDL.CanceledException ||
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
                                task.downloadState =
                                    Error(
                                        throwable = throwable,
                                        action = FetchInfo,
                                        errorMessage =
                                            throwable.localizedMessage
                                                ?: throwable.message
                                                ?: throwable.toString(),
                                    )
                                NotificationUtil.notifyError(
                                    title = viewState.title.ifBlank { url },
                                    textId = R.string.fetch_info_error_msg,
                                    notificationId = notificationId,
                                    report = throwable.stackTraceToString(),
                                )
                                return@launch
                            }
                        }
                }
            }
            .also { job -> downloadState = FetchingInfo(job = job, taskId = id) }
    }

    private fun Task.download() {
        val currentInfo = info
        if (downloadState != ReadyWithInfo || currentInfo == null) return
        if (type is TypeInfo.CustomCommand) {
            execute()
            return
        }
        val currentView = viewState
        val resolvedPlaylistTitle =
            if (type is TypeInfo.Playlist) {
                type.playlistTitle.ifBlank { currentView.playlistTitle }
            } else {
                currentView.playlistTitle
            }
        val resolvedPlaylistUrl =
            if (type is TypeInfo.Playlist) currentView.playlistUrl.ifBlank { url } else ""

        appendLog(id, "[Seal] Starting download: ${currentInfo.title}")

        scope
            .launch(Dispatchers.Default) {
                val jobRef = coroutineContext[kotlinx.coroutines.Job]
                while (true) {
                    DownloadUtil.downloadVideo(
                            videoInfo = currentInfo,
                            taskId = id,
                            downloadPreferences = preferences,
                            playlistTitle = resolvedPlaylistTitle,
                            playlistUrlMetadata = resolvedPlaylistUrl,
                            progressCallback = { progressPercentage, _, text ->
                                appendLog(id, text)
                                val progress = progressPercentage / 100f
                                synchronized(stateLock) {
                                    when (
                                        val preState = taskStateMap[this@download]?.downloadState
                                    ) {
                                        is Running -> {
                                            taskStateMap[this@download] =
                                                taskStateMap[this@download]!!.copy(
                                                    downloadState =
                                                        preState.copy(
                                                            progress = progress,
                                                            progressText = text,
                                                        )
                                                )
                                            NotificationUtil.notifyProgress(
                                                notificationId = notificationId,
                                                progress = progressPercentage.toInt(),
                                                text = text,
                                                title = viewState.title,
                                                taskId = id,
                                            )
                                        }
                                        else -> {}
                                    }
                                }
                            },
                        )
                        .onSuccess { pathList ->
                            retryCountMap.remove(id)
                            downloadState = Completed(pathList.firstOrNull())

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
                                synchronized(stateLock) {
                                    val preState = taskStateMap[this@download]?.downloadState
                                    if (preState is Running) {
                                        taskStateMap[this@download] =
                                            taskStateMap[this@download]!!.copy(
                                                downloadState =
                                                    preState.copy(
                                                        progress = -1f,
                                                        progressText = retryMsg,
                                                    )
                                            )
                                    }
                                }
                                delay(backoffMs)
                            } else {
                                downloadState =
                                    Error(
                                        throwable = throwable,
                                        action = Download,
                                        errorMessage =
                                            throwable.localizedMessage
                                                ?: throwable.message
                                                ?: throwable.toString(),
                                    )
                                NotificationUtil.notifyError(
                                    title = viewState.title.ifBlank { url },
                                    textId = R.string.download_error_msg,
                                    notificationId = notificationId,
                                    report = throwable.stackTraceToString(),
                                )
                                return@launch
                            }
                        }
                }
            }
            .also { job -> downloadState = Running(job = job, taskId = id) }
    }

    private fun Task.cancelImpl(reason: CancelReason = CancelReason.User): Boolean {
        when (val preState = downloadState) {
            is DownloadState.Cancelable -> {
                val killed = YoutubeDL.destroyProcessById(preState.taskId)
                preState.job.cancel()
                val progress = if (preState is Running) preState.progress else null
                NotificationUtil.cancelNotification(notificationId)
                downloadState =
                    Canceled(action = preState.action, progress = progress, reason = reason)
                Log.d(TAG, "Canceled task $id (process killed=$killed, reason=$reason)")
                return true
            }
            Idle -> {
                downloadState = Canceled(action = FetchInfo, reason = reason)
            }
            ReadyWithInfo -> {
                downloadState = Canceled(action = Download, reason = reason)
            }
            else -> {
                return false
            }
        }
        return true
    }

    private fun Task.restartImpl() {
        when (val preState = downloadState) {
            is DownloadState.Restartable -> {
                downloadState =
                    if (type is TypeInfo.CustomCommand) {
                        Idle
                    } else {
                        when (preState.action) {
                            Download -> if (info != null) ReadyWithInfo else Idle
                            FetchInfo -> Idle
                        }
                    }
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
    private fun Task.execute() {
        if (downloadState != Idle) return
        val cmdType = type as? TypeInfo.CustomCommand ?: return
        val template = cmdType.template
        appendLog(id, "[Seal] Executing template \"${template.name}\" on: $url")

        scope
            .launch {
                DownloadUtil.executeCustomCommandTask(url, id, template, preferences) {
                        progressPercentage,
                        _,
                        text ->
                        appendLog(id, text)
                        val progress = progressPercentage / 100f
                        synchronized(stateLock) {
                            when (val preState = taskStateMap[this@execute]?.downloadState) {
                                is Running -> {
                                    taskStateMap[this@execute] =
                                        taskStateMap[this@execute]!!.copy(
                                            downloadState =
                                                preState.copy(
                                                    progress = progress,
                                                    progressText = text,
                                                )
                                        )
                                    NotificationUtil.makeNotificationForCustomCommand(
                                        notificationId = notificationId,
                                        taskId = id,
                                        progress = progressPercentage.toInt(),
                                        templateName = template.name,
                                        taskUrl = url,
                                        text = text,
                                    )
                                }
                                else -> {}
                            }
                        }
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            return@onFailure
                        }
                        appendLog(id, "[Error] ${throwable.stackTraceToString()}")
                        downloadState =
                            Error(
                                throwable = throwable,
                                action = FetchInfo,
                                errorMessage =
                                    throwable.localizedMessage
                                        ?: throwable.message
                                        ?: throwable.toString(),
                            )
                        NotificationUtil.notifyError(
                            title = viewState.title.ifBlank { template.name },
                            textId = R.string.download_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
                    .onSuccess { response ->
                        if (response.out.isNotBlank()) appendLog(id, response.out)
                        if (response.err.isNotBlank()) appendLog(id, response.err)
                        downloadState = Completed(null)

                        val text = appContext.getString(R.string.status_completed)

                        NotificationUtil.finishNotification(
                            notificationId = notificationId,
                            title = viewState.title.ifBlank { template.name },
                            text = text,
                            intent = null,
                        )
                    }
            }
            .also { downloadState = Running(job = it, taskId = id) }
    }
}
