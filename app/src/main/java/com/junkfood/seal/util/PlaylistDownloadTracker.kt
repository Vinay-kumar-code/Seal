package com.junkfood.seal.util

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.junkfood.seal.App
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.Task.DownloadState
import com.junkfood.seal.download.Task.TypeInfo
import com.junkfood.seal.util.FileUtil.getArchiveFile
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Tracks which entries in a playlist are already downloaded, queued, or failed/canceled. */
object PlaylistDownloadTracker {

    enum class PlaylistEntryStatus {
        NotDownloaded,
        InQueue,
        FailedOrCanceled,
        Downloaded;

        val isAlreadyDownloaded: Boolean
            get() = this == Downloaded

        val isPendingOrDownloaded: Boolean
            get() = this == Downloaded || this == InQueue
    }

    enum class MatchSource {
        QueueActive,
        QueueCompleted,
        QueueFailedOrCanceled,
        HistoryById,
        HistoryByUrl,
        HistoryByTitle,
        LocalFileById,
        LocalFileByTitle,
        ArchiveFile,
    }

    data class PlaylistEntryMatch(
        val status: PlaylistEntryStatus,
        val source: MatchSource? = null,
        val matchedPath: String? = null,
    )

    data class LocalMediaFile(
        val path: String,
        val fileName: String,
        val bracketedId: String?,
        val normalizedStem: String,
    )

    data class DownloadSnapshot(
        val history: List<DownloadedVideoInfo> = emptyList(),
        val queue: Map<Task, Task.State> = emptyMap(),
        val localFiles: List<LocalMediaFile> = emptyList(),
        val archiveIds: Set<String> = emptySet(),
        val fileExists: (String) -> Boolean = { true },
    ) {
        private val existingHistory by lazy {
            history.filter { it.videoPath.isBlank() || fileExists(it.videoPath) }
        }

        private val historyById: Map<String, DownloadedVideoInfo> by lazy {
            buildMap {
                existingHistory.forEach { info ->
                    info.videoId.takeIf { it.isNotBlank() }?.let { putIfAbsent(it, info) }
                    extractVideoIdFromUrl(info.videoUrl)?.let { putIfAbsent(it, info) }
                    extractBracketedId(info.videoPath)?.let { putIfAbsent(it, info) }
                }
            }
        }

        private val historyByUrl: Map<String, DownloadedVideoInfo> by lazy {
            buildMap {
                existingHistory.forEach { info ->
                    canonicalizeUrl(info.videoUrl)?.let { putIfAbsent(it, info) }
                }
            }
        }

        private val historyByTitle: Map<String, DownloadedVideoInfo> by lazy {
            buildMap {
                existingHistory.forEach { info ->
                    val normalized = normalizeTitle(info.videoTitle)
                    if (isReliableTitleKey(normalized)) {
                        putIfAbsent(normalized, info)
                    }
                }
            }
        }

        private val localFileById: Map<String, LocalMediaFile> by lazy {
            buildMap {
                localFiles.forEach { file ->
                    file.bracketedId?.takeIf { it.isNotBlank() }?.let { putIfAbsent(it, file) }
                }
            }
        }

        private val localFileByStem: Map<String, LocalMediaFile> by lazy {
            buildMap {
                localFiles.forEach { file ->
                    if (isReliableTitleKey(file.normalizedStem)) {
                        putIfAbsent(file.normalizedStem, file)
                    }
                }
            }
        }

        internal fun matchEntry(
            entry: PlaylistEntry,
            entryIndex1Based: Int,
            playlistUrl: String?,
        ): PlaylistEntryMatch {
            val entryId = entry.id?.takeIf { it.isNotBlank() } ?: extractVideoIdFromUrl(entry.url)
            val canonicalEntryUrl = canonicalizeUrl(entry.url)
            val normalizedEntryTitle = normalizeTitle(entry.title)
            val canonicalPlaylistUrl = canonicalizeUrl(playlistUrl, keepListParam = true)

            // 1. Check active / queued / completed tasks in current queue
            var failedMatch: PlaylistEntryMatch? = null
            var completedQueueMatch: PlaylistEntryMatch? = null

            for ((task, state) in queue) {
                if (
                    !matchesTask(
                        task,
                        state,
                        entryId,
                        canonicalEntryUrl,
                        entryIndex1Based,
                        canonicalPlaylistUrl,
                    )
                ) {
                    continue
                }
                when (val ds = state.downloadState) {
                    DownloadState.Idle,
                    is DownloadState.FetchingInfo,
                    DownloadState.ReadyWithInfo,
                    is DownloadState.Running -> {
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.InQueue,
                            source = MatchSource.QueueActive,
                        )
                    }

                    is DownloadState.Completed -> {
                        val path = ds.filePath
                        if (path.isNullOrBlank() || fileExists(path)) {
                            completedQueueMatch =
                                PlaylistEntryMatch(
                                    status = PlaylistEntryStatus.Downloaded,
                                    source = MatchSource.QueueCompleted,
                                    matchedPath = path,
                                )
                        }
                    }

                    is DownloadState.Error,
                    is DownloadState.Canceled -> {
                        if (failedMatch == null) {
                            failedMatch =
                                PlaylistEntryMatch(
                                    status = PlaylistEntryStatus.FailedOrCanceled,
                                    source = MatchSource.QueueFailedOrCanceled,
                                )
                        }
                    }
                }
            }

            if (completedQueueMatch != null) return completedQueueMatch

            // 2. Check database download history (only files that still exist)
            if (!entryId.isNullOrBlank()) {
                historyById[entryId]?.let {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.HistoryById,
                        matchedPath = it.videoPath,
                    )
                }
            }
            if (!canonicalEntryUrl.isNullOrBlank()) {
                historyByUrl[canonicalEntryUrl]?.let {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.HistoryByUrl,
                        matchedPath = it.videoPath,
                    )
                }
            }
            if (isReliableTitleKey(normalizedEntryTitle)) {
                historyByTitle[normalizedEntryTitle]?.let {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.HistoryByTitle,
                        matchedPath = it.videoPath,
                    )
                }
            }

            // 3. Check local media files on disk (handles Private Mode or external/imported files)
            if (!entryId.isNullOrBlank()) {
                localFileById[entryId]?.let {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.LocalFileById,
                        matchedPath = it.path,
                    )
                }
            }
            if (isReliableTitleKey(normalizedEntryTitle)) {
                localFileByStem[normalizedEntryTitle]?.let {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.LocalFileByTitle,
                        matchedPath = it.path,
                    )
                }
            }

            // 4. Check yt-dlp download archive IDs
            if (!entryId.isNullOrBlank() && archiveIds.contains(entryId)) {
                return PlaylistEntryMatch(
                    status = PlaylistEntryStatus.Downloaded,
                    source = MatchSource.ArchiveFile,
                )
            }

            // 5. Fallback to queue failed/canceled or not downloaded
            return failedMatch ?: PlaylistEntryMatch(status = PlaylistEntryStatus.NotDownloaded)
        }

        private fun matchesTask(
            task: Task,
            state: Task.State,
            entryId: String?,
            canonicalEntryUrl: String?,
            entryIndex1Based: Int,
            canonicalPlaylistUrl: String?,
        ): Boolean {
            val viewId =
                state.viewState.videoId.ifBlank { extractVideoIdFromUrl(state.viewState.url) }
            if (!entryId.isNullOrBlank()) {
                if (task.type is TypeInfo.Playlist && task.type.entryId == entryId) return true
                if (viewId == entryId) return true
            }
            if (!canonicalEntryUrl.isNullOrBlank()) {
                if (canonicalizeUrl(state.viewState.url) == canonicalEntryUrl) return true
                if (canonicalizeUrl(task.url) == canonicalEntryUrl) return true
            }
            if (
                task.type is TypeInfo.Playlist &&
                    task.type.index == entryIndex1Based &&
                    !canonicalPlaylistUrl.isNullOrBlank() &&
                    canonicalizeUrl(task.url, keepListParam = true) == canonicalPlaylistUrl
            ) {
                return true
            }
            return false
        }
    }

    private const val MEDIA_EXT_IGNORE_PATTERN = "(png|jpe?g|webp|srt|vtt|ass|lrc|part|ytdl|tmp)$"
    private val mediaIgnoreRegex = Regex("\\.$MEDIA_EXT_IGNORE_PATTERN", RegexOption.IGNORE_CASE)
    private val trailingIdRegex = Regex("""\[([A-Za-z0-9_-]{5,32})\]$""")
    private val bracketedIdRegex = Regex("""\[([A-Za-z0-9_-]{5,32})\]""")
    private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")
    private val bilibiliIdRegex = Regex("""/(BV[A-Za-z0-9]{10}|av\d+)""")
    private val youtubePathIdRegex = Regex("""/(?:shorts|live|embed|v)/([A-Za-z0-9_-]{6,})""")

    fun evaluatePlaylist(
        playlistResult: PlaylistResult,
        snapshot: DownloadSnapshot,
    ): Map<Int, PlaylistEntryMatch> {
        val entries = playlistResult.entries.orEmpty()
        val playlistUrl = playlistResult.originalUrl ?: playlistResult.webpageUrl
        return entries
            .mapIndexed { zeroIndex, entry ->
                val index = zeroIndex + 1
                index to snapshot.matchEntry(entry, index, playlistUrl)
            }
            .toMap()
    }

    /**
     * Returns 1-based playlist indices that have NOT yet been downloaded (or optionally skips
     * active queue items too).
     */
    fun selectUndownloadedIndices(
        playlistResult: PlaylistResult,
        matches: Map<Int, PlaylistEntryMatch>,
        skipInQueue: Boolean = true,
    ): List<Int> {
        val entries = playlistResult.entries.orEmpty()
        return entries.indices
            .map { it + 1 }
            .filter { index ->
                val status = matches[index]?.status ?: PlaylistEntryStatus.NotDownloaded
                when (status) {
                    PlaylistEntryStatus.Downloaded -> false
                    PlaylistEntryStatus.InQueue -> !skipInQueue
                    PlaylistEntryStatus.FailedOrCanceled,
                    PlaylistEntryStatus.NotDownloaded -> true
                }
            }
    }

    fun findExistingDownloadForUrl(
        url: String,
        history: List<DownloadedVideoInfo>,
        fileExists: (String) -> Boolean = { true },
    ): DownloadedVideoInfo? {
        val existing = history.filter { it.videoPath.isBlank() || fileExists(it.videoPath) }
        val targetId = extractVideoIdFromUrl(url)
        val canonicalTarget = canonicalizeUrl(url)
        return existing.firstOrNull { info ->
            val infoId = info.videoId.ifBlank { extractVideoIdFromUrl(info.videoUrl) }
            (!targetId.isNullOrBlank() && infoId == targetId) ||
                (!canonicalTarget.isNullOrBlank() &&
                    canonicalizeUrl(info.videoUrl) == canonicalTarget)
        }
    }

    fun extractVideoIdFromUrl(rawUrl: String?): String? {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return null
        return runCatching {
                val uri = URI(url)
                val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
                val path = uri.path.orEmpty()
                val queryParams = parseQueryParams(uri.rawQuery)

                if (host.contains("youtu.be")) {
                    val seg = path.trim('/').substringBefore('/')
                    if (seg.isNotBlank()) return@runCatching seg
                }
                if (host.contains("youtube.com") || host.contains("music.youtube.com")) {
                    queryParams["v"]
                        ?.firstOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let {
                            return@runCatching it
                        }
                    youtubePathIdRegex.find(path)?.groupValues?.getOrNull(1)?.let {
                        return@runCatching it
                    }
                }
                if (host.contains("bilibili.com")) {
                    bilibiliIdRegex.find(path)?.groupValues?.getOrNull(1)?.let {
                        return@runCatching it
                    }
                }
                queryParams["v"]?.firstOrNull()?.takeIf { it.isNotBlank() }
            }
            .getOrNull()
    }

    fun canonicalizeUrl(rawUrl: String?, keepListParam: Boolean = false): String? {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return null
        return runCatching {
                val uri = URI(url)
                val host =
                    uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.removePrefix("m.")
                        ?: return@runCatching url
                val path = uri.path?.trimEnd('/') ?: ""
                val queryParams = parseQueryParams(uri.rawQuery)

                // Normalize youtu.be/<id> into youtube.com/watch?v=<id>
                if (host == "youtu.be") {
                    val vid = path.trim('/').substringBefore('/')
                    if (vid.isNotBlank()) return@runCatching "youtube.com/watch?v=$vid"
                }

                if (host.endsWith("youtube.com")) {
                    val v = queryParams["v"]?.firstOrNull()
                    if (!v.isNullOrBlank()) {
                        val list = if (keepListParam) queryParams["list"]?.firstOrNull() else null
                        return@runCatching if (!list.isNullOrBlank()) {
                            "youtube.com/watch?v=$v&list=$list"
                        } else {
                            "youtube.com/watch?v=$v"
                        }
                    }
                    val list = queryParams["list"]?.firstOrNull()
                    if (path == "/playlist" && !list.isNullOrBlank()) {
                        return@runCatching "youtube.com/playlist?list=$list"
                    }
                }

                val trackingKeys =
                    setOf("si", "feature", "pp", "utm_source", "utm_medium", "utm_campaign")
                val filtered =
                    queryParams
                        .filterKeys { key ->
                            key !in trackingKeys &&
                                (keepListParam || (key != "list" && key != "index"))
                        }
                        .entries
                        .sortedBy { it.key }
                        .flatMap { (k, values) -> values.map { "$k=$it" } }
                        .joinToString("&")

                if (filtered.isNotEmpty()) "$host$path?$filtered" else "$host$path"
            }
            .getOrElse { url }
    }

    fun normalizeTitle(rawTitle: String?, stripExtension: Boolean = false): String {
        var working = rawTitle?.trim().orEmpty()
        if (working.isEmpty()) return ""
        if (stripExtension) {
            working = working.substringBeforeLast('.', working)
        }
        working = working.replace(trailingIdRegex, "").trim()
        return working.replace(nonWordRegex, " ").trim().lowercase(Locale.ROOT)
    }

    fun extractBracketedId(pathOrName: String?): String? {
        if (pathOrName.isNullOrBlank()) return null
        val stem =
            pathOrName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
        return trailingIdRegex.find(stem)?.groupValues?.getOrNull(1)
            ?: bracketedIdRegex.findAll(stem).lastOrNull()?.groupValues?.getOrNull(1)
    }

    fun parseArchiveIds(archiveContent: String): Set<String> =
        archiveContent
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val parts = line.split(Regex("\\s+"))
                parts.lastOrNull()?.takeIf { it.isNotBlank() }
            }
            .toSet()

    fun buildDownloadSnapshot(
        context: Context,
        history: List<DownloadedVideoInfo>,
        queue: Map<Task, Task.State>,
        playlistTitle: String? = null,
    ): DownloadSnapshot {
        val searchDirs =
            listOfNotNull(
                    App.videoDownloadDir,
                    App.audioDownloadDir,
                    App.privateDownloadDir,
                    playlistTitle
                        ?.takeIf { it.isNotBlank() }
                        ?.let { File(App.videoDownloadDir, it).absolutePath },
                    playlistTitle
                        ?.takeIf { it.isNotBlank() }
                        ?.let { File(App.audioDownloadDir, it).absolutePath },
                )
                .distinct()

        val localFiles = scanLocalDirectories(searchDirs)
        val archiveIds =
            if (DOWNLOAD_ARCHIVE.getBoolean()) {
                runCatching { parseArchiveIds(context.getArchiveFile().readText()) }
                    .getOrDefault(emptySet())
            } else {
                emptySet()
            }

        return DownloadSnapshot(
            history = history,
            queue = queue,
            localFiles = localFiles,
            archiveIds = archiveIds,
            fileExists = { path -> pathExists(context, path) },
        )
    }

    private fun scanLocalDirectories(dirs: List<String>): List<LocalMediaFile> {
        val seenPaths = HashSet<String>()
        val results = mutableListOf<LocalMediaFile>()
        dirs.forEach { dirPath ->
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory) return@forEach
            runCatching {
                dir.walkTopDown()
                    .maxDepth(4)
                    .filter { file ->
                        file.isFile &&
                            !file.isHidden &&
                            !file.absolutePath.contains("${File.separator}tmp${File.separator}") &&
                            !mediaIgnoreRegex.containsMatchIn(file.name)
                    }
                    .forEach { file ->
                        if (seenPaths.add(file.absolutePath)) {
                            results.add(
                                LocalMediaFile(
                                    path = file.absolutePath,
                                    fileName = file.name,
                                    bracketedId = extractBracketedId(file.name),
                                    normalizedStem =
                                        normalizeTitle(file.name, stripExtension = true),
                                )
                            )
                        }
                    }
            }
        }
        return results
    }

    fun pathExists(context: Context, path: String): Boolean {
        if (path.isBlank()) return false
        if (path.startsWith("content://")) {
            return runCatching {
                    val uri = Uri.parse(path)
                    DocumentsContract.isDocumentUri(context, uri) &&
                        context.contentResolver
                            .query(
                                uri,
                                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                                null,
                                null,
                                null,
                            )
                            ?.use { it.moveToFirst() } == true
                }
                .getOrDefault(false)
        }
        return File(path).exists()
    }

    private fun isReliableTitleKey(normalized: String): Boolean = normalized.length >= 3

    private fun parseQueryParams(rawQuery: String?): Map<String, List<String>> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, MutableList<String>>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            val key =
                runCatching {
                        URLDecoder.decode(if (idx >= 0) pair.substring(0, idx) else pair, "UTF-8")
                    }
                    .getOrNull() ?: return@forEach
            val value =
                runCatching {
                        URLDecoder.decode(if (idx >= 0) pair.substring(idx + 1) else "", "UTF-8")
                    }
                    .getOrNull() ?: ""
            result.getOrPut(key) { mutableListOf() }.add(value)
        }
        return result
    }
}
