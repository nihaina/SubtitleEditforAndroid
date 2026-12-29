package com.subtitleedit

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.chat.ChatActivity
import com.subtitleedit.chat.ChatAttachment
import com.subtitleedit.chat.ChatBackend
import com.subtitleedit.chat.ChatBackendConfig
import com.subtitleedit.chat.ChatConversation
import com.subtitleedit.chat.ChatHistoryStore
import com.subtitleedit.chat.ChatLaunchConfiguration
import com.subtitleedit.chat.ChatUiMessage
import com.subtitleedit.chat.ChatViewModel
import com.subtitleedit.chat.withGemmaMedia
import com.subtitleedit.localllm.GemmaDefaults
import com.subtitleedit.localllm.GemmaModelSelection
import com.subtitleedit.localllm.LiteRtModelFileResolver
import com.subtitleedit.localllm.LocalLlmEngine
import com.subtitleedit.localllm.LocalLlmInput
import com.subtitleedit.localllm.CONTEXT_SUMMARY_PROMPT
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.AiApiKeys
import com.subtitleedit.util.AiProviderConfig
import com.subtitleedit.util.AiTranslationConversation
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** Opt-in only. Place a Gemma 4 .litertlm in the isolated .ci app's cache, then pass
 * -e gemmaModel <filename>. No network access or additional permissions are required. */
@RunWith(AndroidJUnit4::class)
class GemmaRuntimeTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val args = InstrumentationRegistry.getArguments()
    private val keys = AiApiKeys(emptyList<String>())
    private val enableMtp get() = args.getString("mtp")?.toBoolean()
        ?: args.getString("expectMtp")?.toBoolean() ?: GemmaDefaults.ADAPTIVE_MTP

    @Test fun chatHistoryRetainsOldTimingsAndSavesFirstTokenLatency() = runBlocking<Unit> {
        assumeTrue(app.packageName.endsWith(".ci"))
        val history = ChatHistoryStore(app)
        if (args.getString("expectLegacy") == "true") {
            val old = history.list().flatMap { history.load(it.id)!!.messages }
            assertTrue(old.any { it.role == "assistant" && it.outputTokens > 0 &&
                it.generationMs > 0 && it.firstTokenMs == -1L && it.content.isNotBlank() })
        }
        val assistant = ChatBackend.ChatMessage(
            "assistant", "GemmaTimingFixture", outputTokens = 60, generationMs = 3312, firstTokenMs = 362
        )
        val id = history.append(title = "Timing", type = ChatHistoryStore.TYPE_CHAT, messages = listOf(assistant))
        try {
            assertEquals(assistant, history.load(id)!!.messages.single())
            assertTrue(history.search("GemmaTimingFixture").any { it.sessionId == id })
        } finally {
            history.delete(id)
        }
    }

    private fun modelUri(): Uri {
        val name = args.getString("gemmaModel")
        assumeTrue(app.packageName.endsWith(".ci") && name != null)
        require(name != null && name == File(name).name && name.endsWith(".litertlm"))
        val file = File(app.cacheDir, name)
        check(file.isFile) { "Missing test model" }
        return FileProvider.getUriForFile(app, "${app.packageName}.provider", file)
    }

    @Test fun ordinaryReplyCanExceed1024Tokens() = runBlocking<Unit> {
        val path = modelUri().toString()
        val config = ChatBackendConfig(
            AiProviderConfig.LOCAL, keys, "Gemma 4", "", localModelPath = path,
            localTemperature = 0f, thinkingEnabled = false,
        )
        // A finite table with distinct rows avoids inviting the model to continue a sequence.
        val colors = listOf("red", "blue", "green", "gold", "white", "black", "orange", "pink")
        val items = listOf("coat", "hat", "book", "chair", "bag", "ball", "cup", "box", "pen", "shoe")
        val lines = colors.flatMap { color -> items.map { "The $color $it is on the shelf." } }
            .mapIndexed { i, line -> "[${i + 101}] $line" }.joinToString("\n")
        try {
            ActivityScenario.launch(LlmSettingsActivity::class.java).use {
                val loaded = withTimeout(240_000) {
                    LocalLlmEngine.load(app, path, config.localContextSize, config.localPreferGpu)
                }
                assertTrue(loaded.error, loaded.loaded)
                val chat = ChatConversation(config, context = app)
                val reply = withTimeout(240_000) {
                    chat.sendUserMessage("Repeat this entire text exactly, including the END marker.\n\n$lines\nEND")
                }
                Log.i(TAG, "Long reply backend=${loaded.backend}, tokens=${reply.outputTokens}, ms=${reply.generationMs}")
                assertTrue("Decoded ${reply.outputTokens} tokens", reply.outputTokens > 1024)
                assertTrue(reply.text.contains("END"))
            }
        } finally {
            LocalLlmEngine.unload()
        }
    }

    @Test fun automaticCompactionPreservesFactsWithoutLeakingTheSummary() = runBlocking<Unit> {
        val path = modelUri().toString()
        val config = ChatBackendConfig(
            AiProviderConfig.LOCAL, keys, "Gemma 4", "", localModelPath = path,
            localContextSize = 1024, localTemperature = 0f, thinkingEnabled = false,
        )
        val fact = "请牢记，海港项目的唯一代号是 IRIS42。"
        fun paddedPrompt(repeats: Int) = fact + "以下重复字符仅作填充，可忽略。" + "测试内容".repeat(repeats) +
            "请记住上述项目代号，只回复 OK。"
        // Gemma encodes each repeated chunk as two tokens. Restored chats have no KV count.
        val longPrompt = paddedPrompt(370)
        val question = "海港项目的代号是什么？只回答代号。"
        val history = ChatHistoryStore(app)
        var session: String? = null
        try {
            ActivityScenario.launch(LlmSettingsActivity::class.java).use {
                val loaded = withTimeout(180_000) { LocalLlmEngine.load(app, path, 1024, true) }
                assertTrue(loaded.error, loaded.loaded)
                val chat = ChatConversation(config, context = app)
                val first = withTimeout(90_000) { chat.sendUserMessage(longPrompt) }
                val original = chat.snapshot()
                assertEquals(first.messages, original)
                session = history.append(title = "Compaction test", type = ChatHistoryStore.TYPE_CHAT, messages = first.messages)
                val transitions = mutableListOf<Boolean>()
                val visible = StringBuilder()
                val second = withTimeout(90_000) {
                    chat.sendUserMessage(question, onEvent = { event ->
                        when (event) {
                            is ChatBackend.Event.ContextCompaction -> transitions += event.active
                            is ChatBackend.Event.TextDelta -> visible.append(event.text)
                            is ChatBackend.Event.ReasoningDelta -> fail("Summary reasoning reached the user")
                            else -> Unit
                        }
                    })
                }
                assertEquals(listOf(true, false), transitions)
                assertEquals(second.text, visible.toString())
                assertEquals(listOf("user", "assistant"), second.messages.map { it.role })
                assertEquals(question, second.messages.first().content)
                val working = chat.snapshot()
                Log.i(TAG, "Compacted messages=${working.size}, summaryChars=${working.getOrNull(1)?.content?.length}, reply=${second.text.take(60)}")
                assertTrue(working.any { it.content.startsWith("此前对话上下文摘要：") && it.content.contains("IRIS42") })
                assertTrue(second.text.contains("IRIS42"))
                assertFalse(second.text.contains("摘要"))
                assertFalse(working.any { it.content == longPrompt || it.content.contains(CONTEXT_SUMMARY_PROMPT) })
                history.append(id = session, title = "Compaction test", type = ChatHistoryStore.TYPE_CHAT, messages = second.messages)
                assertEquals(first.messages + second.messages, history.load(requireNotNull(session))!!.messages)
                val followUp = withTimeout(60_000) { chat.sendUserMessage("再说一次项目代号。") }
                assertTrue(followUp.text.contains("IRIS42"))

                val saved = listOf(original.first().copy(content = paddedPrompt(184)), original.last())
                val restored = ChatConversation(config, initialMessages = saved, context = app)
                try {
                    restored.sendUserMessage(question, onEvent = { event ->
                        if (event is ChatBackend.Event.ContextCompaction && event.active) restored.cancel()
                    })
                    fail("Cancelling compression must cancel the pending turn")
                } catch (expected: CancellationException) {
                    assertEquals(saved, restored.snapshot())
                }
                val disabled = ChatConversation(config.copy(localAutoCompact = false), initialMessages = original, context = app)
                val plain = withTimeout(60_000) {
                    disabled.sendUserMessage("只回复 42", onEvent = { event ->
                        assertFalse(event is ChatBackend.Event.ContextCompaction)
                    })
                }
                assertTrue(plain.text.contains("42"))
                assertEquals(original + plain.messages, disabled.snapshot())
            }
        } finally {
            LocalLlmEngine.unload()
            session?.let { history.delete(it) }
        }
    }

    @Test fun providedAudioProducesModelReply() = runBlocking<Unit> {
        val uri = modelUri()
        val audio = File(app.cacheDir, args.getString("audioName") ?: "record-user.wav")
        assumeTrue(audio.isFile)
        val config = ChatBackendConfig(
            AiProviderConfig.LOCAL, keys, "Gemma 4", "", thinkingEnabled = false,
            localModelPath = uri.toString(), localContextSize = args.getString("contextTokens")?.toInt() ?: 8192,
            localTemperature = 0f, localPreferGpu = args.getString("gpu") != "false", localMtpEnabled = enableMtp,
        )
        try {
            val loaded = withTimeout(240_000) {
                LocalLlmEngine.load(app, config.localModelPath, config.localContextSize, config.localPreferGpu, config.localMtpEnabled)
            }
            assertTrue(loaded.error, loaded.loaded)
            val reply = withTimeout(180_000) {
                withGemmaMedia(app, listOf(ChatAttachment(Uri.fromFile(audio), audio.name, true))) { inputs ->
                    ChatConversation(config, context = app).sendUserMessage(
                        "请转写这段音频，只输出听到的内容。",
                        inputs = inputs,
                    ).text
                }
            }
            Log.i(TAG, "provided audio reply=${reply.take(300)}")
            assertTrue(reply.isNotBlank())
        } finally {
            LocalLlmEngine.unload()
        }
    }
    @Test fun streamMediaCancelAndTranslate() = runBlocking<Unit> {
        val uri = modelUri()
        val preferGpu = args.getString("gpu") != "false"
        val path = if (args.getString("useFile") == "true") {
            Uri.fromFile(File(app.cacheDir, requireNotNull(uri.lastPathSegment))).toString()
        } else uri.toString()
        val settings = SettingsManager.getInstance(app)
        val oldPath = settings.getLlmModelPath()
        val oldGpu = settings.isLlmGpuPreferred()
        val oldMtp = settings.isLlmMtpEnabled()
        val oldSize = settings.getLlmContextSize()
        val size = args.getString("contextTokens")?.toInt() ?: 4096
        try {
            settings.setLlmModelPath(path)
            settings.setLlmGpuPreferred(preferGpu)
            settings.setLlmMtpEnabled(enableMtp)
            settings.setLlmContextSize(size)
            LiteRtModelFileResolver.clearCopies(app)
            val result = withTimeout(240_000) { LocalLlmEngine.load(app, path, size, preferGpu, enableMtp) }
            assertTrue(result.error, result.loaded)
            assertEquals(result.backend, LocalLlmEngine.loadedBackend(app, path, size, preferGpu, enableMtp))
            if (preferGpu) assertEquals("", LocalLlmEngine.loadedBackend(app, path, size, true, !enableMtp))
            assertEquals("", LocalLlmEngine.loadedBackend(app, path, size / 2, preferGpu, enableMtp))
            val cache = File(app.cacheDir, "litertlm-models").listFiles().orEmpty().sumOf { it.length() }
            Log.i(TAG, "backend=${result.backend}, PSS=${result.memoryBytes}, copiedBytes=$cache")
            if (args.getString("expectDirect") == "true") assertEquals(0L, cache)
            if (args.getString("expectGpu") == "true") assertTrue(result.backend.startsWith("GPU"))
            if (args.getString("expectMtp") == "true") assertEquals("GPU + MTP", result.backend)
            if (!enableMtp) assertNotEquals("GPU + MTP", result.backend)
            if (!preferGpu) assertEquals("CPU", result.backend)
            fun chat(thinking: Boolean = false) = ChatConversation(
                ChatBackendConfig(
                    AiProviderConfig.LOCAL, keys, "Gemma 4", "", thinkingEnabled = thinking,
                    localModelPath = path, localContextSize = size, localPreferGpu = preferGpu, localMtpEnabled = enableMtp,
                    localTemperature = 0f, localThinkingBudget = 512,
                ), context = app,
            )
            suspend fun ask(
                conversation: ChatConversation, prompt: String, vararg inputs: LocalLlmInput,
            ): String {
                val text = StringBuilder()
                val reasoning = StringBuilder()
                val turn = withTimeout(120_000) {
                    conversation.sendUserMessage(prompt, inputs = inputs.toList(), onEvent = {
                        if (it is ChatBackend.Event.TextDelta) text.append(it.text)
                        if (it is ChatBackend.Event.ReasoningDelta) reasoning.append(it.text)
                    })
                }
                Log.i(TAG, "visible=${turn.text.take(100)}, thoughtChars=${reasoning.length}, tokens=${turn.outputTokens}, ms=${turn.generationMs}")
                assertTrue(turn.text.isNotBlank())
                assertEquals(text.toString(), turn.text)
                assertEquals(reasoning.toString(), turn.messages.last().reasoningContent)
                assertFalse(turn.text.contains("<|channel>"))
                assertTrue(turn.outputTokens > 0)
                assertTrue(turn.firstTokenMs in 0L..turn.generationMs)
                assertEquals(turn.firstTokenMs, turn.messages.last().firstTokenMs)
                return turn.text
            }

            val plain = chat()
            assertTrue(ask(plain, "Reply with only the number 42.").contains("42"))
            if (args.getString("short") != "true") {
                assertTrue(ask(plain, "Add one to your last answer. Only digits.").contains("43"))
                val thinking = chat(true)
                assertTrue(ask(thinking, "What is 18 times 7? Answer with digits.").contains("126"))
                assertTrue(thinking.snapshot().last().reasoningContent.isNotBlank())

                val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.RED)
                val png = ByteArrayOutputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                    it.toByteArray()
                }
                bitmap.recycle()
                val image = chat()
                assertTrue(ask(image, "Name this color in one English word.", LocalLlmInput.ImageBytes(png))
                    .contains("red", ignoreCase = true))
                val audio = File(app.cacheDir, "gemma-speech.wav")
                if (audio.isFile) {
                    val reply = withGemmaMedia(app, listOf(ChatAttachment(Uri.fromFile(audio), audio.name, true))) {
                        ask(chat(), "Transcribe the English speech.", *it.toTypedArray())
                    }
                    assertTrue(reply.contains("apple", ignoreCase = true))
                    val photo = File.createTempFile("square-", ".png", app.cacheDir)
                    try {
                        photo.writeBytes(png)
                        val media = listOf(
                            ChatAttachment(Uri.fromFile(photo), photo.name, false),
                            ChatAttachment(Uri.fromFile(audio), audio.name, true),
                        )
                        val combined = withGemmaMedia(app, media) {
                            ask(chat(), "In English, name the image color and the fruit in the audio.", *it.toTypedArray())
                        }
                        assertTrue(combined.contains("red", ignoreCase = true))
                        assertTrue(combined.contains("apple", ignoreCase = true))
                    } finally {
                        photo.delete()
                    }
                }
                val cancelled = chat()
                var sawToken = false
                try {
                    withTimeout(60_000) {
                        cancelled.sendUserMessage("Write a long essay about trees.", onEvent = {
                            if (it is ChatBackend.Event.TextDelta && !sawToken) {
                                sawToken = true
                                cancelled.cancel()
                            }
                        })
                    }
                    fail("The cancelled request should not complete normally")
                } catch (cancel: CancellationException) {
                    if (cancel is kotlinx.coroutines.TimeoutCancellationException) throw cancel
                    assertTrue(sawToken)
                }
                assertTrue(ask(chat(), "Respond with 123 only.").contains("123"))
                val adapter = AiTranslationConversation(
                    app, AiProviderConfig.LOCAL, keys, "Gemma 4", "中文", baseUrl = "", thinkingEnabled = false,
                )
                val translation = withTimeout(90_000) {
                    adapter.translateSubtitles(listOf(
                        SubtitleEntry(1, 0, 900, "Good morning."),
                        SubtitleEntry(2, 900, 2000, "Thank you."),
                    ))
                }
                Log.i(TAG, "translations=${translation.translations}, error=${translation.error}")
                assertNull(translation.error)
                assertEquals(2, translation.translations.size)
                val punctuation = withTimeout(90_000) { adapter.predictPunctuation("你好 世界 你好吗") }.getOrThrow()
                Log.i(TAG, "punctuation=$punctuation")
                assertTrue(punctuation.isNotBlank())
                if (args.getString("queue") == "true") exerciseFileQueue(settings)
            }
        } finally {
            LocalLlmEngine.unload()
            settings.setLlmModelPath(oldPath)
            settings.setLlmGpuPreferred(oldGpu)
            settings.setLlmMtpEnabled(oldMtp)
            settings.setLlmContextSize(oldSize)
            flushSettings()
            assertEquals("", LocalLlmEngine.loadedBackend(app, path, size, preferGpu, enableMtp))
            assertTrue(File(app.noBackupFilesDir, "litertlm-links").listFiles().isNullOrEmpty())
        }
    }

    /** Run the production queue with two actual SRT files and the user's "all files" option. */
    private suspend fun exerciseFileQueue(settings: SettingsManager) = coroutineScope {
        val application = app as SubtitleEditApplication
        val queue = application.dependencies.autoTranslateQueue
        check(queue.snapshot().files.isEmpty()) { "The isolated test queue must be empty" }
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "gemma-queue-").toFile()
        val output = File(root, "out").apply { mkdirs() }
        val files = listOf("Good morning.", "Thank you.").mapIndexed { index, text ->
            File(root, "$index.srt").apply { writeText("1\n00:00:00,000 --> 00:00:01,000\n$text\n\n") }
        }
        val oldCount = settings.getAiSubtitleConcurrentFiles()
        val oldOutput = settings.getPersistedOutputDirectory("auto_translate")
        val oldSource = settings.isSaveToSourceDirectoryEnabled("auto_translate")
        try {
            settings.setAiSubtitleConcurrentFiles(0)
            settings.setSaveToSourceDirectoryEnabled("auto_translate", false)
            val vm = withContext(Dispatchers.Main) {
                AutoTranslateViewModel(application, observeQueue = false).apply {
                    selectOutputDirectory(Uri.fromFile(output))
                    addFiles(files.map(Uri::fromFile))
                }
            }
            withTimeout(5_000) { while (queue.snapshot().files.size != 2) delay(10) }
            val ids = queue.snapshot().files.map { it.sessionId }
            val config = PersistedTranslationConfig(AiProviderConfig.LOCAL, "Gemma 4", "中文", "", "", "OFF", false)
            queue.prepare(ids.toSet(), AutoTranslateRunConfiguration(config, 8, null, false, true, false))
            val run = async { vm.runPersistedQueueForWork() }
            val order = linkedSetOf<String>()
            withTimeout(120_000) {
                while (!run.isCompleted) {
                    val active = queue.snapshot().files.filter { it.status == "RUNNING" }
                    assertTrue("Local jobs overlapped", active.size <= 1)
                    active.firstOrNull()?.let { order += it.sessionId }
                    delay(10)
                }
                run.await()
            }
            assertEquals(ids, order.toList())
            assertTrue(queue.snapshot().files.toString(), queue.snapshot().files.isEmpty())
            files.forEach { source ->
                val translated = File(output, source.name).readText()
                assertTrue(translated.contains("00:00:00,000 --> 00:00:01,000"))
                assertTrue(translated.any { it in '一'..'龥' })
            }
            Log.i(TAG, "Two SRT files translated in order, peak active files=1")
        } finally {
            queue.snapshot().files.forEach { queue.remove(it.sessionId) }
            settings.setAiSubtitleConcurrentFiles(oldCount)
            settings.setSaveToSourceDirectoryEnabled("auto_translate", oldSource)
            settings.setPersistedOutputDirectory("auto_translate", oldOutput.orEmpty())
            root.deleteRecursively()
        }
    }

    @Test fun localChatScreenSendsAndRemovesAttachments() = runBlocking<Unit> {
        val uri = modelUri()
        val file = File.createTempFile("sample-", ".png", app.cacheDir)
        val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val config = ChatBackendConfig(
            AiProviderConfig.LOCAL, keys, "Gemma 4", "", thinkingEnabled = false,
            localModelPath = uri.toString(), localTemperature = 0f, localContextSize = 2048,
        )
        val intent = ChatActivity.createIntent(app, ChatLaunchConfiguration("Gemma", config))
        try {
            ActivityScenario.launch<ChatActivity>(intent).use { scenario ->
                val loaded = withTimeout(180_000) { LocalLlmEngine.load(app, uri.toString(), 2048, true) }
                assertTrue(loaded.error, loaded.loaded)
                lateinit var vm: ChatViewModel
                scenario.onActivity {
                    vm = ViewModelProvider(it)[ChatViewModel::class.java]
                    assertTrue(vm.state.value.allowMedia)
                    vm.addAttachments(listOf(Uri.fromFile(file)), audio = false)
                }
                val pending = withTimeout(5_000) { vm.state.first { it.attachments.isNotEmpty() } }
                scenario.onActivity {
                    vm.removeAttachment(pending.attachments.single())
                    assertTrue(vm.state.value.attachments.isEmpty())
                    assertTrue(file.isFile)
                    vm.addAttachments(listOf(Uri.fromFile(file)), audio = false)
                }
                withTimeout(5_000) { vm.state.first { it.attachments.isNotEmpty() } }
                scenario.onActivity {
                    vm.setInputText("Identify the image color. One English word.")
                    vm.sendOrCancel()
                }
                val result = withTimeout(60_000) { vm.state.first { !it.isSending && it.messages.isNotEmpty() } }
                assertTrue(result.inputText.isEmpty() && result.attachments.isEmpty())
                assertTrue((result.messages.first() as ChatUiMessage.User).text.contains(file.name))
                val response = result.messages.last() as ChatUiMessage.Assistant
                assertFalse(response.streaming)
                assertTrue(response.firstTokenMs in 0L..response.generationMs)
                assertTrue(response.text, response.text.contains("blue", ignoreCase = true))
                assertTrue(File(app.cacheDir, "litertlm-media").listFiles().isNullOrEmpty())
                Log.i(TAG, "ChatActivity image reply: ${response.text}")
            }
        } finally {
            LocalLlmEngine.unload()
            file.delete()
        }
    }

    @Test fun copyFallbackLoadsTheCompleteDocument() = runBlocking<Unit> {
        val uri = modelUri()
        val sourceLength = app.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize }
        try {
            LiteRtModelFileResolver.resolve(app, uri.toString(), allowDirect = false).use { copy ->
                assertFalse(copy.direct)
                assertEquals(sourceLength, File(copy.path).length())
                val result = withTimeout(240_000) { LocalLlmEngine.load(app, copy.path, 2048, true) }
                assertTrue(result.error, result.loaded)
            }
        } finally {
            LocalLlmEngine.unload()
            LiteRtModelFileResolver.clearCopies(app)
        }
    }

    /** Opt in with -e gemmaSafFolder <test-folder-under-Download> -e gemmaModel <filename>.
     * Add -e stageOwned true to stage the isolated cache fixture as an app-owned download.
     * Both paths exercise a persisted grant without broad file management access. */
    @Test fun systemDocumentGrantSurvivesClosingPicker() = runBlocking<Unit> {
        val folder = args.getString("gemmaSafFolder")
        val name = args.getString("gemmaModel")
        assumeTrue(app.packageName.endsWith(".ci") && folder != null && name != null)
        require(folder != null && folder.matches(Regex("[A-Za-z0-9_-]+")))
        require(name != null && File(name).name == name && name.endsWith(".litertlm"))
        val settings = SettingsManager.getInstance(app)
        val oldPath = settings.getLlmModelPath()
        val staged = if (args.getString("stageOwned") == "true") stageDownload(folder, name) else null
        settings.clearLlmModelPath()
        val initial = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:Download/$folder"
        )
        try {
            ActivityScenario.launch(ModelManagementActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[ModelManagementViewModel::class.java]
                    val picker = activity.activityResultRegistry.register(
                        "pick-gemma-test", ActivityResultContracts.StartActivityForResult()
                    ) { result ->
                        result.data?.data?.let { vm.onDocumentPicked(ModelPickTarget.LLM_MODEL, it) }
                    }
                    val intent = ActivityResultContracts.OpenDocument().createIntent(activity, arrayOf("*/*"))
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                    picker.launch(intent)
                }
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                withTimeout(30_000) {
                    while (true) {
                        delay(250)
                        val root = automation.rootInActiveWindow ?: continue
                        if (!root.packageName.toString().endsWith("documentsui")) continue
                        var node = root.findAccessibilityNodeInfosByText(name).firstOrNull {
                            it.text?.toString() == name
                        } ?: continue
                        while (!node.isClickable) node = node.parent ?: error("File row is missing")
                        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) break
                    }
                }
                withTimeout(20_000) { while (settings.getLlmModelPath().isBlank()) delay(100) }
                // Keep the importing activity in the foreground while the picker is closed.
                val key = settings.getLlmModelPath()
                val uri = Uri.parse(key)
                assertEquals("primary:Download/$folder/$name", DocumentsContract.getDocumentId(uri))
                assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
                val loaded = withTimeout(240_000) { LocalLlmEngine.load(app, key, 2048, true) }
                assertTrue(loaded.error, loaded.loaded)
                val copied = File(app.cacheDir, "litertlm-models").listFiles().orEmpty().sumOf { it.length() }
                Log.i(TAG, "SAF provider=${uri.authority}, backend=${loaded.backend}, copiedBytes=$copied")
                val conversation = ChatConversation(
                    ChatBackendConfig(
                        AiProviderConfig.LOCAL, keys, "Gemma 4", "", thinkingEnabled = false,
                        localModelPath = key, localTemperature = 0f, localContextSize = 2048,
                    ), context = app,
                )
                val reply = withTimeout(60_000) { conversation.sendUserMessage("Reply with 42 only.") }
                assertTrue(reply.text.contains("42"))
                if (args.getString("expectDirect") == "true") assertEquals(0L, copied)
            }
        } finally {
            GemmaModelSelection.select(app, null)
            if (staged != null) app.contentResolver.delete(staged, null, null)
            settings.setLlmModelPath(oldPath)
            flushSettings()
        }
    }

    private fun stageDownload(folder: String, name: String): Uri {
        check(android.os.Build.VERSION.SDK_INT >= 29)
        val source = File(app.cacheDir, name)
        check(source.isFile)
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/$folder/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val target = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(target)).use { output ->
                source.inputStream().use { it.copyTo(output, 1024 * 1024) }
            }
            resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return target
        } catch (error: Throwable) {
            resolver.delete(target, null, null)
            throw error
        }
    }

    // am instrument can kill this process before asynchronous preference writes reach disk.
    private fun flushSettings() {
        check(app.getSharedPreferences("subtitle_edit_settings", Context.MODE_PRIVATE).edit().commit())
    }

    private companion object { const val TAG = "GemmaRuntimeTest" }
}
