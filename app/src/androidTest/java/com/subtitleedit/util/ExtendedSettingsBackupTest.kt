package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.subtitleedit.library.MediaLibraryRepository
import com.subtitleedit.library.MediaLibraryTrack
import com.subtitleedit.player.MainPlayerSession
import com.subtitleedit.player.MainPlayerSessionStore
import com.subtitleedit.player.PlayerBookmark
import com.subtitleedit.player.PlayerBookmarkStore
import com.subtitleedit.player.PlayerPlayMode
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerQueueSource
import com.subtitleedit.player.PlayerQueueSourceKind
import com.subtitleedit.player.RealtimeSubtitlePreferences
import com.subtitleedit.player.RealtimeWindowPlacement
import com.subtitleedit.translation.PageTranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** These tests replace real preference values. Run only with the isolated CI application ID. */
@RunWith(AndroidJUnit4::class)
class ExtendedSettingsBackupTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = SettingsManager.getInstance(app)
    private val player get() = PlayerPreferences.getInstance(app)
    private var original = emptyMap<String, Map<String, *>>()
    private fun backup() = JSONObject().put("schemaVersion", 1)
    private fun restore(root: JSONObject) = SettingsBackupManager.restore(app, root.toString())
    private fun typed(type: String, value: Any) = JSONObject().put("type", type).put("value", value)

    @Before fun requireIsolation() {
        assumeTrue(app.packageName.endsWith(".ci"))
        original = listOf(
            "realtime_subtitle", "subtitle_edit_settings", "subtitle_edit_credentials", "player_settings",
            "main_player_session", "favorite_directories", "media_folder_view", "media_album_view",
            "media_singer_view", "media_artist_view", "media_composer_view", "media_genre_view",
        ).associateWith { app.getSharedPreferences(it, 0).all.toMap() }
    }

    @After fun restorePreferenceFiles() {
        original.forEach { (name, values) ->
            val editor = app.getSharedPreferences(name, 0).edit().clear()
            for ((key, value) in values) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            assertTrue(editor.commit())
        }
    }

    @Test fun realFileRestoresRealtimeOptionsAndPortableCredentialsWithoutDeletingLocalProviders() = runBlocking {
        val realtime = RealtimeSubtitlePreferences(app)
        val prefs = app.getSharedPreferences("realtime_subtitle", 0)
        val originalDir = settings.getSoftwareDirectoryPath()
        val file = File.createTempFile("settings-test", ".json", app.cacheDir)
        val uri = Uri.fromFile(file)
        val title = "测试平台-${UUID.randomUUID()}"
        val source = settings.addAiProvider(title, AiProviderConfig.CUSTOM)
        try {
            settings.setSoftwareDirectory(app.cacheDir.path)
            val options = realtime.options.copy(
                fontSize = 22, opacity = 60, includeTimes = true,
                language = AsrLanguageCatalog.senseVoiceOptions.first { it.id == "ja" },
                translation = realtime.translation.copy(
                    enabled = true, bilingual = false, engine = PageTranslationEngine.BAIDU,
                    followDefault = false, target = PageTranslationLanguage.ENGLISH,
                ),
            )
            val placement = RealtimeWindowPlacement(0.31f, 0.47f, 378, 215)
            realtime.options = options.copy(saveFileName = "not-in-backup", includeTranslations = true)
            realtime.placement = placement
            settings.setAiApiKeys(source.id, listOf("demo-api-1", "demo-api-2"))
            settings.setPageTranslationBaiduCredentials("demo-app", "demo-secret")
            SettingsBackupManager.exportTo(app, uri)
            val json = JSONObject(file.readText())
            assertFalse(json.toString().contains("not-in-backup"))
            assertEquals(12, json.getJSONObject("realtimeSubtitle").length())
            val credentials = json.getJSONObject("credentials")
            assertEquals("demo-secret", credentials.getJSONObject("baiduTranslation").getString("secretKey"))
            assertEquals("demo-api-1", credentials.getJSONObject("aiApiKeys").getJSONArray(source.id).getString(0))

            settings.setPageTranslationBaiduCredentials("", "")
            settings.removeAiProvider(source.id)
            val local = settings.addAiProvider(title, AiProviderConfig.CUSTOM)
            settings.setAiApiKey(local.id, "local-key")
            prefs.edit().clear().apply()
            repeat(2) {
                val result = SettingsBackupManager.restoreFrom(app, uri)
                assertEquals(result.issues.toString(), 0, result.skippedCount)
                assertEquals(options, realtime.options)
                assertEquals(placement, realtime.placement)
                assertEquals("demo-app", settings.getPageTranslationBaiduAppId())
                assertEquals("demo-secret", settings.getPageTranslationBaiduSecretKey())
                assertEquals(listOf("demo-api-1", "demo-api-2"), settings.getAiApiKeys(source.id).values)
                assertEquals("local-key", settings.getAiApiKey(local.id))
                assertNotEquals(settings.getAiProviderConfig(local.id).displayName, settings.getAiProviderConfig(source.id).displayName)
            }
        } finally {
            settings.setSoftwareDirectory(originalDir)
            file.delete()
        }
    }

    @Test fun legacyOmissionsInvalidFieldsAndPartialCredentialsPreserveLocalValues() {
        val realtime = RealtimeSubtitlePreferences(app)
        realtime.options = realtime.options.copy(fontSize = 19, includeTimes = true,
            translation = realtime.translation.copy(engine = PageTranslationEngine.BAIDU, followDefault = false))
        settings.setPageTranslationBaiduCredentials("existing-id", "existing-key")
        val before = realtime.options
        assertEquals(0, restore(backup()).skippedCount)
        assertEquals(before, realtime.options)
        val invalid = backup()
            .put("credentials", JSONObject().put("baiduTranslation", JSONObject().put("appId", "hidden-id")))
            .put("realtimeSubtitle", JSONObject().put("font_size", typed("int", 17))
                .put("include_times", typed("int", 0)).put("opacity", typed("int", 42))
                .put("translation_engine", typed("string", "")).put("model_type", typed("string", "retired")))
        val result = restore(invalid)
        assertEquals(4, result.skippedCount)
        assertFalse(result.issues.toString().contains("hidden-id"))
        assertEquals("existing-id", settings.getPageTranslationBaiduAppId())
        assertEquals("existing-key", settings.getPageTranslationBaiduSecretKey())
        assertEquals(19, realtime.options.fontSize)
        assertTrue(realtime.options.includeTimes)
        assertEquals(42, realtime.options.opacity)
        assertTrue(realtime.translation.followDefault)
    }

    @Test fun incompleteModelGroupCannotMixRestoredModelWithLocalTokens() {
        val model = File.createTempFile("backup-model", ".onnx", app.cacheDir)
        val tokens = File.createTempFile("backup-tokens", ".txt", app.cacheDir)
        val prefs = app.getSharedPreferences("subtitle_edit_settings", 0)
        val modelKey = "sensevoice_model_path"
        val tokensKey = "sensevoice_tokens_path"
        try {
            model.writeText("test")
            tokens.writeText("test")
            prefs.edit().putString(modelKey, "local-model").putString(tokensKey, "local-tokens").apply()
            val fields = JSONObject().put(modelKey, typed("string", model.path))
            val root = backup().put("settings", fields)
            assertEquals(RestoreSkipReason.GROUP, restore(root).issues.single().reason)
            fields.put(tokensKey, typed("string", ""))
            assertEquals(2, restore(root).skippedPaths)
            assertEquals("local-model", prefs.getString(modelKey, null))
            assertEquals("local-tokens", prefs.getString(tokensKey, null))
            fields.put(tokensKey, typed("string", tokens.path))
            assertEquals(0, restore(root).skippedCount)
            assertEquals(model.path, prefs.getString(modelKey, null))
            assertEquals(tokens.path, prefs.getString(tokensKey, null))
        } finally {
            model.delete()
            tokens.delete()
        }
    }

    @Test fun collectionsBookmarksAndSessionMergeWithLocalDataAndRemapPlaylistIds() {
        val sourceName = "source-${UUID.randomUUID()}.db"
        val targetName = "target-${UUID.randomUUID()}.db"
        fun open(name: String) = MediaLibraryRepository.open(app, name) { file, duration ->
            MediaLibraryTrack(file.path, "标题", "歌手", "专辑", durationMs = duration)
        }
        val source = open(sourceName)
        val target = open(targetName)
        val path = "/backup-audio/${UUID.randomUUID()}.flac"
        val session = MainPlayerSessionStore(app)
        val marks = PlayerBookmarkStore.create(app.filesDir)
        try {
            val id = checkNotNull(source.createPlaylist("同名歌单"))
            source.createPlaylist("空歌单")
            source.addTrackToPlaylist(id, path, 91000)
            source.addTrackToPlaylist(id, "/two")
            source.toggleFavorite(path, 91000)
            val queue = listOf(path, "/two", path)
            source.saveCurrentQueue(queue, 2, allowDuplicates = true)
            session.save(MainPlayerSession(queue, 2, PlayerPlayMode.REPEAT_ALL, 10000,
                PlayerQueueSource(PlayerQueueSourceKind.PLAYLIST, id.toString()), true))
            player.saveLastPosition(path, 4_000_000_000L)
            assertTrue(marks.save(path, listOf(PlayerBookmark(1000, 100, "开场"))))
            val playback = JSONObject(SettingsBackupManager.export(app, source)).getJSONObject("playback")
            val root = backup().put("playback", playback)
            session.clear()
            player.saveLastPosition(path, 0)
            marks.save(path, listOf(PlayerBookmark(2000, 200, "本机")))
            target.toggleFavorite("/local")
            target.createPlaylist("仅本机")
            val localId = checkNotNull(target.createPlaylist("同名歌单"))
            target.addTrackToPlaylist(localId, "/local")
            target.saveCurrentQueue(listOf("/local"), 0)
            val collections = playback.getJSONObject("collections")
            val encoded = collections.getString("gzipBase64")
            val bytes = Base64.getDecoder().decode(encoded)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            collections.put("gzipBase64", Base64.getEncoder().encodeToString(bytes))
            fun load() = SettingsBackupManager.restore(app, root.toString(), target)
            assertTrue(load().skippedCount > 0)
            assertEquals("/local", target.getCurrentQueue().first.single().path)
            assertEquals("/local", target.getFavorites().single().path)
            assertEquals("/local", target.getPlaylistTracks(localId).single().path)
            assertNull(session.read())
            collections.put("gzipBase64", encoded)
            repeat(2) {
                assertEquals(0, load().skippedCount)
                assertEquals(setOf(path, "/local"), target.getFavorites().map { it.path }.toSet())
                assertEquals(listOf("/local", path, "/two"), target.getPlaylistTracks(localId).map { it.path })
                assertEquals(91000L, target.getPlaylistTracks(localId)[1].durationMs)
                assertEquals(3, target.getPlaylists().count { !it.isSystem })
                assertEquals(queue, target.getCurrentQueue().first.map { it.path })
                assertEquals(2, target.getCurrentQueue().second)
                assertEquals(localId.toString(), session.read()?.queueSource?.key)
                assertEquals(2, session.read()?.index)
                assertEquals(10000L, session.read()?.positionMs)
                assertEquals(4_000_000_000L, player.lastPosition(path))
                assertEquals(listOf("开场", "本机"), marks.load(path).map { it.label })
            }
            val bad = JSONObject().put("positions", JSONObject().put(path, 3).put("/private", -1))
                .put("bookmarks", JSONObject().put(path, "invalid")).put("session", JSONObject())
            val result = restore(backup().put("playback", bad))
            assertEquals(3, result.skippedCount)
            assertFalse(result.issues.toString().contains(path))
            assertEquals(4_000_000_000L, player.lastPosition(path))
            assertEquals(2, marks.load(path).size)
            assertEquals(2, session.read()?.index)
        } finally {
            marks.save(path, emptyList())
            source.close()
            target.close()
            app.deleteDatabase(sourceName)
            app.deleteDatabase(targetName)
        }
    }
}
