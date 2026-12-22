package com.subtitleedit.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CustomAiProviderSettingsTest {
    @Test
    fun savedRetryCountsExcludeTheFirstRequestOnEveryKey() = runBlocking {
        val settings = SettingsManager.getInstance(ApplicationProvider.getApplicationContext<Context>())
        val provider = settings.addAiProvider("切换 ${UUID.randomUUID()}", AiProviderConfig.CUSTOM)
        try {
            settings.setAiApiKeyEntries(provider.id, listOf(AiApiKey("A", 1), AiApiKey("B")))
            val file = settings.getAiApiKeys(provider.id).forFile()
            try {
                val sent = mutableListOf<String>()
                file.requestWithRetry { key, attempt ->
                    sent += key
                    if (attempt < 6) throw AiHttpException(429, "busy", "0")
                }
                assertEquals(listOf("A", "A", "B", "B", "B", "B"), sent)
                assertEquals("B", file.next())
            } finally {
                file.releaseFile()
            }
        } finally {
            settings.removeAiProvider(provider.id)
        }
    }

    @Test
    fun orderedKeysStayEncryptedAndIsolatedAcrossBackupAndRestore() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val first = settings.addAiProvider("多密钥 ${UUID.randomUUID()}", AiProviderConfig.CUSTOM)
        val second = settings.addAiProvider("独立轮询 ${UUID.randomUUID()}", AiProviderConfig.CUSTOM)
        val credentials = context.getSharedPreferences("subtitle_edit_credentials", Context.MODE_PRIVATE)
        val field = "ai_api_key_${first.id}"
        val expected = listOf("first-key", "second-key", "third-key")
        try {
            settings.setAiApiKeys(first.id, listOf(" first-key ", "", "second-key", "first-key", "third-key"))
            settings.setAiApiKeys(second.id, expected)
            val stored = credentials.getString(field, null).orEmpty()
            assertTrue(AiApiKeyStore.isKeystoreEncrypted(stored))
            assertFalse(expected.any(stored::contains))
            assertEquals("first-key", settings.getAiApiKeys(first.id).next())
            assertEquals("first-key", settings.getAiApiKeys(second.id).next())

            val backup = JSONObject(SettingsBackupManager.export(context))
            assertFalse(backup.getJSONObject("settings").has(field))
            val exported = backup.getJSONObject("credentials").getJSONObject("aiApiKeys").getJSONArray(first.id)
            assertEquals(expected, List(exported.length()) { exported.getString(it) })
            assertEquals("second-key", settings.getAiApiKeys(first.id).next())

            fun restore(keys: JSONArray) = SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1)
                .put("credentials", JSONObject().put("aiApiKeys", JSONObject().put(first.id, keys)))
                .toString())
            settings.setAiApiKey(first.id, "replacement")
            assertEquals(listOf("replacement"), settings.getAiApiKeys(first.id).values)
            assertEquals(0, restore(exported).skippedSettings)
            assertEquals(expected, settings.getAiApiKeys(first.id).values)
            assertEquals("first-key", settings.getAiApiKeys(first.id).next())
            assertEquals("second-key", settings.getAiApiKeys(second.id).next())
            assertEquals(1, restore(JSONArray().put("bad").put(7)).skippedSettings)
            assertEquals(1, restore(JSONArray().put("")).skippedSettings)
            assertEquals(expected, settings.getAiApiKeys(first.id).values)
            val entries = listOf(AiApiKey("first-key", 2), AiApiKey("second-key", 1), AiApiKey("third-key", 5))
            settings.setAiApiKeyEntries(first.id, entries)
            val encrypted = credentials.getString(field, null).orEmpty()
            assertTrue(AiApiKeyStore.isKeystoreEncrypted(encrypted))
            assertFalse(expected.any(encrypted::contains))
            val retryBackup = JSONObject(SettingsBackupManager.export(context))
                .getJSONObject("credentials").getJSONObject("aiApiKeys").getJSONArray(first.id)
            settings.setAiApiKey(first.id, "temporary")
            assertEquals(0, restore(retryBackup).skippedSettings)
            assertEquals(entries, settings.getAiApiKeys(first.id).entries)
            assertEquals(
                expected + expected + "first-key",
                List(7) {
                    val file = settings.getAiApiKeys(first.id).forFile()
                    try { file.next() } finally { file.releaseFile() }
                }
            )
            retryBackup.getJSONObject(0).put("weight", 0)
            assertEquals(1, restore(retryBackup).skippedSettings)
            assertEquals(entries, settings.getAiApiKeys(first.id).entries)
            assertEquals(0, restore(exported).skippedSettings)
            assertEquals(listOf(3, 3, 3), settings.getAiApiKeys(first.id).entries.map { it.retryCount })
            assertTrue(settings.removeAiProvider(first.id))
            assertFalse(credentials.contains(field))
        } finally {
            settings.removeAiProvider(first.id)
            settings.removeAiProvider(second.id)
        }
    }

    @Test
    fun sameTemplateSettingsAreIndependentAndDeletingResetsOnlyAffectedSelections() {
        val settings = SettingsManager.getInstance(ApplicationProvider.getApplicationContext())
        val selections = listOf(settings.getAiProvider(), settings.getAiTranslationProvider(), settings.getAiPunctuationProvider())
        val builtinEndpoint = settings.getAiBaseUrl(AiProviderConfig.CUSTOM)
        val first = settings.addAiProvider("第一平台 ${UUID.randomUUID()}", AiProviderConfig.CUSTOM)
        val second = settings.addAiProvider("第二平台 ${UUID.randomUUID()}", AiProviderConfig.CUSTOM)
        try {
            settings.setAiApiKey(first.id, "first-key")
            settings.setAiApiKey(second.id, "second-key")
            settings.setAiBaseUrl(first.id, "https://first.example/v1")
            settings.setAiBaseUrl(second.id, "https://second.example/v1")
            settings.setAiModel(first.id, "first-model")
            settings.setAiModel(second.id, "second-model")
            settings.setAiProvider(first.id)
            settings.setAiTranslationProvider(first.id)
            settings.setAiPunctuationProvider(second.id)

            assertEquals("first-key", settings.getAiApiKey(first.id))
            assertEquals("second-key", settings.getAiApiKey(second.id))
            assertEquals("https://first.example/v1", settings.getAiBaseUrl(first.id))
            assertEquals("https://second.example/v1", settings.getAiBaseUrl(second.id))
            assertEquals(builtinEndpoint, settings.getAiBaseUrl(AiProviderConfig.CUSTOM))
            assertTrue(settings.removeAiProvider(first.id))
            assertEquals(AiProviderConfig.SILICONFLOW, settings.getAiProvider())
            assertEquals(AiProviderConfig.SILICONFLOW, settings.getAiTranslationProvider())
            assertEquals(second.id, settings.getAiPunctuationProvider())
            assertEquals("second-model", settings.getAiModel(second.id))
            assertEquals("", settings.getAiApiKey(first.id))
            assertFalse(settings.exportSettingsSnapshot().keys.any { it.endsWith("_${first.id}") })
            assertFalse(settings.removeAiProvider(AiProviderConfig.OPENAI))
        } finally {
            settings.removeAiProvider(first.id)
            settings.removeAiProvider(second.id)
            settings.setAiProvider(selections[0])
            settings.setAiTranslationProvider(selections[1])
            settings.setAiPunctuationProvider(selections[2])
        }
    }

    @Test
    fun backupRestoresPlatformMetadataScopedSettingsSelectionsAndCredentials() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager.getInstance(context)
        val selections = listOf(settings.getAiProvider(), settings.getAiTranslationProvider(), settings.getAiPunctuationProvider())
        val remote = settings.addAiProvider("备份平台 ${UUID.randomUUID()}", AiProviderConfig.CUSTOM)
        val local = settings.addAiProvider("备份本地 ${UUID.randomUUID()}", AiProviderConfig.LOCAL)
        try {
            settings.setAiApiKey(remote.id, "backup-api-key")
            settings.setAiBaseUrl(remote.id, "https://backup.example/v1")
            settings.setAiModel(remote.id, "translate-model")
            settings.setAiPunctuationModel(remote.id, "punctuation-model")
            settings.setAiReasoningLevel(AiProviderConfig.ReasoningLevel.HIGH, remote.id)
            settings.setAiPunctuationReasoningLevel(AiProviderConfig.ReasoningLevel.LOW, remote.id)
            settings.setAiSubtitlesPerRequest(remote.id, 321)
            settings.setAiSubtitlesPerRequest(local.id, 37)
            settings.setAiLocalTranslationThinkingEnabled(true, local.id)
            settings.setAiLocalPunctuationThinkingEnabled(true, local.id)
            settings.setAiProvider(remote.id)
            settings.setAiTranslationProvider(remote.id)
            settings.setAiPunctuationProvider(local.id)

            val exported = JSONObject(SettingsBackupManager.export(context))
            val exportedSettings = exported.getJSONObject("settings")
            val aiSettings = JSONObject()
            exportedSettings.keys().forEach { key ->
                if (key == "ai_custom_providers" || key in setOf("ai_provider", "ai_translation_provider", "ai_punctuation_provider") ||
                    key.endsWith("_${remote.id}") || key.endsWith("_${local.id}")
                ) aiSettings.put(key, exportedSettings.get(key))
            }
            val apiKeys = exported.getJSONObject("credentials").getJSONObject("aiApiKeys")
            assertEquals("backup-api-key", apiKeys.getString(remote.id))
            assertTrue(exportedSettings.getJSONObject("ai_custom_providers").getString("value").contains(remote.id))

            settings.removeAiProvider(remote.id)
            settings.removeAiProvider(local.id)
            assertFalse(settings.getAiProviders().any { it.id == remote.id })

            SettingsBackupManager.restore(context, JSONObject()
                .put("schemaVersion", 1)
                .put("settings", aiSettings)
                .put("credentials", JSONObject().put("aiApiKeys", JSONObject().put(remote.id, apiKeys.getString(remote.id))))
                .toString())

            assertEquals(remote, settings.getAiProviderConfig(remote.id))
            assertEquals(local, settings.getAiProviderConfig(local.id))
            assertEquals("backup-api-key", settings.getAiApiKey(remote.id))
            assertEquals("https://backup.example/v1", settings.getAiBaseUrl(remote.id))
            assertEquals("translate-model", settings.getAiModel(remote.id))
            assertEquals("punctuation-model", settings.getAiPunctuationModel(remote.id))
            assertEquals(AiProviderConfig.ReasoningLevel.HIGH, settings.getAiReasoningLevel(remote.id))
            assertEquals(AiProviderConfig.ReasoningLevel.LOW, settings.getAiPunctuationReasoningLevel(remote.id))
            assertEquals(321, settings.getAiSubtitlesPerRequest(remote.id))
            assertEquals(37, settings.getAiSubtitlesPerRequest(local.id))
            assertTrue(settings.isAiLocalTranslationThinkingEnabled(local.id))
            assertTrue(settings.isAiLocalPunctuationThinkingEnabled(local.id))
            assertEquals(remote.id, settings.getAiProvider())
            assertEquals(remote.id, settings.getAiTranslationProvider())
            assertEquals(local.id, settings.getAiPunctuationProvider())
        } finally {
            settings.removeAiProvider(remote.id)
            settings.removeAiProvider(local.id)
            settings.setAiProvider(selections[0])
            settings.setAiTranslationProvider(selections[1])
            settings.setAiPunctuationProvider(selections[2])
        }
    }
}
