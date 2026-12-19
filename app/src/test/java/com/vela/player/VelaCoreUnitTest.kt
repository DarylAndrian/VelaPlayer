package com.vela.player

import com.vela.player.data.downloader.DownloadFormatKind
import com.vela.player.data.downloader.DownloadPlatform
import com.vela.player.data.downloader.FormatCatalog
import com.vela.player.data.downloader.LinkAnalyzer
import com.vela.player.data.downloader.SourceFormat
import com.vela.player.data.local.MediaLibrarySync
import com.vela.player.player.PlaybackQueueMode
import com.vela.player.player.QueueNavigator
import com.vela.player.player.VelaPlayerController
import com.vela.player.util.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VelaCoreUnitTest {

    @Test
    fun speedPresetsMatchSpecification() {
        assertEquals(
            listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 4f, 5f, 10f),
            VelaPlayerController.SPEED_PRESETS
        )
    }

    @Test
    fun formatUtilsFormatsDurationsAndSpeeds() {
        assertEquals("0:00", FormatUtils.formatDuration(0L))
        assertEquals("1:05", FormatUtils.formatDuration(65_000L))
        assertEquals("1:01:05", FormatUtils.formatDuration(3_665_000L))
        assertEquals("1x", FormatUtils.formatSpeedLabel(1f))
        assertEquals("1.25x", FormatUtils.formatSpeedLabel(1.25f))
        assertEquals("10x", FormatUtils.formatSpeedLabel(10f))
    }

    @Test
    fun formatFileSizeUsesExpectedBoundaries() {
        assertEquals("", FormatUtils.formatFileSize(0L))
        assertEquals("1 KB", FormatUtils.formatFileSize(1L))
        assertEquals("1024 KB", FormatUtils.formatFileSize(1024L * 1024L - 1L))
        assertEquals("1.0 MB", FormatUtils.formatFileSize(1024L * 1024L))
        assertEquals("1.00 GB", FormatUtils.formatFileSize(1024L * 1024L * 1024L))
    }

    @Test
    fun platformDetectionRecognizesYoutubeInstagramAndDailymotion() {
        val detect = LinkAnalyzer.Companion::detectPlatformFromUrl
        assertEquals(DownloadPlatform.YOUTUBE, detect("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(DownloadPlatform.YOUTUBE, detect("https://www.youtube.com/shorts/abc123"))
        assertEquals(DownloadPlatform.YOUTUBE, detect("https://m.youtube.com/watch?v=abc"))
        assertEquals(DownloadPlatform.INSTAGRAM, detect("https://www.instagram.com/reel/CxYz123/"))
        assertEquals(DownloadPlatform.INSTAGRAM, detect("https://www.instagram.com/stories/user/12345/"))
        assertEquals(DownloadPlatform.INSTAGRAM, detect("https://www.instagram.com/p/CxYz123/"))
        assertEquals(DownloadPlatform.INSTAGRAM, detect("https://instagram.com/reel/abc/"))
        assertEquals(DownloadPlatform.DAILYMOTION, detect("https://www.dailymotion.com/video/x8abc12"))
        assertEquals(DownloadPlatform.DAILYMOTION, detect("https://dai.ly/x8abc12"))
        assertEquals(DownloadPlatform.DAILYMOTION, detect("https://www.dailymotion.com/embed/video/x8abc12"))
        assertEquals(DownloadPlatform.UNSUPPORTED, detect("https://example.com/file"))
        assertEquals(DownloadPlatform.UNSUPPORTED, detect("https://evil.tld/instagram.com/p/x"))
        assertEquals(DownloadPlatform.UNSUPPORTED, detect("https://instagram.com.evil.tld/p/x"))
        assertEquals(DownloadPlatform.UNSUPPORTED, detect("https://evil.tld/?u=https://www.youtube.com/watch?v=abc"))
    }

    @Test
    fun dailymotionUrlsNormalizeToCanonicalVideoLink() {
        val canonical = "https://www.dailymotion.com/video/x8abc12"
        val normalize = LinkAnalyzer.Companion::normalizeDailymotionUrl
        assertEquals(canonical, normalize("https://www.dailymotion.com/video/x8abc12"))
        assertEquals(canonical, normalize("https://www.dailymotion.com/video/x8abc12_some-title-slug"))
        assertEquals(canonical, normalize("https://www.dailymotion.com/video/x8abc12?playlist=x6xyz&autoplay=1"))
        assertEquals(canonical, normalize("https://dai.ly/x8abc12"))
        assertEquals(canonical, normalize("https://www.dailymotion.com/embed/video/x8abc12?autoPlay=1"))
        assertEquals(canonical, normalize("https://geo.dailymotion.com/player/xabc.html?video=x8abc12"))
        val untouched = "https://www.dailymotion.com/playlist/x6xyz"
        assertEquals(untouched, normalize(untouched))
    }

    @Test
    fun formatCatalogGroupsYoutubeVideoAndAudioWithoutDuplicates() {
        val choices = FormatCatalog.buildChoices(
            listOf(
                SourceFormat("137", "mp4", 1920, 1080, 30, "avc1", "none", 2500, 0, 20_000_000),
                SourceFormat("136", "mp4", 1280, 720, 30, "avc1", "none", 1200, 0, 10_000_000),
                SourceFormat("135", "mp4", 854, 480, 30, "avc1", "none", 700, 0, 6_000_000),
                SourceFormat("298", "mp4", 1280, 720, 60, "avc1", "none", 1800, 0, 14_000_000),
                SourceFormat("136b", "mp4", 1280, 720, 30, "avc1", "none", 900, 0, 8_000_000),
                SourceFormat("140", "m4a", 0, 0, 0, "none", "mp4a.40.2", 128, 128, 2_000_000),
                SourceFormat("251", "webm", 0, 0, 0, "none", "opus", 160, 160, 2_200_000)
            )
        )
        val video = choices.filter { it.kind == DownloadFormatKind.VIDEO }
        val audio = choices.filter { it.kind == DownloadFormatKind.AUDIO_ONLY }
        assertEquals(listOf("1080p", "720p · 60fps", "720p", "480p"), video.map { it.label })
        assertTrue(video.first().formatSelector.startsWith("137+140"))
        assertFalse(video.any { it.formatSelector.endsWith("/best") })
        assertEquals(2, audio.size)
        assertTrue(audio.any { it.container == "m4a" })
        assertTrue(audio.any { it.container == "webm" })
    }

    @Test
    fun formatCatalogReadsPortraitInstagramAndDailymotionHeights() {
        val instagram = FormatCatalog.buildChoices(
            listOf(
                SourceFormat("dash-video", "mp4", 608, 1080, 30, "avc1", "none", 1800),
                SourceFormat("dash-audio", "m4a", 0, 0, 0, "none", "mp4a.40.2", 128, 128)
            )
        )
        assertEquals("608p", instagram.first { it.kind == DownloadFormatKind.VIDEO }.label)

        val dailymotion = FormatCatalog.buildChoices(
            listOf(
                SourceFormat("hls-1080", "mp4", 1920, 1080, 30, "avc1", "mp4a.40.2", 3000),
                SourceFormat("hls-380", "mp4", 640, 380, 30, "avc1", "mp4a.40.2", 600)
            )
        )
        assertEquals(listOf("1080p", "380p"), dailymotion.map { it.label })
        assertTrue(dailymotion.first().formatSelector.startsWith("hls-1080"))
    }

    @Test
    fun queueNavigatorStopsInOrderAndKeepsShuffleStable() {
        val ids = listOf(1L, 2L, 3L)
        assertEquals(2L, QueueNavigator.nextId(1L, ids, PlaybackQueueMode.IN_ORDER))
        assertNull(QueueNavigator.nextId(3L, ids, PlaybackQueueMode.IN_ORDER))
        assertNull(QueueNavigator.nextId(1L, listOf(1L), PlaybackQueueMode.IN_ORDER))
        assertEquals(2L, QueueNavigator.nextId(1L, ids, PlaybackQueueMode.SHUFFLE, shuffleNextId = 2L))
        assertNull(QueueNavigator.nextId(1L, ids, PlaybackQueueMode.REPEAT_ONE))
        assertEquals(3L, QueueNavigator.previousId(1L, ids))
    }

    @Test
    fun tempDownloadNamesAreRecognized() {
        assertTrue(MediaLibrarySync.isTempDownloadName("clip_123.f137.mp4"))
        assertTrue(MediaLibrarySync.isTempDownloadName("clip_123.temp.mp4"))
        assertTrue(MediaLibrarySync.isTempDownloadName("clip_123.mp4.part"))
        assertTrue(MediaLibrarySync.isTempDownloadName("clip_123.ytdl"))
        assertFalse(MediaLibrarySync.isTempDownloadName("clip_123.mp4"))
    }
}
