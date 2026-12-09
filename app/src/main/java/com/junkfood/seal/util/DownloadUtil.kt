package com.junkfood.seal.util

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabase.OPEN_READONLY
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import androidx.annotation.CheckResult
import com.junkfood.seal.App
import com.junkfood.seal.App.Companion.audioDownloadDir
import com.junkfood.seal.App.Companion.context
import com.junkfood.seal.App.Companion.videoDownloadDir
import com.junkfood.seal.R
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.ui.page.settings.network.Cookie
import com.junkfood.seal.util.FileUtil.getArchiveFile
import com.junkfood.seal.util.FileUtil.getConfigFile
import com.junkfood.seal.util.FileUtil.getCookiesFile
import com.junkfood.seal.util.FileUtil.getExternalTempDir
import com.junkfood.seal.util.FileUtil.getFileName
import com.junkfood.seal.util.FileUtil.getFileSize
import com.junkfood.seal.util.FileUtil.getPrintedPathsFile
import com.junkfood.seal.util.FileUtil.getSdcardTempDir
import com.junkfood.seal.util.FileUtil.moveFilesToSdcard
import com.junkfood.seal.util.FileUtil.sanitizeFileName
import com.junkfood.seal.util.PreferenceUtil.COOKIE_HEADER
import com.junkfood.seal.util.PreferenceUtil.getBoolean
import com.junkfood.seal.util.PreferenceUtil.getInt
import com.junkfood.seal.util.PreferenceUtil.getString
import com.junkfood.seal.util.PreferenceUtil.updateBoolean
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object DownloadUtil {

    object CookieScheme {
        const val NAME = "name"
        const val VALUE = "value"
        const val SECURE = "is_secure"
        const val EXPIRY = "expires_utc"
        const val HOST = "host_key"
        const val PATH = "path"
    }

    private val jsonFormat = Json { ignoreUnknownKeys = true }

    private const val TAG = "DownloadUtil"

    const val BASENAME = "%(title).200B"

    const val EXTENSION = ".%(ext)s"

    private const val ID = "[%(id)s]"

    private const val CLIP_TIMESTAMP = "%(section_start)d-%(section_end)d"

    const val OUTPUT_TEMPLATE_DEFAULT = BASENAME + EXTENSION

    const val OUTPUT_TEMPLATE_ID = "$BASENAME $ID$EXTENSION"

    private const val OUTPUT_TEMPLATE_CLIPS = "$BASENAME [$CLIP_TIMESTAMP]$EXTENSION"

    private const val OUTPUT_TEMPLATE_CHAPTERS =
        "chapter:$BASENAME/%(section_number)d - %(section_title).200B$EXTENSION"

    private const val OUTPUT_TEMPLATE_SPLIT = "$BASENAME/$OUTPUT_TEMPLATE_DEFAULT"

    private const val PLAYLIST_TITLE_SUBDIRECTORY_PREFIX = "%(playlist)s/"

    private const val CROP_ARTWORK_COMMAND =
        """--ppa "ffmpeg: -c:v mjpeg -vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"""""

    @CheckResult
    fun getPlaylistOrVideoInfo(
        playlistURL: String,
        downloadPreferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<YoutubeDLInfo> =
        YoutubeDL.runCatching {
            ToastUtil.makeToastSuspend(context.getString(R.string.fetching_playlist_info))
            val request = YoutubeDLRequest(playlistURL)
            with(request) {
                //            addOption("--compat-options", "no-youtube-unavailable-videos")
                addOption("--flat-playlist")
                addOption("--dump-single-json")
                addOption("-o", BASENAME)
                addOption("-R", "2")
                addOption("--socket-timeout", "15")
                downloadPreferences.run {
                    if (extractAudio) {
                        addOption("-x")
                    }
                    applyFormatSorter(this, toFormatSorter())
                    if (proxy) {
                        enableProxy(proxyUrl)
                    }
                    if (forceIpv4) {
                        addOption("-4")
                    }
                    if (cookies) {
                        enableCookies(userAgentString)
                    }
                    if (restrictFilenames) {
                        addOption("--restrict-filenames")
                    }
                }
            }
            execute(request, playlistURL).out.run {
                val payload = extractJsonPayload(this)
                val playlistInfo = jsonFormat.decodeFromString<PlaylistResult>(payload)
                if (playlistInfo.type != "playlist") {
                    jsonFormat.decodeFromString<VideoInfo>(payload)
                } else playlistInfo
            }
        }

    private fun extractJsonPayload(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val jsonLine =
            trimmed
                .lineSequence()
                .map { it.trim() }
                .lastOrNull { it.startsWith("{") && it.endsWith("}") }
        if (jsonLine != null) return jsonLine
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            return trimmed.substring(firstBrace, lastBrace + 1)
        }
        return trimmed
    }

    @CheckResult
    private fun getVideoInfo(
        request: YoutubeDLRequest,
        taskKey: String? = null,
    ): Result<VideoInfo> =
        request.runCatching {
            val response: YoutubeDLResponse =
                YoutubeDL.getInstance().execute(request, taskKey, null)
            jsonFormat.decodeFromString(extractJsonPayload(response.out))
        }

    @CheckResult
    fun fetchVideoInfoFromUrl(
        url: String,
        playlistIndex: Int? = null,
        taskKey: String? = null,
        preferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<VideoInfo> {
        with(preferences) {
            val request =
                YoutubeDLRequest(url).apply {
                    addOption("-o", BASENAME)
                    if (restrictFilenames) {
                        addOption("--restrict-filenames")
                    }
                    if (extractAudio) {
                        addOption("-x")
                    }
                    applyFormatSorter(this@with, toFormatSorter())
                    if (cookies) {
                        enableCookies(userAgentString)
                    }
                    if (proxy) {
                        enableProxy(proxyUrl)
                    }
                    if (forceIpv4) {
                        addOption("-4")
                    }
                    /*            if (debug) {
                        addOption("-v")
                    }*/
                    if (autoSubtitle) {
                        addOption("--write-auto-subs")
                        if (!autoTranslatedSubtitles) {
                            addOption("--extractor-args", "youtube:skip=translated_subs")
                        }
                    }
                    if (playlistIndex != null) {
                        addOption("--playlist-items", playlistIndex)
                        addOption("--dump-json")
                    } else {
                        addOption("--dump-single-json")
                        addOption("--no-playlist")
                    }
                    addOption("-R", "3")
                    addOption("--socket-timeout", "15")
                }
            return getVideoInfo(request, taskKey)
        }
    }

    @Serializable
    data class DownloadPreferences(
        val extractAudio: Boolean,
        val createThumbnail: Boolean,
        val downloadPlaylist: Boolean,
        val subdirectoryExtractor: Boolean,
        val subdirectoryPlaylistTitle: Boolean,
        val commandDirectory: String,
        val downloadSubtitle: Boolean,
        val embedSubtitle: Boolean,
        val keepSubtitle: Boolean,
        val subtitleLanguage: String,
        val autoSubtitle: Boolean,
        val autoTranslatedSubtitles: Boolean,
        val convertSubtitle: Int,
        val concurrentFragments: Int,
        val sponsorBlock: Boolean,
        val sponsorBlockCategory: String,
        val cookies: Boolean,
        val aria2c: Boolean,
        val useCustomAudioPreset: Boolean,
        val audioFormat: Int,
        val audioQuality: Int,
        val convertAudio: Boolean,
        val formatSorting: Boolean,
        val sortingFields: String,
        val audioConvertFormat: Int,
        val videoFormat: Int,
        val formatIdString: String,
        val videoResolution: Int,
        val privateMode: Boolean,
        val rateLimit: Boolean,
        val maxDownloadRate: String,
        val privateDirectory: Boolean,
        val cropArtwork: Boolean,
        val sdcard: Boolean,
        val sdcardUri: String,
        val embedThumbnail: Boolean,
        val videoClips: List<VideoClip>,
        val splitByChapter: Boolean,
        val debug: Boolean,
        val proxy: Boolean,
        val proxyUrl: String,
        val newTitle: String,
        val userAgentString: String,
        val outputTemplate: String,
        val useDownloadArchive: Boolean,
        val embedMetadata: Boolean,
        val restrictFilenames: Boolean,
        val supportAv1HardwareDecoding: Boolean,
        val forceIpv4: Boolean,
        val mergeAudioStream: Boolean,
        val mergeToMkv: Boolean,
        val forceRedownload: Boolean = false,
    ) {
        companion object {
            val EMPTY =
                DownloadPreferences(
                    extractAudio = false,
                    createThumbnail = false,
                    downloadPlaylist = false,
                    subdirectoryExtractor = false,
                    subdirectoryPlaylistTitle = false,
                    commandDirectory = "",
                    downloadSubtitle = false,
                    embedSubtitle = false,
                    keepSubtitle = false,
                    subtitleLanguage = "",
                    autoSubtitle = false,
                    autoTranslatedSubtitles = false,
                    convertSubtitle = 0,
                    concurrentFragments = 0,
                    sponsorBlock = false,
                    sponsorBlockCategory = "",
                    cookies = false,
                    aria2c = false,
                    audioFormat = 0,
                    audioQuality = 0,
                    convertAudio = false,
                    formatSorting = false,
                    sortingFields = "",
                    audioConvertFormat = 0,
                    videoFormat = 0,
                    formatIdString = "",
                    videoResolution = 0,
                    privateMode = false,
                    rateLimit = false,
                    maxDownloadRate = "",
                    privateDirectory = false,
                    cropArtwork = false,
                    sdcard = false,
                    sdcardUri = "",
                    embedThumbnail = false,
                    videoClips = emptyList(),
                    splitByChapter = false,
                    debug = false,
                    proxy = false,
                    proxyUrl = "",
                    newTitle = "",
                    userAgentString = "",
                    outputTemplate = "",
                    useDownloadArchive = false,
                    embedMetadata = false,
                    restrictFilenames = false,
                    supportAv1HardwareDecoding = false,
                    forceIpv4 = false,
                    mergeAudioStream = false,
                    mergeToMkv = false,
                    useCustomAudioPreset = false,
                    forceRedownload = false,
                )

            fun createFromPreferences(): DownloadPreferences {
                val downloadSubtitle = SUBTITLE.getBoolean()
                val embedSubtitle = EMBED_SUBTITLE.getBoolean()
                return DownloadPreferences(
                    extractAudio = EXTRACT_AUDIO.getBoolean(),
                    createThumbnail = THUMBNAIL.getBoolean(),
                    downloadPlaylist = PLAYLIST.getBoolean(),
                    subdirectoryExtractor = SUBDIRECTORY_EXTRACTOR.getBoolean(),
                    subdirectoryPlaylistTitle = SUBDIRECTORY_PLAYLIST_TITLE.getBoolean(),
                    commandDirectory = COMMAND_DIRECTORY.getString(),
                    downloadSubtitle = downloadSubtitle,
                    embedSubtitle = embedSubtitle,
                    keepSubtitle = KEEP_SUBTITLE_FILES.getBoolean(),
                    subtitleLanguage = SUBTITLE_LANGUAGE.getString(),
                    autoSubtitle = AUTO_SUBTITLE.getBoolean(),
                    autoTranslatedSubtitles = AUTO_TRANSLATED_SUBTITLES.getBoolean(),
                    convertSubtitle = CONVERT_SUBTITLE.getInt(),
                    concurrentFragments = CONCURRENT.getInt(),
                    sponsorBlock = SPONSORBLOCK.getBoolean(),
                    sponsorBlockCategory = PreferenceUtil.getSponsorBlockCategories(),
                    cookies = COOKIES.getBoolean(),
                    aria2c = ARIA2C.getBoolean(),
                    useCustomAudioPreset = USE_CUSTOM_AUDIO_PRESET.getBoolean(),
                    audioFormat = AUDIO_FORMAT.getInt(),
                    audioQuality = AUDIO_QUALITY.getInt(),
                    convertAudio = AUDIO_CONVERT.getBoolean(),
                    formatSorting = FORMAT_SORTING.getBoolean(),
                    sortingFields = SORTING_FIELDS.getString(),
                    audioConvertFormat = PreferenceUtil.getAudioConvertFormat(),
                    videoFormat = PreferenceUtil.getVideoFormat(),
                    formatIdString = "",
                    videoResolution = PreferenceUtil.getVideoResolution(),
                    privateMode = PRIVATE_MODE.getBoolean(),
                    rateLimit = RATE_LIMIT.getBoolean(),
                    maxDownloadRate = PreferenceUtil.getMaxDownloadRate(),
                    privateDirectory = PRIVATE_DIRECTORY.getBoolean(),
                    cropArtwork = CROP_ARTWORK.getBoolean(),
                    sdcard = SDCARD_DOWNLOAD.getBoolean(),
                    sdcardUri = SDCARD_URI.getString(),
                    embedThumbnail = EMBED_THUMBNAIL.getBoolean(),
                    videoClips = emptyList(),
                    splitByChapter = false,
                    debug = DEBUG.getBoolean(),
                    proxy = PROXY.getBoolean(),
                    proxyUrl = PROXY_URL.getString(),
                    newTitle = "",
                    userAgentString =
                        USER_AGENT_STRING.run { if (USER_AGENT.getBoolean()) getString() else "" },
                    outputTemplate = OUTPUT_TEMPLATE.getString(),
                    useDownloadArchive = DOWNLOAD_ARCHIVE.getBoolean(),
                    embedMetadata = EMBED_METADATA.getBoolean(),
                    restrictFilenames = RESTRICT_FILENAMES.getBoolean(),
                    supportAv1HardwareDecoding = checkIfAv1HardwareAccelerated(),
                    forceIpv4 = FORCE_IPV4.getBoolean(),
                    mergeAudioStream = false,
                    mergeToMkv =
                        (downloadSubtitle && embedSubtitle) || MERGE_OUTPUT_MKV.getBoolean(),
                    forceRedownload = false,
                )
            }
        }
    }

    private fun YoutubeDLRequest.enableCookies(userAgentString: String): YoutubeDLRequest =
        this.addOption("--cookies", context.getCookiesFile().absolutePath).apply {
            if (userAgentString.isNotEmpty()) {
                addOption("--add-header", "User-Agent:$userAgentString")
            }
        }

    private fun YoutubeDLRequest.enableProxy(proxyUrl: String): YoutubeDLRequest =
        this.addOption("--proxy", proxyUrl)

    private fun YoutubeDLRequest.useDownloadArchive(): YoutubeDLRequest =
        this.addOption("--download-archive", context.getArchiveFile().absolutePath)

    @CheckResult
    fun getCookieListFromDatabase(): Result<List<Cookie>> = runCatching {
        CookieManager.getInstance().run {
            if (!hasCookies()) throw Exception("There is no cookies in the database!")
            flush()
        }
        val cookiesDb =
            listOf("app_webview/Default/Cookies", "app_webview/Cookies")
                .map { context.dataDir.resolve(it) }
                .firstOrNull { it.exists() && it.isFile }
                ?: throw Exception("Cookies database file not found!")

        SQLiteDatabase.openDatabase(cookiesDb.absolutePath, null, OPEN_READONLY).use { db ->
            val projection =
                arrayOf(
                    CookieScheme.HOST,
                    CookieScheme.EXPIRY,
                    CookieScheme.PATH,
                    CookieScheme.NAME,
                    CookieScheme.VALUE,
                    CookieScheme.SECURE,
                )
            val cookieList = mutableListOf<Cookie>()
            db.query("cookies", projection, null, null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val expiry = cursor.getLong(cursor.getColumnIndexOrThrow(CookieScheme.EXPIRY))
                    val name = cursor.getString(cursor.getColumnIndexOrThrow(CookieScheme.NAME))
                    val value = cursor.getString(cursor.getColumnIndexOrThrow(CookieScheme.VALUE))
                    val path = cursor.getString(cursor.getColumnIndexOrThrow(CookieScheme.PATH))
                    val secure =
                        cursor.getLong(cursor.getColumnIndexOrThrow(CookieScheme.SECURE)) == 1L
                    val hostKey = cursor.getString(cursor.getColumnIndexOrThrow(CookieScheme.HOST))

                    val host =
                        if (hostKey.isNotEmpty() && hostKey[0] != '.') ".$hostKey" else hostKey
                    cookieList.add(
                        Cookie(
                            domain = host,
                            name = name,
                            value = value,
                            path = path,
                            secure = secure,
                            expiry = expiry,
                        )
                    )
                }
            }
            cookieList
        }
    }

    fun List<Cookie>.toCookiesFileContent(): String =
        this.fold(StringBuilder(COOKIE_HEADER)) { acc, cookie ->
                acc.append(cookie.toNetscapeCookieString()).append("\n")
            }
            .toString()

    fun getCookiesContentFromDatabase(): Result<String> =
        getCookieListFromDatabase().mapCatching { it.toCookiesFileContent() }

    private fun YoutubeDLRequest.enableAria2c(): YoutubeDLRequest =
        this.addOption("--downloader", "libaria2c.so")

    private fun YoutubeDLRequest.addOptionsForVideoDownloads(
        downloadPreferences: DownloadPreferences
    ): YoutubeDLRequest =
        this.apply {
            downloadPreferences.run {
                addOption("--add-metadata")
                addOption("--no-embed-info-json")
                if (formatIdString.isNotEmpty()) {
                    addOption("-f", formatIdString)
                    if (mergeAudioStream) {
                        addOption("--audio-multistreams")
                    }
                } else {
                    applyFormatSorter(this, toFormatSorter())
                }
                if (downloadSubtitle) {
                    if (autoSubtitle) {
                        addOption("--write-auto-subs")
                        if (!autoTranslatedSubtitles) {
                            addOption("--extractor-args", "youtube:skip=translated_subs")
                        }
                    }
                    subtitleLanguage
                        .takeIf { it.isNotEmpty() }
                        ?.let { addOption("--sub-langs", it) }
                    if (embedSubtitle) {
                        addOption("--embed-subs")
                        if (keepSubtitle) {
                            addOption("--write-subs")
                        }
                    } else {
                        addOption("--write-subs")
                    }
                    when (convertSubtitle) {
                        CONVERT_ASS -> addOption("--convert-subs", "ass")
                        CONVERT_SRT -> addOption("--convert-subs", "srt")
                        CONVERT_VTT -> addOption("--convert-subs", "vtt")
                        CONVERT_LRC -> addOption("--convert-subs", "lrc")
                        else -> {}
                    }
                }
                if (mergeToMkv) {
                    addOption("--remux-video", "mkv")
                    addOption("--merge-output-format", "mkv")
                }
                if (embedThumbnail) {
                    addOption("--embed-thumbnail")
                }
                if (videoClips.isEmpty()) addOption("--embed-chapters")
            }
        }

    @CheckResult
    private fun DownloadPreferences.toAudioFormatSorter(): String =
        this.run {
            if (!useCustomAudioPreset) return@run ""
            val format =
                when (audioFormat) {
                    M4A -> "acodec:aac"
                    OPUS -> "acodec:opus"
                    else -> ""
                }
            val quality =
                when (audioQuality) {
                    HIGH -> "abr~192"
                    MEDIUM -> "abr~128"
                    LOW -> "abr~64"
                    else -> ""
                }
            return@run connectWithDelimiter(format, quality, delimiter = ",")
        }

    @CheckResult
    private fun DownloadPreferences.toVideoFormatSorter(): String =
        this.run {
            val format =
                when (videoFormat) {
                    FORMAT_COMPATIBILITY -> "proto,vcodec:h264,ext"
                    FORMAT_QUALITY ->
                        if (supportAv1HardwareDecoding) {
                            "vcodec:av01"
                        } else {
                            "vcodec:vp9.2"
                        }

                    else -> ""
                }
            val res =
                when (videoResolution) {
                    1 -> "res:2160"
                    2 -> "res:1440"
                    3 -> "res:1080"
                    4 -> "res:720"
                    5 -> "res:480"
                    6 -> "res:360"
                    7 -> "+res"
                    else -> ""
                }
            val sorter =
                if (videoFormat == FORMAT_COMPATIBILITY) {
                    connectWithDelimiter(format, res, delimiter = ",")
                } else {
                    connectWithDelimiter(res, format, delimiter = ",")
                }
            return@run sorter
        }

    private fun YoutubeDLRequest.applyFormatSorter(
        preferences: DownloadPreferences,
        sorter: String,
    ) =
        preferences.run {
            if (formatSorting && sortingFields.isNotEmpty()) addOption("-S", sortingFields)
            else if (sorter.isNotEmpty()) addOption("-S", sorter) else {}
        }

    @CheckResult
    fun DownloadPreferences.toFormatSorter(): String =
        connectWithDelimiter(
            this.toVideoFormatSorter(),
            this.toAudioFormatSorter(),
            delimiter = ",",
        )

    private fun YoutubeDLRequest.addOptionsForAudioDownloads(
        id: String,
        taskId: String,
        preferences: DownloadPreferences,
        playlistUrl: String,
    ): YoutubeDLRequest =
        this.apply {
            with(preferences) {
                addOption("-x")
                if (downloadSubtitle) {
                    addOption("--write-subs")

                    if (autoSubtitle) {
                        addOption("--write-auto-subs")
                        if (!autoTranslatedSubtitles) {
                            addOption("--extractor-args", "youtube:skip=translated_subs")
                        }
                    }
                    subtitleLanguage
                        .takeIf { it.isNotEmpty() }
                        ?.let { addOption("--sub-langs", it) }
                    when (convertSubtitle) {
                        CONVERT_ASS -> addOption("--convert-subs", "ass")
                        CONVERT_SRT -> addOption("--convert-subs", "srt")
                        CONVERT_VTT -> addOption("--convert-subs", "vtt")
                        CONVERT_LRC -> addOption("--convert-subs", "lrc")
                        else -> {}
                    }
                }
                if (formatIdString.isNotEmpty()) {
                    addOption("-f", formatIdString)
                    if (mergeAudioStream) {
                        addOption("--audio-multistreams")
                    }
                } else if (convertAudio) {
                    when (audioConvertFormat) {
                        CONVERT_MP3 -> {
                            addOption("--audio-format", "mp3")
                        }

                        CONVERT_M4A -> {
                            addOption("--audio-format", "m4a")
                        }
                    }
                } else {
                    applyFormatSorter(preferences, toAudioFormatSorter())
                }

                if (embedMetadata) {
                    addOption("--embed-metadata")
                    addOption("--embed-thumbnail")
                    addOption("--convert-thumbnails", "jpg")

                    if (cropArtwork) {
                        val configFile = context.getConfigFile("crop_$taskId")
                        FileUtil.writeContentToFile(CROP_ARTWORK_COMMAND, configFile)
                        addOption("--config", configFile.absolutePath)
                    }
                }
                addOption("--parse-metadata", "%(release_year,upload_date)s:%(meta_date)s")

                if (playlistUrl.isNotEmpty()) {
                    addOption("--parse-metadata", "%(album,playlist,title)s:%(meta_album)s")
                    addOption("--parse-metadata", "%(track_number,playlist_index)d:%(meta_track)s")
                } else {
                    addOption("--parse-metadata", "%(album,title)s:%(meta_album)s")
                }
            }
        }

    private fun insertInfoIntoDownloadHistory(
        videoInfo: VideoInfo,
        filePaths: List<String>,
        playlistTitle: String = "",
        playlistUrl: String = "",
    ): List<String> =
        filePaths.onEach {
            DatabaseUtil.insertInfo(
                videoInfo.toDownloadedVideoInfo(
                    videoPath = it,
                    playlistTitle = playlistTitle,
                    playlistUrl = playlistUrl,
                )
            )
        }

    private fun VideoInfo.toDownloadedVideoInfo(
        id: Int = 0,
        videoPath: String,
        playlistTitle: String = "",
        playlistUrl: String = "",
    ): DownloadedVideoInfo =
        this.run {
            DownloadedVideoInfo(
                id = id,
                videoTitle = title,
                videoAuthor = uploader ?: channel ?: uploaderId.orEmpty(),
                videoUrl = webpageUrl?.takeIf { it.isNotBlank() } ?: originalUrl.orEmpty(),
                thumbnailUrl = thumbnail.toHttpsUrl(),
                videoPath = videoPath,
                extractor = extractorKey,
                videoId = this.id,
                duration = duration?.roundToInt() ?: 0,
                fileSize = videoPath.getFileSize(),
                timestamp = System.currentTimeMillis(),
                playlistTitle = playlistTitle.ifBlank { playlist.orEmpty() },
                playlistUrl = playlistUrl,
            )
        }

    private fun insertSplitChapterIntoHistory(
        videoInfo: VideoInfo,
        filePaths: List<String>,
        playlistTitle: String = "",
        playlistUrl: String = "",
    ) =
        filePaths.onEach {
            DatabaseUtil.insertInfo(
                videoInfo
                    .toDownloadedVideoInfo(
                        videoPath = it,
                        playlistTitle = playlistTitle,
                        playlistUrl = playlistUrl,
                    )
                    .copy(videoTitle = it.getFileName())
            )
        }

    @CheckResult
    fun downloadVideo(
        videoInfo: VideoInfo? = null,
        playlistUrl: String = "",
        playlistItem: Int = 0,
        taskId: String,
        downloadPreferences: DownloadPreferences,
        playlistTitle: String = "",
        playlistUrlMetadata: String = "",
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Result<List<String>> {
        if (videoInfo == null)
            return Result.failure(Throwable(context.getString(R.string.fetch_info_error_msg)))

        val printedPathsFile = context.getPrintedPathsFile(taskId)
        val cropConfigFile = context.getConfigFile("crop_$taskId")
        runCatching { if (printedPathsFile.exists()) printedPathsFile.delete() }
        val downloadStartMs = System.currentTimeMillis()
        val resolvedPlaylistTitle =
            playlistTitle.ifBlank { videoInfo.playlist?.takeUnless { it == "NA" }.orEmpty() }
        val resolvedPlaylistUrl = playlistUrlMetadata.ifBlank { playlistUrl }

        return try {
            with(downloadPreferences) {
                val url =
                    playlistUrl.ifEmpty {
                        videoInfo.webpageUrl?.takeIf { it.isNotBlank() }
                            ?: videoInfo.originalUrl?.takeIf { it.isNotBlank() }
                            ?: return Result.failure(
                                Throwable(context.getString(R.string.fetch_info_error_msg))
                            )
                    }
                val request = YoutubeDLRequest(url)
                val pathBuilder = StringBuilder()
                val outputBuilder = StringBuilder()

                request
                    .apply {
                        addOption("--no-mtime")
                        addOption("--no-simulate")
                        addOption("--continue")
                        addOption("--socket-timeout", "20")
                        addCommands(
                            listOf(
                                "--print-to-file",
                                "after_move:%(filepath)s",
                                printedPathsFile.absolutePath,
                            )
                        )
                        if (cookies) {
                            enableCookies(userAgentString)
                        }
                        if (restrictFilenames) {
                            addOption("--restrict-filenames")
                        }
                        if (proxy) {
                            enableProxy(proxyUrl)
                        }
                        if (forceIpv4) {
                            addOption("-4")
                        }
                        if (debug) {
                            addOption("-v")
                        }
                        if (useDownloadArchive && videoInfo.id.isNotBlank()) {
                            val archiveFile = context.getArchiveFile()
                            val archiveFileContent = archiveFile.readText()
                            if (
                                archiveFileContent.lineSequence().any { line ->
                                    line.trim().split(Regex("\\s+")).lastOrNull() == videoInfo.id
                                }
                            ) {
                                return Result.failure(
                                    YoutubeDLException(
                                        context.getString(R.string.download_archive_error)
                                    )
                                )
                            } else {
                                useDownloadArchive()
                            }
                        } else if (useDownloadArchive) {
                            useDownloadArchive()
                        }

                        if (rateLimit && maxDownloadRate.isNumberInRange(1, 1000000)) {
                            addOption("-r", "${maxDownloadRate}K")
                        }

                        if (playlistItem != 0 && downloadPlaylist) {
                            addOption("--playlist-items", playlistItem)
                            if (subdirectoryPlaylistTitle && resolvedPlaylistTitle.isNotEmpty()) {
                                outputBuilder.append(PLAYLIST_TITLE_SUBDIRECTORY_PREFIX)
                            }
                        } else {
                            addOption("--no-playlist")
                        }

                        if (aria2c) {
                            enableAria2c()
                        } else if (concurrentFragments > 1) {
                            addOption("--concurrent-fragments", concurrentFragments)
                        }

                        if (extractAudio || (videoInfo.vcodec == "none")) {
                            if (privateDirectory) pathBuilder.append(App.privateDownloadDir)
                            else pathBuilder.append(audioDownloadDir)
                            addOptionsForAudioDownloads(
                                id = videoInfo.id,
                                taskId = taskId,
                                preferences = downloadPreferences,
                                playlistUrl = resolvedPlaylistUrl,
                            )
                        } else {
                            if (privateDirectory) pathBuilder.append(App.privateDownloadDir)
                            else pathBuilder.append(videoDownloadDir)
                            addOptionsForVideoDownloads(downloadPreferences)
                        }
                        if (sponsorBlock) {
                            addOption("--sponsorblock-remove", sponsorBlockCategory)
                        }

                        if (createThumbnail) {
                            addOption("--write-thumbnail")
                            addOption("--convert-thumbnails", "png")
                        }
                        if (subdirectoryExtractor && videoInfo.extractorKey.isNotBlank()) {
                            pathBuilder.append("/${sanitizeFileName(videoInfo.extractorKey)}")
                        }
                        if (
                            subdirectoryPlaylistTitle &&
                                playlistItem == 0 &&
                                resolvedPlaylistTitle.isNotEmpty()
                        ) {
                            val cleanPlaylistDir = sanitizeFileName(resolvedPlaylistTitle)
                            if (cleanPlaylistDir.isNotEmpty()) {
                                pathBuilder.append("/$cleanPlaylistDir")
                            }
                        }

                        if (sdcard) {
                            val sdTempDir = context.getSdcardTempDir(videoInfo.id)
                            sdTempDir.mkdirs()
                            addOption("-P", sdTempDir.absolutePath)
                        } else {
                            val targetDir = pathBuilder.toString()
                            File(targetDir).mkdirs()
                            addOption("-P", targetDir)
                        }

                        videoClips.forEach {
                            addOption(
                                "--download-sections",
                                "*%d-%d".format(locale = Locale.US, it.start, it.end),
                            )
                        }
                        if (newTitle.isNotEmpty()) {
                            addCommands(listOf("--replace-in-metadata", "title", ".+", newTitle))
                        }
                        if (Build.VERSION.SDK_INT > 23 && !sdcard)
                            addOption("-P", "temp:" + getExternalTempDir())

                        if (splitByChapter) {
                            addOption("-o", OUTPUT_TEMPLATE_CHAPTERS)
                            addOption("--split-chapters")
                        }

                        val output =
                            if (splitByChapter) {
                                OUTPUT_TEMPLATE_SPLIT
                            } else if (videoClips.isEmpty()) {
                                outputTemplate
                            } else {
                                OUTPUT_TEMPLATE_CLIPS
                            }

                        addOption("-o", outputBuilder.append(output).toString())

                        for (s in request.buildCommand()) Log.d(TAG, s)
                    }
                    .runCatching {
                        YoutubeDL.getInstance()
                            .execute(
                                request = this,
                                processId = taskId,
                                callback = progressCallback,
                            )
                    }
                    .onFailure { th ->
                        val printedPaths = readPrintedPaths(printedPathsFile)
                        return if (
                            sponsorBlock &&
                                th.message?.contains(
                                    "Unable to communicate with SponsorBlock API"
                                ) == true
                        ) {
                            th.printStackTrace()
                            onFinishDownloading(
                                preferences = this,
                                videoInfo = videoInfo,
                                downloadPath = pathBuilder.toString(),
                                sdcardUri = sdcardUri,
                                printedPaths = printedPaths,
                                downloadStartMs = downloadStartMs,
                                playlistTitle = resolvedPlaylistTitle,
                                playlistUrl = resolvedPlaylistUrl,
                            )
                        } else Result.failure(th)
                    }
                val printedPaths = readPrintedPaths(printedPathsFile)
                onFinishDownloading(
                    preferences = this,
                    videoInfo = videoInfo,
                    downloadPath = pathBuilder.toString(),
                    sdcardUri = sdcardUri,
                    printedPaths = printedPaths,
                    downloadStartMs = downloadStartMs,
                    playlistTitle = resolvedPlaylistTitle,
                    playlistUrl = resolvedPlaylistUrl,
                )
            }
        } finally {
            runCatching { if (printedPathsFile.exists()) printedPathsFile.delete() }
            runCatching { if (cropConfigFile.exists()) cropConfigFile.delete() }
        }
    }

    private fun readPrintedPaths(file: File): List<String> =
        runCatching {
                if (file.exists()) {
                    file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
                } else {
                    emptyList()
                }
            }
            .getOrDefault(emptyList())

    private fun onFinishDownloading(
        preferences: DownloadPreferences,
        videoInfo: VideoInfo,
        downloadPath: String,
        sdcardUri: String,
        printedPaths: List<String> = emptyList(),
        downloadStartMs: Long = 0L,
        playlistTitle: String = "",
        playlistUrl: String = "",
    ): Result<List<String>> =
        preferences.run {
            val fileName =
                preferences.newTitle.ifEmpty {
                    videoInfo.filename
                        ?: videoInfo.requestedDownloads?.firstOrNull()?.filename
                        ?: videoInfo.title
                }

            Log.d(TAG, "onFinishDownloading: $fileName")
            if (sdcard) {
                moveFilesToSdcard(
                        sdcardUri = sdcardUri,
                        tempPath = context.getSdcardTempDir(videoInfo.id),
                    )
                    .onSuccess {
                        if (privateMode) {
                            return Result.success(emptyList())
                        } else if (splitByChapter) {
                            insertSplitChapterIntoHistory(
                                videoInfo,
                                it,
                                playlistTitle = playlistTitle,
                                playlistUrl = playlistUrl,
                            )
                        } else {
                            insertInfoIntoDownloadHistory(
                                videoInfo,
                                it,
                                playlistTitle = playlistTitle,
                                playlistUrl = playlistUrl,
                            )
                        }
                    }
            } else {
                FileUtil.resolveDownloadedFilesPostDownload(
                        printedPaths = printedPaths,
                        title = fileName,
                        videoId = videoInfo.id,
                        downloadDir = downloadPath,
                        downloadStartMs = downloadStartMs,
                    )
                    .run {
                        if (privateMode) Result.success(emptyList())
                        else
                            Result.success(
                                if (splitByChapter) {
                                    insertSplitChapterIntoHistory(
                                        videoInfo,
                                        this,
                                        playlistTitle = playlistTitle,
                                        playlistUrl = playlistUrl,
                                    )
                                } else {
                                    insertInfoIntoDownloadHistory(
                                        videoInfo,
                                        this,
                                        playlistTitle = playlistTitle,
                                        playlistUrl = playlistUrl,
                                    )
                                }
                            )
                    }
            }
        }

    @CheckResult
    fun executeCustomCommandTask(
        urlString: String,
        taskId: String,
        template: CommandTemplate,
        preferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit),
    ): Result<YoutubeDLResponse> {
        val urlList = urlString.split(Regex("\\s+")).filter { it.isNotBlank() }
        val configFile = context.getConfigFile("_$taskId")

        val request =
            with(preferences) {
                YoutubeDLRequest(urlList).apply {
                    commandDirectory
                        .takeIf { it.isNotEmpty() }
                        ?.let {
                            File(it).mkdirs()
                            addOption("-P", it)
                        }
                    addOption("--newline")
                    if (aria2c) {
                        enableAria2c()
                    }
                    if (useDownloadArchive) {
                        useDownloadArchive()
                    }
                    if (restrictFilenames) {
                        addOption("--restrict-filenames")
                    }
                    addOption(
                        "--config-locations",
                        FileUtil.writeContentToFile(template.template, configFile).absolutePath,
                    )
                    if (cookies) {
                        enableCookies(userAgentString)
                    }
                }
            }

        return try {
            runCatching {
                YoutubeDL.getInstance()
                    .execute(request = request, processId = taskId, callback = progressCallback)
            }
        } finally {
            runCatching { if (configFile.exists()) configFile.delete() }
        }
    }

    private fun checkIfAv1HardwareAccelerated(): Boolean {
        if (PreferenceUtil.containsKey(AV1_HARDWARE_ACCELERATED)) {
            return AV1_HARDWARE_ACCELERATED.getBoolean()
        } else {
            val res =
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    false
                } else {
                    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                        info.supportedTypes.any { it.equals("video/av01", ignoreCase = true) } &&
                            info.isHardwareAccelerated
                    }
                }
            AV1_HARDWARE_ACCELERATED.updateBoolean(res)
            return res
        }
    }
}
