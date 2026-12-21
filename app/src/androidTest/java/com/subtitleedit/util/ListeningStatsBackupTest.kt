package com.subtitleedit.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.library.ListeningDay
import com.subtitleedit.library.MediaLibraryDatabase
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.library.MediaLibraryTrack
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListeningStatsBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sourceName = "stats-source-${System.nanoTime()}.db"
    private val targetName = "stats-target-${System.nanoTime()}.db"
    private val source = open(sourceName)
    private val target = open(targetName)

    private fun open(name: String) = MediaLibraryRepository.open(context, name) { file, duration ->
        MediaLibraryTrack(file.path, "标题\n🎧", "歌手", "专辑", isVideo = true, durationMs = duration)
    }

    @After fun cleanUp() {
        source.close()
        target.close()
        context.deleteDatabase(sourceName)
        context.deleteDatabase(targetName)
    }

    // Exercise the production JSON path without restoring unrelated device preferences.
    private fun backup(): JSONObject {
        val root = JSONObject(SettingsBackupManager.export(context, source))
        return JSONObject().put("schemaVersion", root.getInt("schemaVersion"))
            .put("listeningStats", root.opt("listeningStats"))
    }

    private fun restore(root: JSONObject) = SettingsBackupManager.restore(context, root.toString(), target)

    @Test fun restoresReportsAndDeduplicationAcrossListeningDaysWithoutReplacingCollections() {
        val path = "/missing/曲目.mp4"
        val boundary = LocalDate.of(2026, 11, 14).atTime(ListeningDay.RESET_HOUR, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val start = boundary - 2_000L
        val first = ListeningDay.dateOf(start)
        val second = ListeningDay.dateOf(boundary)
        source.toggleFavorite(path)
        source.recordPlaybackProgress(path, "run", 60_000L, 4_000L, start)
        source.recordListeningInterval(path, "run", start, 4_000L)
        val snapshot = backup()
        target.recordPlaybackProgress("/old.wav", "old", 1_000L, 300L)
        target.recordListeningInterval("/old.wav", "old", start, 300L)
        target.toggleFavorite("/unplayed.wav")
        val playlist = requireNotNull(target.createPlaylist("Keep"))
        target.addTrackToPlaylist(playlist, path)
        target.saveCurrentQueue(listOf("/queued.wav"), 0)
        val before = target.revision.value
        val catalogBefore = target.catalogRevision.value

        repeat(2) { assertEquals(0, restore(snapshot).skippedCount) }

        assertTrue(target.revision.value > before)
        assertEquals(catalogBefore, target.catalogRevision.value)
        assertEquals(source.getAllDailyStats(), target.getAllDailyStats())
        for (day in listOf(first, second)) {
            assertEquals(source.getSessionsForDate(day), target.getSessionsForDate(day))
        }
        assertEquals(source.getTopListeningItems(first, second), target.getTopListeningItems(first, second))
        assertEquals(source.getPlaybackHistory(), target.getPlaybackHistory())
        assertEquals(source.getMostPlayed(), target.getMostPlayed())
        assertEquals("/unplayed.wav", target.getFavorites().single().path)
        assertEquals("/unplayed.wav", target.getNeverPlayedTracks().single().path)
        assertEquals(path, target.getPlaylistTracks(playlist).single().path)
        assertEquals("/queued.wav", target.getCurrentQueue().first.single().path)

        target.recordListeningInterval(path, "run", start, 4_000L)
        assertEquals(source.getAllDailyStats(), target.getAllDailyStats())
        target.recordListeningInterval(path, "run", boundary + 2_000L, 5_000L)
        target.recordPlaybackProgress(path, "run", 60_000L, 9_000L, boundary + 7_000L)
        val today = target.getDailyStatsBetween(second, second).single()
        assertEquals(7_000L, today.durationMs)
        assertEquals(1, today.trackCount)
        assertEquals(1, today.playCount)
        assertEquals(1, target.getPlaybackHistory().single().playCount)
        assertEquals(9_000L, target.getPlaybackHistory().single().positionMs)
    }

    @Test fun preservesLegacyPlayCountsAndHistoryBeyondTheDisplayLimit() {
        MediaLibraryDatabase(context, sourceName).use { helper ->
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO daily_stats VALUES ('2026-11-13',9000,1,4)")
            db.execSQL("""INSERT INTO listening_sessions(media_path,title,listening_date,start_at_ms,
                last_active_at_ms,duration_ms,track_count) VALUES ('/old.wav','Old','2026-11-13',1,9001,9000,4)""")
            db.execSQL("INSERT INTO listening_day_tracks VALUES ('2026-11-13','/old.wav')")
            db.execSQL("INSERT INTO legacy_listening_plays VALUES ('2026-11-13','/old.wav',4)")
        }
        repeat(205) { source.recordPlaybackProgress("/$it.wav", "id$it", 1_000L, 200L) }

        assertEquals(0, restore(backup()).skippedCount)

        assertEquals(4, target.getTopListeningItems("2026-11-13", "2026-11-13").single().playCount)
        assertEquals(source.getPlaybackHistory(300), target.getPlaybackHistory(300))
    }

    @Test fun emptySourceAndOlderBackupsLeaveLocalHistoryAlone() {
        target.recordPlaybackProgress("/local.wav", "local", 1_000L, 200L)
        target.recordListeningInterval("/local.wav", "local", 10_000L, 200L)
        val before = target.revision.value
        val empty = backup()
        assertFalse(empty.has("listeningStats"))
        assertEquals(0, restore(empty).skippedCount)
        assertEquals(0, restore(JSONObject().put("schemaVersion", 1)).skippedCount)
        assertEquals(before, target.revision.value)
        assertEquals("/local.wav", target.getPlaybackHistory().single().path)
        assertEquals(200L, target.getAllDailyStats().single().durationMs)
    }

    @Test fun corruptTrailerRollsBackAllTablesAndReportsOneIssueWithoutLeakingPaths() {
        source.recordPlaybackProgress("/private.wav", "new", 1_000L, 500L)
        source.recordListeningInterval("/private.wav", "new", 10_000L, 500L)
        target.recordPlaybackProgress("/local.wav", "local", 1_000L, 200L)
        target.recordListeningInterval("/local.wav", "local", 10_000L, 200L)
        val before = target.revision.value
        val root = backup()
        val stats = root.getJSONObject("listeningStats")
        val bytes = Base64.getDecoder().decode(stats.getString("gzipBase64"))
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        stats.put("gzipBase64", Base64.getEncoder().encodeToString(bytes))

        val result = restore(root)

        assertEquals(1, result.skippedCount)
        assertEquals(RestoreIssue("音声模式 · 数据统计", RestoreSkipReason.BAD_ENTRY), result.issues.single())
        assertEquals(before, target.revision.value)
        assertEquals("/local.wav", target.getPlaybackHistory().single().path)
        target.recordListeningInterval("/local.wav", "local", 10_000L, 200L)
        assertEquals(200L, target.getAllDailyStats().single().durationMs)
    }
}
