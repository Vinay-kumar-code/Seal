package com.junkfood.seal.download

import com.junkfood.seal.util.Chapter
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.Format
import com.junkfood.seal.util.PlaylistEntry
import com.junkfood.seal.util.PlaylistResult
import com.junkfood.seal.util.SubtitleFormat
import com.junkfood.seal.util.VideoInfo
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskAndFactoryTest {

    private val prefs = DownloadUtil.DownloadPreferences.EMPTY

    @Test
    fun `task ids are route-safe and unique for identical urls`() {
        val url = "https://www.youtube.com/watch?v=abc&list=PL123"
        val taskA = Task(url = url, preferences = prefs)
        val taskB = Task(url = url, preferences = prefs)

        assertNotEquals(taskA.id, taskB.id)
        assertFalse(taskA.id.contains("/"))
        assertFalse(taskA.id.contains("?"))
        assertTrue(taskA.timeCreated > 0L)
    }

    @Test
    fun `playlist factory preserves playlist metadata and entry id`() {
        val result =
            PlaylistResult(
                title = "Tech Talks",
                channel = "Dev Channel",
                extractorKey = "Youtube",
                originalUrl = "https://www.youtube.com/playlist?list=PL999",
                entries =
                    listOf(
                        PlaylistEntry(
                            id = "id_1",
                            url = "https://www.youtube.com/watch?v=id_1",
                            title = "Talk 1",
                            duration = 125.4,
                        ),
                        PlaylistEntry(
                            id = "id_2",
                            url = "https://www.youtube.com/watch?v=id_2",
                            title = "Talk 2",
                            duration = 240.0,
                        ),
                    ),
            )

        val tasks =
            TaskFactory.createWithPlaylistResult(
                playlistUrl = "https://www.youtube.com/playlist?list=PL999",
                indexList = listOf(1, 2),
                playlistResult = result,
                preferences = prefs,
            )

        assertEquals(2, tasks.size)
        val (firstTask, firstState) = tasks[0]
        val type = firstTask.type as Task.TypeInfo.Playlist
        assertEquals(1, type.index)
        assertEquals("Tech Talks", type.playlistTitle)
        assertEquals("id_1", type.entryId)
        assertEquals("id_1", firstState.viewState.videoId)
        assertEquals("Tech Talks", firstState.viewState.playlistTitle)
        assertEquals(
            "https://www.youtube.com/playlist?list=PL999",
            firstState.viewState.playlistUrl,
        )
        assertEquals(125, firstState.viewState.duration)
    }

    @Test
    fun `lightweight copy drops heavy fields while keeping resume essentials`() {
        val full =
            VideoInfo(
                id = "vid_xyz",
                title = "Sample Video",
                formats = listOf(Format(formatId = "137")),
                requestedFormats = listOf(Format(formatId = "137+140")),
                description = "A very long description",
                subtitles =
                    mapOf("en" to listOf(SubtitleFormat("vtt", "https://example.com/en.vtt"))),
                automaticCaptions =
                    mapOf("en" to listOf(SubtitleFormat("vtt", "https://example.com/auto.vtt"))),
                tags = listOf("tag1", "tag2"),
                chapters = listOf(Chapter("Intro", 0.0, 10.0)),
                originalUrl = "https://www.youtube.com/watch?v=vid_xyz",
                extractorKey = "Youtube",
            )

        val light = full.toLightweightCopy()
        assertEquals("vid_xyz", light.id)
        assertEquals("Sample Video", light.title)
        assertEquals("Youtube", light.extractorKey)
        assertEquals(1, light.requestedFormats?.size)
        assertNull(light.formats)
        assertNull(light.description)
        assertTrue(light.subtitles.isEmpty())
        assertTrue(light.automaticCaptions.isEmpty())
        assertNull(light.tags)
        assertNull(light.chapters)
    }

    @Test
    fun `viewState prefers individual webpageUrl over playlist originalUrl`() {
        val info =
            VideoInfo(
                id = "vid1",
                title = "Playlist Video 1",
                originalUrl = "https://www.youtube.com/playlist?list=PL123",
                webpageUrl = "https://www.youtube.com/watch?v=vid1",
                extractorKey = "Youtube",
            )
        val viewState = Task.ViewState.fromVideoInfo(info)
        assertEquals("https://www.youtube.com/watch?v=vid1", viewState.url)
    }

    @Test
    fun `paused cancel reason and forceRedownload roundtrip via json`() {
        val json = Json { ignoreUnknownKeys = true }
        val state =
            Task.State(
                downloadState =
                    Task.DownloadState.Canceled(
                        action = Task.RestartableAction.Download,
                        progress = 0.42f,
                        reason = Task.CancelReason.Paused,
                    ),
                videoInfo = null,
                viewState = Task.ViewState(title = "Paused Item"),
            )
        val encoded = json.encodeToString(state)
        val decoded = json.decodeFromString<Task.State>(encoded)
        val ds = decoded.downloadState as Task.DownloadState.Canceled
        assertEquals(Task.CancelReason.Paused, ds.reason)
        assertEquals(0.42f, ds.progress)

        val prefWithFlag = prefs.copy(forceRedownload = true)
        val decodedPrefs =
            json.decodeFromString<DownloadUtil.DownloadPreferences>(
                json.encodeToString(prefWithFlag)
            )
        assertTrue(decodedPrefs.forceRedownload)
    }
}
