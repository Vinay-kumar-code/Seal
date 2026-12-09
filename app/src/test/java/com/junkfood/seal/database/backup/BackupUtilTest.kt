package com.junkfood.seal.database.backup

import com.junkfood.seal.database.backup.BackupUtil.decodeToBackup
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.database.objects.CookieProfile
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.database.objects.OptionShortcut
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupUtilTest {

    @Test
    fun `decodes legacy v5 history backup without new schema columns`() {
        val legacyJson =
            """
            {
              "downloadHistory": [
                {
                  "id": 7,
                  "videoTitle": "Legacy Video",
                  "videoAuthor": "Creator",
                  "videoUrl": "https://example.com/v",
                  "thumbnailUrl": "https://example.com/t.jpg",
                  "videoPath": "/storage/emulated/0/Download/legacy.mp4",
                  "extractor": "Youtube"
                }
              ]
            }
            """
                .trimIndent()

        val result = legacyJson.decodeToBackup()
        assertTrue(result.isSuccess)
        val item = result.getOrThrow().downloadHistory!!.single()
        assertEquals("Legacy Video", item.videoTitle)
        assertEquals("", item.videoId)
        assertEquals(0, item.duration)
        assertEquals(0L, item.fileSize)
        assertEquals("", item.playlistTitle)
    }

    @Test
    fun `roundtrips full backup with templates cookies and preferences`() {
        val original =
            Backup(
                templates = listOf(CommandTemplate(1, "Audio MP3", "-x --audio-format mp3")),
                shortcuts = listOf(OptionShortcut(2, "--embed-thumbnail")),
                downloadHistory =
                    listOf(
                        DownloadedVideoInfo(
                            id = 5,
                            videoTitle = "Test",
                            videoAuthor = "Author",
                            videoUrl = "https://youtube.com/watch?v=abc",
                            thumbnailUrl = "",
                            videoPath = "/tmp/test.mp4",
                            videoId = "abc",
                            duration = 90,
                            fileSize = 1024L,
                            timestamp = 1700000000L,
                            playlistTitle = "Favs",
                            playlistUrl = "https://youtube.com/playlist?list=PL1",
                        )
                    ),
                cookieProfiles = listOf(CookieProfile(1, "https://youtube.com", "cookie=value")),
                preferences =
                    PreferencesBackup(
                        booleans = mapOf("playlist_skip_downloaded" to true),
                        ints = mapOf("max_concurrency" to 4),
                        strings = mapOf("max_rate" to "2000"),
                    ),
            )

        val encoded = Json.encodeToString(original)
        val decoded = encoded.decodeToBackup().getOrThrow()

        assertEquals(1, decoded.templates?.size)
        assertEquals(1, decoded.cookieProfiles?.size)
        assertEquals(4, decoded.preferences?.ints?.get("max_concurrency"))
        assertEquals("Favs", decoded.downloadHistory?.single()?.playlistTitle)
    }

    @Test
    fun `dedup helpers ignore auto-increment ids and detect semantic duplicates`() {
        val existingTemplates = listOf(CommandTemplate(10, "T1", "--no-mtime"))
        val incomingTemplates =
            listOf(CommandTemplate(99, "T1", "--no-mtime"), CommandTemplate(100, "T2", "-x"))
        val filteredTemplates = BackupUtil.filterNewTemplates(existingTemplates, incomingTemplates)
        assertEquals(1, filteredTemplates.size)
        assertEquals("T2", filteredTemplates.single().name)
        assertEquals(0, filteredTemplates.single().id)

        val existingShortcuts = listOf(OptionShortcut(1L, "--embed-subs"))
        val incomingShortcuts =
            listOf(OptionShortcut(55L, "--embed-subs"), OptionShortcut(56L, "--split-chapters"))
        val filteredShortcuts = BackupUtil.filterNewShortcuts(existingShortcuts, incomingShortcuts)
        assertEquals(1, filteredShortcuts.size)
        assertEquals("--split-chapters", filteredShortcuts.single().option)
        assertEquals(0L, filteredShortcuts.single().id)

        val existingHistory =
            listOf(
                DownloadedVideoInfo(
                    id = 3,
                    videoTitle = "V",
                    videoAuthor = "A",
                    videoUrl = "https://x/1",
                    thumbnailUrl = "",
                    videoPath = "/a/1.mp4",
                )
            )
        val incomingHistory =
            listOf(
                DownloadedVideoInfo(
                    id = 88,
                    videoTitle = "V",
                    videoAuthor = "A",
                    videoUrl = "https://x/1",
                    thumbnailUrl = "",
                    videoPath = "/a/1.mp4",
                ),
                DownloadedVideoInfo(
                    id = 89,
                    videoTitle = "V2",
                    videoAuthor = "A",
                    videoUrl = "https://x/2",
                    thumbnailUrl = "",
                    videoPath = "/a/2.mp4",
                ),
            )
        val filteredHistory = BackupUtil.filterNewDownloadHistory(existingHistory, incomingHistory)
        assertEquals(1, filteredHistory.size)
        assertEquals("/a/2.mp4", filteredHistory.single().videoPath)
        assertEquals(0, filteredHistory.single().id)
    }
}
