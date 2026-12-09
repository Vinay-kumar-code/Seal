package com.junkfood.seal.util

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.junkfood.seal.App
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.Task.DownloadState
import com.junkfood.seal.download.Task.TypeInfo
import com.junkfood.seal.util.FileUtil.getArchiveFile
import com.junkfood.seal.util.FileUtil.sanitizeFileName
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.PreferenceUtil.getString
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
        LocalFileBySize,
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
        val sizeBytes: Long = 0L,
    ) {
        val stemWithoutIndex: String
            get() = stripLeadingTrackIndex(normalizedStem)
    }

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

        private val localFileByStemNoIndex: Map<String, LocalMediaFile> by lazy {
            buildMap {
                localFiles.forEach { file ->
                    val stripped = file.stemWithoutIndex
                    if (isReliableTitleKey(stripped)) {
                        putIfAbsent(stripped, file)
                    }
                }
            }
        }

        private val localFileByExactSize: Map<Long, LocalMediaFile> by lazy {
            buildMap {
                localFiles.forEach { file ->
                    if (file.sizeBytes >= MIN_RELIABLE_SIZE_MATCH_BYTES) {
                        putIfAbsent(file.sizeBytes, file)
                    }
                }
            }
        }

        internal fun findLocalFileByTitle(
            rawTitle: String?,
            stripExtension: Boolean = false,
            extractAudio: Boolean? = null,
        ): LocalMediaFile? {
            val normalized = normalizeTitle(rawTitle, stripExtension = stripExtension)
            if (!isReliableTitleKey(normalized)) return null

            localFileByStem[normalized]
                ?.takeIf { isMediaKindCompatible(it.path, extractAudio) }
                ?.let {
                    return it
                }
            localFileByStemNoIndex[normalized]
                ?.takeIf { isMediaKindCompatible(it.path, extractAudio) }
                ?.let {
                    return it
                }

            val noIndex = stripLeadingTrackIndex(normalized)
            if (noIndex != normalized && isReliableTitleKey(noIndex)) {
                localFileByStem[noIndex]
                    ?.takeIf { isMediaKindCompatible(it.path, extractAudio) }
                    ?.let {
                        return it
                    }
                localFileByStemNoIndex[noIndex]
                    ?.takeIf { isMediaKindCompatible(it.path, extractAudio) }
                    ?.let {
                        return it
                    }
            }

            // Fallback scan when multiple files share stem (e.g., .mp3 and .mp4) or long truncated
            // titles
            for (file in localFiles) {
                if (!isMediaKindCompatible(file.path, extractAudio)) continue
                if (file.normalizedStem == noIndex || file.stemWithoutIndex == noIndex) {
                    return file
                }
                if (noIndex.length >= 16) {
                    val candidates =
                        if (file.stemWithoutIndex != file.normalizedStem) {
                            listOf(file.normalizedStem, file.stemWithoutIndex)
                        } else {
                            listOf(file.normalizedStem)
                        }
                    for (candidate in candidates) {
                        if (candidate.length < 12) continue
                        val prefixMatch =
                            noIndex.startsWith(candidate) || candidate.startsWith(noIndex)
                        if (!prefixMatch) continue
                        val minLen = min(noIndex.length, candidate.length)
                        val maxLen = max(noIndex.length, candidate.length)
                        val shorter = if (noIndex.length <= candidate.length) noIndex else candidate
                        val longer = if (noIndex.length > candidate.length) noIndex else candidate
                        if (
                            longer.length > shorter.length &&
                                shorter.last().isDigit() &&
                                longer[shorter.length].isDigit()
                        ) {
                            continue
                        }
                        val ratioOk = minLen * 100 / maxLen >= 80
                        val truncatedFilenameOk =
                            candidate.length >= 40 && noIndex.startsWith(candidate)
                        if (ratioOk || truncatedFilenameOk) {
                            return file
                        }
                    }
                }
            }
            return null
        }

        internal fun findLocalFileByVideoSize(
            videoInfo: VideoInfo,
            normalizedTitle: String,
            extractAudio: Boolean? = null,
        ): LocalMediaFile? {
            val exactCandidates = linkedSetOf<Long>()
            videoInfo.fileSize
                ?.toLong()
                ?.takeIf { it >= MIN_RELIABLE_SIZE_MATCH_BYTES }
                ?.let { exactCandidates.add(it) }
            val exactRequestedSum =
                videoInfo.requestedDownloads
                    ?.takeIf { it.isNotEmpty() && it.all { dl -> (dl.fileSize ?: 0.0) > 0.0 } }
                    ?.sumOf { (it.fileSize ?: 0.0).toLong() } ?: 0L
            if (exactRequestedSum >= MIN_RELIABLE_SIZE_MATCH_BYTES) {
                exactCandidates.add(exactRequestedSum)
            }
            val exactFormatSum =
                videoInfo.requestedFormats
                    ?.takeIf { it.isNotEmpty() && it.all { fmt -> (fmt.fileSize ?: 0.0) > 0.0 } }
                    ?.sumOf { (it.fileSize ?: 0.0).toLong() } ?: 0L
            if (exactFormatSum >= MIN_RELIABLE_SIZE_MATCH_BYTES) {
                exactCandidates.add(exactFormatSum)
            }

            for (expectedSize in exactCandidates) {
                localFiles
                    .firstOrNull {
                        it.sizeBytes == expectedSize && isMediaKindCompatible(it.path, extractAudio)
                    }
                    ?.let {
                        return it
                    }
            }

            // If approximate size closely matches AND meaningful title words overlap, count as
            // match
            val approxCandidates =
                linkedSetOf<Long>().apply {
                    videoInfo.fileSizeApprox
                        ?.toLong()
                        ?.takeIf { it >= MIN_APPROX_SIZE_MATCH_BYTES }
                        ?.let { add(it) }
                    val approxDlSum =
                        videoInfo.requestedDownloads?.sumOf {
                            (it.fileSize ?: it.fileSizeApprox ?: 0.0).toLong()
                        } ?: 0L
                    if (approxDlSum >= MIN_APPROX_SIZE_MATCH_BYTES) add(approxDlSum)
                    val approxFmtSum =
                        videoInfo.requestedFormats?.sumOf {
                            (it.fileSize ?: it.fileSizeApprox ?: 0.0).toLong()
                        } ?: 0L
                    if (approxFmtSum >= MIN_APPROX_SIZE_MATCH_BYTES) add(approxFmtSum)
                }

            if (approxCandidates.isEmpty() || !isReliableTitleKey(normalizedTitle)) return null
            val titleTokens = significantWords(normalizedTitle)
            if (titleTokens.isEmpty()) return null

            for (approxSize in approxCandidates) {
                val tolerance = max(64_000L, approxSize / 50L) // ~2%
                val match =
                    localFiles.firstOrNull { file ->
                        file.sizeBytes >= MIN_APPROX_SIZE_MATCH_BYTES &&
                            isMediaKindCompatible(file.path, extractAudio) &&
                            abs(file.sizeBytes - approxSize) <= tolerance &&
                            significantWords(file.stemWithoutIndex).any { it in titleTokens }
                    }
                if (match != null) return match
            }
            return null
        }

        internal fun matchVideoInfo(
            videoInfo: VideoInfo,
            customTitle: String = "",
            excludeTaskId: String? = null,
            checkArchive: Boolean = true,
            extractAudio: Boolean? = null,
        ): PlaylistEntryMatch? {
            val videoId = videoInfo.id.trim()
            val webpageCanonical = canonicalizeUrl(videoInfo.webpageUrl ?: videoInfo.originalUrl)
            val effectiveTitle = customTitle.ifBlank { videoInfo.title }
            val normalizedTitle = normalizeTitle(effectiveTitle)

            // 1. Completed task in queue (excluding the current task)
            for ((task, state) in queue) {
                if (excludeTaskId != null && task.id == excludeTaskId) continue
                val ds = state.downloadState
                if (ds !is DownloadState.Completed) continue
                val path = ds.filePath
                if (!path.isNullOrBlank() && !fileExists(path)) continue
                if (!isMediaKindCompatible(path, extractAudio)) continue
                val sameId = videoId.isNotBlank() && state.viewState.videoId == videoId
                val sameUrl =
                    !webpageCanonical.isNullOrBlank() &&
                        canonicalizeUrl(state.viewState.url) == webpageCanonical
                if (sameId || sameUrl) {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.QueueCompleted,
                        matchedPath = path,
                    )
                }
            }

            // 2. Existing history records on disk
            if (videoId.isNotBlank()) {
                existingHistory
                    .firstOrNull {
                        (it.videoId == videoId ||
                            extractVideoIdFromUrl(it.videoUrl) == videoId ||
                            extractBracketedId(it.videoPath) == videoId) &&
                            isMediaKindCompatible(it.videoPath, extractAudio)
                    }
                    ?.let {
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.Downloaded,
                            source = MatchSource.HistoryById,
                            matchedPath = it.videoPath,
                        )
                    }
            }
            if (!webpageCanonical.isNullOrBlank()) {
                existingHistory
                    .firstOrNull {
                        canonicalizeUrl(it.videoUrl) == webpageCanonical &&
                            isMediaKindCompatible(it.videoPath, extractAudio)
                    }
                    ?.let {
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.Downloaded,
                            source = MatchSource.HistoryByUrl,
                            matchedPath = it.videoPath,
                        )
                    }
            }
            if (isReliableTitleKey(normalizedTitle)) {
                existingHistory
                    .firstOrNull {
                        normalizeTitle(it.videoTitle) == normalizedTitle &&
                            isMediaKindCompatible(it.videoPath, extractAudio)
                    }
                    ?.let {
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.Downloaded,
                            source = MatchSource.HistoryByTitle,
                            matchedPath = it.videoPath,
                        )
                    }
            }

            // 3. Scanned local files by ID, filename/title (fuzzy/truncated/normalized), and byte
            // size
            if (videoId.isNotBlank()) {
                localFiles
                    .firstOrNull {
                        it.bracketedId == videoId && isMediaKindCompatible(it.path, extractAudio)
                    }
                    ?.let {
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.Downloaded,
                            source = MatchSource.LocalFileById,
                            matchedPath = it.path,
                        )
                    }
            }
            findLocalFileByTitle(effectiveTitle, extractAudio = extractAudio)?.let {
                return PlaylistEntryMatch(
                    status = PlaylistEntryStatus.Downloaded,
                    source = MatchSource.LocalFileByTitle,
                    matchedPath = it.path,
                )
            }
            videoInfo.fulltitle
                ?.takeIf { it.isNotBlank() && it != effectiveTitle }
                ?.let { fullTitle ->
                    findLocalFileByTitle(fullTitle, extractAudio = extractAudio)?.let {
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.Downloaded,
                            source = MatchSource.LocalFileByTitle,
                            matchedPath = it.path,
                        )
                    }
                }
            videoInfo.filename
                ?.takeIf { it.isNotBlank() }
                ?.let { rawFilename ->
                    findLocalFileByTitle(
                            rawFilename,
                            stripExtension = true,
                            extractAudio = extractAudio,
                        )
                        ?.let {
                            return PlaylistEntryMatch(
                                status = PlaylistEntryStatus.Downloaded,
                                source = MatchSource.LocalFileByTitle,
                                matchedPath = it.path,
                            )
                        }
                }
            findLocalFileByVideoSize(videoInfo, normalizedTitle, extractAudio = extractAudio)?.let {
                return PlaylistEntryMatch(
                    status = PlaylistEntryStatus.Downloaded,
                    source = MatchSource.LocalFileBySize,
                    matchedPath = it.path,
                )
            }

            // 4. Renamed file matching any historical size for the same video ID/URL
            history.forEach { info ->
                val sameVideo =
                    (videoId.isNotBlank() && info.videoId == videoId) ||
                        (!webpageCanonical.isNullOrBlank() &&
                            canonicalizeUrl(info.videoUrl) == webpageCanonical)
                if (sameVideo && info.fileSize >= MIN_RELIABLE_SIZE_MATCH_BYTES) {
                    localFiles
                        .firstOrNull {
                            it.sizeBytes == info.fileSize &&
                                isMediaKindCompatible(it.path, extractAudio)
                        }
                        ?.let { local ->
                            return PlaylistEntryMatch(
                                status = PlaylistEntryStatus.Downloaded,
                                source = MatchSource.LocalFileBySize,
                                matchedPath = local.path,
                            )
                        }
                }
            }

            // 5. Archive file
            if (checkArchive && videoId.isNotBlank() && archiveIds.contains(videoId)) {
                return PlaylistEntryMatch(
                    status = PlaylistEntryStatus.Downloaded,
                    source = MatchSource.ArchiveFile,
                )
            }

            return null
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

            // 3. Check local media files on disk (handles Private Mode, renamed/moved, or external
            // files)
            if (!entryId.isNullOrBlank()) {
                localFileById[entryId]?.let {
                    return PlaylistEntryMatch(
                        status = PlaylistEntryStatus.Downloaded,
                        source = MatchSource.LocalFileById,
                        matchedPath = it.path,
                    )
                }
            }
            findLocalFileByTitle(entry.title)?.let {
                return PlaylistEntryMatch(
                    status = PlaylistEntryStatus.Downloaded,
                    source = MatchSource.LocalFileByTitle,
                    matchedPath = it.path,
                )
            }

            // 3b. Check if a known history entry for this video still exists under a new name with
            // exact file size
            history.forEach { info ->
                val sameEntry =
                    (!entryId.isNullOrBlank() && info.videoId == entryId) ||
                        (!canonicalEntryUrl.isNullOrBlank() &&
                            canonicalizeUrl(info.videoUrl) == canonicalEntryUrl)
                if (sameEntry && info.fileSize >= MIN_RELIABLE_SIZE_MATCH_BYTES) {
                    localFileByExactSize[info.fileSize]?.let { local ->
                        return PlaylistEntryMatch(
                            status = PlaylistEntryStatus.Downloaded,
                            source = MatchSource.LocalFileBySize,
                            matchedPath = local.path,
                        )
                    }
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

    private const val MIN_RELIABLE_SIZE_MATCH_BYTES = 100_000L
    private const val MIN_APPROX_SIZE_MATCH_BYTES = 500_000L
    private const val MEDIA_EXT_IGNORE_PATTERN =
        "(png|jpe?g|webp|srt|vtt|ass|lrc|part|part-frag\\d+|ytdl|tmp|temp|aria2)$"
    private val mediaIgnoreRegex = Regex("\\.$MEDIA_EXT_IGNORE_PATTERN", RegexOption.IGNORE_CASE)
    private val trailingIdRegex = Regex("""\[([A-Za-z0-9_-]{5,32})\]$""")
    private val bracketedIdRegex = Regex("""\[([A-Za-z0-9_-]{5,32})\]""")
    private val combiningMarksRegex = Regex("""\p{M}+""")
    private val leadingTrackIndexRegex = Regex("""^0*\d{1,4}\s+(.{4,})$""")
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
        working =
            Normalizer.normalize(working, Normalizer.Form.NFKD).replace(combiningMarksRegex, "")
        return working.replace(nonWordRegex, " ").trim().lowercase(Locale.ROOT)
    }

    internal fun stripLeadingTrackIndex(normalizedTitle: String): String =
        leadingTrackIndexRegex.matchEntire(normalizedTitle)?.groupValues?.getOrNull(1)
            ?: normalizedTitle

    private fun significantWords(normalizedTitle: String): Set<String> =
        normalizedTitle.split(' ').filter { it.length >= 4 }.toSet()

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
        extraDirs: List<String> = emptyList(),
    ): DownloadSnapshot {
        val sanitizedPlaylistDir =
            playlistTitle?.takeIf { it.isNotBlank() }?.let { sanitizeFileName(it) }.orEmpty()
        val commandDir = runCatching { COMMAND_DIRECTORY.getString() }.getOrDefault("")

        val searchDirs =
            buildList {
                    add(App.videoDownloadDir)
                    add(App.audioDownloadDir)
                    add(App.privateDownloadDir)
                    if (commandDir.isNotBlank()) add(commandDir)
                    if (sanitizedPlaylistDir.isNotBlank()) {
                        add(File(App.videoDownloadDir, sanitizedPlaylistDir).absolutePath)
                        add(File(App.audioDownloadDir, sanitizedPlaylistDir).absolutePath)
                    }
                    playlistTitle
                        ?.takeIf { it.isNotBlank() }
                        ?.let { rawTitle ->
                            add(File(App.videoDownloadDir, rawTitle).absolutePath)
                            add(File(App.audioDownloadDir, rawTitle).absolutePath)
                        }
                    extraDirs.filter { it.isNotBlank() }.forEach { add(it) }
                }
                .distinct()

        val localFiles = buildList {
            addAll(scanLocalDirectories(searchDirs))
            val sdcardEnabled = runCatching { SDCARD_DOWNLOAD.getBoolean() }.getOrDefault(false)
            val sdcardUri = runCatching { SDCARD_URI.getString() }.getOrDefault("")
            if (sdcardEnabled && sdcardUri.isNotBlank()) {
                addAll(scanSafDirectory(context, sdcardUri))
            }
        }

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

    private val audioExtensions =
        setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "wma", "alac")

    internal fun isMediaKindCompatible(path: String?, extractAudio: Boolean?): Boolean {
        if (extractAudio == null || path.isNullOrBlank()) return true
        val fileName =
            if (path.startsWith("content://")) {
                path.substringAfterLast("%2F").substringAfterLast('/')
            } else {
                path.substringAfterLast('/').substringAfterLast('\\')
            }
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isBlank()) return true
        val isAudioFile = ext in audioExtensions
        val audioDir = runCatching { App.audioDownloadDir }.getOrNull()
        val videoDir = runCatching { App.videoDownloadDir }.getOrNull()
        return if (extractAudio) {
            isAudioFile || (audioDir != null && path.startsWith(audioDir))
        } else {
            !isAudioFile || (videoDir != null && path.startsWith(videoDir))
        }
    }

    fun findExistingFileForVideoInfo(
        context: Context,
        videoInfo: VideoInfo,
        history: List<DownloadedVideoInfo>,
        queue: Map<Task, Task.State> = emptyMap(),
        customTitle: String = "",
        extraDirs: List<String> = emptyList(),
        excludeTaskId: String? = null,
        extractAudio: Boolean? = null,
    ): PlaylistEntryMatch? {
        val playlistTitle = videoInfo.playlist?.takeUnless { it == "NA" }.orEmpty()
        val snapshot =
            buildDownloadSnapshot(
                context = context,
                history = history,
                queue = queue,
                playlistTitle = playlistTitle,
                extraDirs = extraDirs,
            )
        return snapshot.matchVideoInfo(
            videoInfo = videoInfo,
            customTitle = customTitle,
            excludeTaskId = excludeTaskId,
            checkArchive = DOWNLOAD_ARCHIVE.getBoolean(),
            extractAudio = extractAudio,
        )
    }

    internal fun scanLocalDirectories(dirs: List<String>): List<LocalMediaFile> {
        val seenPaths = HashSet<String>()
        val results = mutableListOf<LocalMediaFile>()
        dirs.forEach { dirPath ->
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory) return@forEach
            runCatching {
                dir.walkTopDown()
                    .onEnter { subDir ->
                        subDir == dir ||
                            (!subDir.isHidden &&
                                subDir.name != "tmp" &&
                                !subDir.name.startsWith("."))
                    }
                    .maxDepth(4)
                    .filter { file ->
                        file.isFile &&
                            !file.isHidden &&
                            !file.name.startsWith(".") &&
                            file.length() > 0L &&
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
                                    sizeBytes = file.length(),
                                )
                            )
                        }
                    }
            }
        }
        return results
    }

    private fun scanSafDirectory(context: Context, treeUriString: String): List<LocalMediaFile> {
        val results = mutableListOf<LocalMediaFile>()
        runCatching {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUriString)) ?: return results
            fun walk(dir: DocumentFile, depth: Int) {
                if (depth > 3) return
                dir.listFiles().forEach { child ->
                    val name = child.name ?: return@forEach
                    if (name.startsWith(".")) return@forEach
                    if (child.isDirectory) {
                        walk(child, depth + 1)
                    } else if (child.isFile) {
                        val size = child.length()
                        if (size > 0L && !mediaIgnoreRegex.containsMatchIn(name)) {
                            results.add(
                                LocalMediaFile(
                                    path = child.uri.toString(),
                                    fileName = name,
                                    bracketedId = extractBracketedId(name),
                                    normalizedStem = normalizeTitle(name, stripExtension = true),
                                    sizeBytes = size,
                                )
                            )
                        }
                    }
                }
            }
            walk(root, 0)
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
