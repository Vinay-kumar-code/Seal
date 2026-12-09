package com.junkfood.seal.util

import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.Task.CancelReason
import com.junkfood.seal.download.Task.DownloadState.Canceled
import com.junkfood.seal.download.Task.DownloadState.Completed
import com.junkfood.seal.download.Task.DownloadState.Error
import com.junkfood.seal.download.Task.DownloadState.Running
import com.junkfood.seal.download.Task.RestartableAction
import com.junkfood.seal.util.PlaylistDownloadTracker.DownloadSnapshot
import com.junkfood.seal.util.PlaylistDownloadTracker.LocalMediaFile
import com.junkfood.seal.util.PlaylistDownloadTracker.MatchSource
import com.junkfood.seal.util.PlaylistDownloadTracker.PlaylistEntryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistDownloadTrackerTest {

    private val prefs = DownloadUtil.DownloadPreferences.EMPTY

    @Test
    fun `matches partial playlist across id url disk archive and queue`() {
        val playlistUrl = "https://www.youtube.com/playlist?list=PL123"
        val entries =
            listOf(
                // 1: Downloaded via explicit videoId in DB (file exists)
                PlaylistEntry(
                    id = "vid1",
                    url = "https://www.youtube.com/watch?v=vid1",
                    title = "Track One",
                ),
                // 2: Downloaded earlier in legacy DB (no videoId column, url + [vid2] filename)
                PlaylistEntry(
                    id = "vid2",
                    url = "https://www.youtube.com/watch?v=vid2",
                    title = "Track Two",
                ),
                // 3: Was in DB, but user deleted the file from disk -> should be NotDownloaded!
                PlaylistEntry(
                    id = "vid3",
                    url = "https://www.youtube.com/watch?v=vid3",
                    title = "Deleted Track Three",
                ),
                // 4: Downloaded via Private Mode (not in DB, only local file with
                // --restrict-filenames)
                PlaylistEntry(
                    id = "vid4",
                    url = "https://www.youtube.com/watch?v=vid4",
                    title = "Track Four: Live! (HD)",
                ),
                // 5: Recorded in yt-dlp archive.txt
                PlaylistEntry(
                    id = "vid5",
                    url = "https://www.youtube.com/watch?v=vid5",
                    title = "Archive Track Five",
                ),
                // 6: Currently downloading in queue
                PlaylistEntry(
                    id = "vid6",
                    url = "https://www.youtube.com/watch?v=vid6",
                    title = "Active Track Six",
                ),
                // 7: Interrupted / failed in queue -> MUST be selected to retry
                PlaylistEntry(
                    id = "vid7",
                    url = "https://www.youtube.com/watch?v=vid7",
                    title = "Failed Track Seven",
                ),
                // 8: Completed in queue during this session
                PlaylistEntry(
                    id = "vid8",
                    url = "https://www.youtube.com/watch?v=vid8",
                    title = "Just Finished Eight",
                ),
                // 9: Never downloaded -> MUST be selected
                PlaylistEntry(
                    id = "vid9",
                    url = "https://www.youtube.com/watch?v=vid9",
                    title = "Never Downloaded Nine",
                ),
            )
        val playlist =
            PlaylistResult(title = "My Playlist", originalUrl = playlistUrl, entries = entries)

        val history =
            listOf(
                DownloadedVideoInfo(
                    id = 1,
                    videoTitle = "Track One",
                    videoAuthor = "Channel",
                    videoUrl = "https://youtu.be/vid1?si=tracking",
                    thumbnailUrl = "",
                    videoPath = "/storage/emulated/0/Download/Seal/Track One [vid1].mp4",
                    videoId = "vid1",
                ),
                DownloadedVideoInfo(
                    id = 2,
                    videoTitle = "Track Two",
                    videoAuthor = "Channel",
                    videoUrl = "https://www.youtube.com/watch?v=vid2&list=PL123&index=2",
                    thumbnailUrl = "",
                    videoPath = "/storage/emulated/0/Download/Seal/Track Two [vid2].webm",
                    videoId = "",
                ),
                DownloadedVideoInfo(
                    id = 3,
                    videoTitle = "Deleted Track Three",
                    videoAuthor = "Channel",
                    videoUrl = "https://www.youtube.com/watch?v=vid3",
                    thumbnailUrl = "",
                    videoPath = "/storage/emulated/0/Download/Seal/deleted.mp4",
                    videoId = "vid3",
                ),
            )

        val localFiles =
            listOf(
                LocalMediaFile(
                    path = "/storage/emulated/0/Download/Seal/Private/Track_Four_Live_HD.mp4",
                    fileName = "Track_Four_Live_HD.mp4",
                    bracketedId = null,
                    normalizedStem =
                        PlaylistDownloadTracker.normalizeTitle(
                            "Track_Four_Live_HD.mp4",
                            stripExtension = true,
                        ),
                )
            )

        val queue =
            linkedMapOf(
                Task(
                    url = playlistUrl,
                    type = Task.TypeInfo.Playlist(index = 6, entryId = "vid6"),
                    preferences = prefs,
                ) to Task.State(Running(taskId = "t6"), null, Task.ViewState(videoId = "vid6")),
                Task(
                    url = playlistUrl,
                    type = Task.TypeInfo.Playlist(index = 7, entryId = "vid7"),
                    preferences = prefs,
                ) to
                    Task.State(
                        Error(action = RestartableAction.Download),
                        null,
                        Task.ViewState(videoId = "vid7"),
                    ),
                Task(
                    url = playlistUrl,
                    type = Task.TypeInfo.Playlist(index = 8, entryId = "vid8"),
                    preferences = prefs,
                ) to
                    Task.State(
                        Completed("/storage/emulated/0/Download/Seal/Eight [vid8].mp4"),
                        null,
                        Task.ViewState(videoId = "vid8"),
                    ),
            )

        val existingPaths =
            setOf(
                "/storage/emulated/0/Download/Seal/Track One [vid1].mp4",
                "/storage/emulated/0/Download/Seal/Track Two [vid2].webm",
                "/storage/emulated/0/Download/Seal/Private/Track_Four_Live_HD.mp4",
                "/storage/emulated/0/Download/Seal/Eight [vid8].mp4",
            )

        val archiveIds = PlaylistDownloadTracker.parseArchiveIds("# comment\nyoutube vid5\n")

        val snapshot =
            DownloadSnapshot(
                history = history,
                queue = queue,
                localFiles = localFiles,
                archiveIds = archiveIds,
                fileExists = { it in existingPaths },
            )

        val matches = PlaylistDownloadTracker.evaluatePlaylist(playlist, snapshot)

        assertEquals(PlaylistEntryStatus.Downloaded, matches[1]?.status)
        assertEquals(MatchSource.HistoryById, matches[1]?.source)

        assertEquals(PlaylistEntryStatus.Downloaded, matches[2]?.status)

        // File missing on disk -> must be re-downloadable
        assertEquals(PlaylistEntryStatus.NotDownloaded, matches[3]?.status)

        // Matched via normalized restricted filename on disk
        assertEquals(PlaylistEntryStatus.Downloaded, matches[4]?.status)
        assertEquals(MatchSource.LocalFileByTitle, matches[4]?.source)

        // Matched via archive.txt
        assertEquals(PlaylistEntryStatus.Downloaded, matches[5]?.status)
        assertEquals(MatchSource.ArchiveFile, matches[5]?.source)

        assertEquals(PlaylistEntryStatus.InQueue, matches[6]?.status)
        assertEquals(PlaylistEntryStatus.FailedOrCanceled, matches[7]?.status)
        assertEquals(PlaylistEntryStatus.Downloaded, matches[8]?.status)
        assertEquals(PlaylistEntryStatus.NotDownloaded, matches[9]?.status)

        val selected =
            PlaylistDownloadTracker.selectUndownloadedIndices(
                playlistResult = playlist,
                matches = matches,
                skipInQueue = true,
            )
        assertEquals(listOf(3, 7, 9), selected)
    }

    @Test
    fun `extracts video ids and canonicalizes urls consistently`() {
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistDownloadTracker.extractVideoIdFromUrl("https://youtu.be/dQw4w9WgXcQ?t=10"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistDownloadTracker.extractVideoIdFromUrl(
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVM"
            ),
        )
        assertEquals(
            "short123",
            PlaylistDownloadTracker.extractVideoIdFromUrl("https://www.youtube.com/shorts/short123"),
        )
        assertEquals(
            "BV1xx411c7mD",
            PlaylistDownloadTracker.extractVideoIdFromUrl(
                "https://www.bilibili.com/video/BV1xx411c7mD/?p=1"
            ),
        )

        assertEquals(
            PlaylistDownloadTracker.canonicalizeUrl("https://youtu.be/dQw4w9WgXcQ?si=abc"),
            PlaylistDownloadTracker.canonicalizeUrl(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&feature=share&list=PL1"
            ),
        )
    }

    @Test
    fun `findExistingDownloadForUrl ignores missing files and finds live downloads`() {
        val history =
            listOf(
                DownloadedVideoInfo(
                    id = 1,
                    videoTitle = "Missing Video",
                    videoAuthor = "A",
                    videoUrl = "https://www.youtube.com/watch?v=gone123",
                    thumbnailUrl = "",
                    videoPath = "/tmp/gone.mp4",
                    videoId = "gone123",
                ),
                DownloadedVideoInfo(
                    id = 2,
                    videoTitle = "Present Video",
                    videoAuthor = "B",
                    videoUrl = "https://www.youtube.com/watch?v=keep456",
                    thumbnailUrl = "",
                    videoPath = "/tmp/keep.mp4",
                    videoId = "keep456",
                ),
            )
        val live = setOf("/tmp/keep.mp4")

        assertNull(
            PlaylistDownloadTracker.findExistingDownloadForUrl(
                "https://youtu.be/gone123",
                history,
                fileExists = { it in live },
            )
        )
        val found =
            PlaylistDownloadTracker.findExistingDownloadForUrl(
                "https://youtu.be/keep456?si=1234",
                history,
                fileExists = { it in live },
            )
        assertNotNull(found)
        assertEquals(2, found?.id)
    }

    @Test
    fun `normalizeTitle strips bracketed id and collapses punctuation`() {
        assertEquals(
            "hello world 2025",
            PlaylistDownloadTracker.normalizeTitle(
                "Hello, World! (2025) [dQw4w9WgXcQ].mp4",
                stripExtension = true,
            ),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistDownloadTracker.extractBracketedId("Song Name [dQw4w9WgXcQ].m4a"),
        )
    }

    @Test
    fun `network canceled task treated as Retryable not Downloaded`() {
        val playlist =
            PlaylistResult(
                title = "P",
                originalUrl = "https://youtube.com/playlist?list=PL99",
                entries =
                    listOf(
                        PlaylistEntry(
                            id = "v1",
                            url = "https://youtube.com/watch?v=v1",
                            title = "V1",
                        )
                    ),
            )
        val queue =
            mapOf(
                Task(
                    url = "https://youtube.com/playlist?list=PL99",
                    type = Task.TypeInfo.Playlist(1, "P", "v1"),
                    preferences = prefs,
                ) to
                    Task.State(
                        Canceled(RestartableAction.Download, reason = CancelReason.Network),
                        null,
                        Task.ViewState(videoId = "v1"),
                    )
            )
        val matches =
            PlaylistDownloadTracker.evaluatePlaylist(playlist, DownloadSnapshot(queue = queue))
        assertEquals(PlaylistEntryStatus.FailedOrCanceled, matches[1]?.status)
        assertEquals(
            listOf(1),
            PlaylistDownloadTracker.selectUndownloadedIndices(playlist, matches),
        )
    }

    @Test
    fun `normalizeTitle strips diacritics and optional leading track numbers`() {
        assertEquals(
            "cafe deja vu",
            PlaylistDownloadTracker.normalizeTitle("Café — Déjà Vu!.mp4", stripExtension = true),
        )
        assertEquals(
            "awesome track",
            PlaylistDownloadTracker.stripLeadingTrackIndex("01 awesome track"),
        )
        assertEquals("2024 abc", PlaylistDownloadTracker.stripLeadingTrackIndex("2024 abc"))
    }

    @Test
    fun `matchVideoInfo matches renamed files by size, truncated title, and respects media kind`() {
        val localFiles =
            listOf(
                LocalMediaFile(
                    path =
                        "/downloads/Video/04 - Very Long Documented Tutorial On Compose Animation APIs.mp4",
                    fileName = "04 - Very Long Documented Tutorial On Compose Animation APIs.mp4",
                    bracketedId = null,
                    normalizedStem =
                        PlaylistDownloadTracker.normalizeTitle(
                            "04 - Very Long Documented Tutorial On Compose Animation APIs.mp4",
                            stripExtension = true,
                        ),
                    sizeBytes = 25_000_000L,
                ),
                LocalMediaFile(
                    path = "/downloads/Video/completely_renamed_copy.mp4",
                    fileName = "completely_renamed_copy.mp4",
                    bracketedId = null,
                    normalizedStem = "completely renamed copy",
                    sizeBytes = 12_345_678L,
                ),
                LocalMediaFile(
                    path = "/downloads/Audio/Podcast Episode.mp3",
                    fileName = "Podcast Episode.mp3",
                    bracketedId = null,
                    normalizedStem = "podcast episode",
                    sizeBytes = 4_000_000L,
                ),
            )
        val snapshot = DownloadSnapshot(localFiles = localFiles)

        // Match via leading track prefix stripped + truncated longer title
        val truncatedMatch =
            snapshot.matchVideoInfo(
                videoInfo =
                    VideoInfo(
                        id = "newId1",
                        title =
                            "Very Long Documented Tutorial On Compose Animation APIs (Full Guide)",
                    ),
                extractAudio = false,
            )
        assertEquals(PlaylistEntryStatus.Downloaded, truncatedMatch?.status)
        assertEquals(MatchSource.LocalFileByTitle, truncatedMatch?.source)

        // Match via exact byte size even after user renamed the file on disk
        val sizeMatch =
            snapshot.matchVideoInfo(
                videoInfo =
                    VideoInfo(
                        id = "newId2",
                        title = "Unrelated Original Online Title",
                        fileSize = 12_345_678.0,
                    ),
                extractAudio = false,
            )
        assertEquals(PlaylistEntryStatus.Downloaded, sizeMatch?.status)
        assertEquals(MatchSource.LocalFileBySize, sizeMatch?.source)
        assertEquals("/downloads/Video/completely_renamed_copy.mp4", sizeMatch?.matchedPath)

        // Existing .mp3 does not block video mode download
        val crossMode =
            snapshot.matchVideoInfo(
                videoInfo =
                    VideoInfo(id = "newId3", title = "Podcast Episode", fileSize = 55_000_000.0),
                extractAudio = false,
            )
        assertNull(crossMode)

        // Existing .mp3 DOES skip audio mode download
        val audioMatch =
            snapshot.matchVideoInfo(
                videoInfo =
                    VideoInfo(id = "newId3", title = "Podcast Episode", fileSize = 4_000_000.0),
                extractAudio = true,
            )
        assertEquals(PlaylistEntryStatus.Downloaded, audioMatch?.status)
    }

    @Test
    fun `truncated title matching does not collide Episode 1 with Episode 10`() {
        val localFiles =
            listOf(
                LocalMediaFile(
                    path = "/downloads/Video/My Long Tutorial Series Episode 10.mp4",
                    fileName = "My Long Tutorial Series Episode 10.mp4",
                    bracketedId = null,
                    normalizedStem = "my long tutorial series episode 10",
                    sizeBytes = 10_000_000L,
                )
            )
        val snapshot = DownloadSnapshot(localFiles = localFiles)
        assertNull(
            snapshot.findLocalFileByTitle("My Long Tutorial Series Episode 1", extractAudio = false)
        )
        assertNotNull(
            snapshot.findLocalFileByTitle(
                "My Long Tutorial Series Episode 10",
                extractAudio = false,
            )
        )
    }

    @Test
    fun `scanLocalDirectories ignores zero-byte, hidden, tmp, and partial files`() {
        val tempRoot = kotlin.io.path.createTempDirectory("seal_scan_test").toFile()
        try {
            val tmpDir = java.io.File(tempRoot, "tmp").apply { mkdirs() }
            java.io.File(tmpDir, "temp_vid.mp4").writeBytes(ByteArray(2048))
            java.io.File(tempRoot, "empty.mp4").createNewFile()
            java.io.File(tempRoot, "partial.mp4.part").writeBytes(ByteArray(2048))
            java.io.File(tempRoot, "frag.mp4.part-Frag3").writeBytes(ByteArray(2048))
            java.io.File(tempRoot, ".hidden.mp4").writeBytes(ByteArray(2048))
            val valid =
                java.io.File(tempRoot, "Finished Video [vidOk].mp4").apply {
                    writeBytes(ByteArray(4096))
                }

            val scanned =
                PlaylistDownloadTracker.scanLocalDirectories(listOf(tempRoot.absolutePath))
            assertEquals(1, scanned.size)
            assertEquals(valid.absolutePath, scanned.first().path)
            assertEquals("vidOk", scanned.first().bracketedId)
            assertEquals(4096L, scanned.first().sizeBytes)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
