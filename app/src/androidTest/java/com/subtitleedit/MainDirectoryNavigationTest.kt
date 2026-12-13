package com.subtitleedit

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableIntState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subtitleedit.feature.ui.MainActivityScreenState
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.util.AndroidDirectoryPolicy
import com.subtitleedit.util.BrowserDirectoryCache
import com.subtitleedit.util.BrowserDirectorySnapshot
import com.subtitleedit.util.DirectorySnapshotLoader
import com.subtitleedit.util.DirectoryWatcher
import com.subtitleedit.util.listDirectoryEntries
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The published browser snapshot must stay coherent while a real directory request is blocked. */
@RunWith(AndroidJUnit4::class)
class MainDirectoryNavigationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Suppress("DEPRECATION")
    @Test fun androidAndMediaOpenWhileProtectedDirectoriesSkipAutomaticReads() {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager())
        val root = Environment.getExternalStorageDirectory()
        val android = File(root, "Android")
        val media = File(android, "media")
        // Request our own media directory so a freshly booted emulator has a media folder.
        instrumentation.targetContext.externalMediaDirs
        assertFalse(AndroidDirectoryPolicy.isRestricted(android))
        assertFalse(AndroidDirectoryPolicy.isRestricted(media))
        assertFalse(AndroidDirectoryPolicy.isRestricted(File(root, "Download/Android/data")))
        assertTrue(AndroidDirectoryPolicy.isRestricted(File(root, "Android/data")))
        assertTrue(AndroidDirectoryPolicy.isRestricted(File(root, "Android/obb")))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var activity: MainActivity
        fun waitFor(directory: File) = await {
            onMain { screen(activity).let { it.currentDirectory == directory && !it.isDirectoryLoading } }
        }
        fun click(directory: File) = onMain {
            invoke(activity, "onFileClicked", arrayOf(File::class.java), directory)
        }
        try {
            scenario.onActivity {
                activity = it
                selectPage(it, R.id.nav_directory)
                assertTrue(load(it, root))
            }
            waitFor(root)
            assertFalse(onMain { screen(activity).fileMetadata.getValue(android.path).restricted })
            click(android)
            waitFor(android)
            assertFalse(onMain { screen(activity).fileMetadata.getValue(media.path).restricted })
            for (name in listOf("data", "obb")) {
                val folder = File(android, name)
                val entry = onMain { screen(activity).fileMetadata[folder.path] } ?: continue
                assertTrue(entry.restricted)
                val readable = folder.canRead() && folder.listDirectoryEntries() != null
                click(folder)
                waitFor(if (readable) folder else android)
                if (readable) {
                    onMain { invoke(activity, "goUpLevel", emptyArray()) }
                    waitFor(android)
                }
            }
            click(media)
            waitFor(media)
            onMain {
                assertTrue(invoke(activity, "navigateToDirectoryBreadcrumb", arrayOf(File::class.java), android) as Boolean)
            }
            waitFor(android)
            onMain { invoke(activity, "goUpLevel", emptyArray()) }
            waitFor(root)
        } finally {
            scenario.close()
        }
    }

    @Test fun deniedNavigationRestoresRowsHistoryAndWatchesAndAllowsRetry() {
        val root = File(instrumentation.targetContext.cacheDir, "denied-${System.nanoTime()}").apply { check(mkdir()) }
        val child = File(root, "child").apply { check(mkdir()) }
        val grandchild = File(child, "grandchild").apply { check(mkdir()) }
        val denied = AtomicBoolean(true)
        val cache = BrowserDirectoryCache(listFiles = {
            if (it == child && denied.get()) throw SecurityException("denied")
            it.listFiles()?.toList()
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var activity: MainActivity
        fun waitFor(directory: File) = await {
            onMain { screen(activity).let { it.currentDirectory == directory && !it.isDirectoryLoading } }
        }
        fun enter() = onMain { invoke(activity, "onFileClicked", arrayOf(File::class.java), child) }
        try {
            scenario.onActivity {
                activity = it
                selectPage(it, R.id.nav_directory)
                val loader = DirectorySnapshotLoader(scope, cache, { snapshot, restore ->
                    invoke(it, "applyDirectorySnapshot", arrayOf(BrowserDirectorySnapshot::class.java,
                        Boolean::class.javaPrimitiveType!!), snapshot, restore)
                })
                setField(it, "directorySnapshotLoader", loader)
                assertTrue(load(it, root))
            }
            waitFor(root)
            val model = onMain { ViewModelProvider(activity)[MainViewModel::class.java] }
            val history = onMain { model.directoryHistory.toList() }
            enter()
            waitFor(root)
            onMain {
                assertEquals(root, model.currentDirectory)
                assertEquals(history, model.directoryHistory)
                assertTrue(child in screen(activity).files)
            }
            val added = File(root, "after-denial.srt").apply { writeText("ok") }
            await { onMain { added in screen(activity).files } }
            denied.set(false)
            enter()
            waitFor(child)
            onMain {
                invoke(activity, "onFileClicked", arrayOf(File::class.java), grandchild)
                assertTrue(screen(activity).isDirectoryNavigationPending)
                invoke(activity, "handleBackNavigation", emptyArray())
            }
            waitFor(child)
            onMain {
                assertEquals(history + root, model.directoryHistory)
                invoke(activity, "goUpLevel", emptyArray())
            }
            waitFor(root)
            onMain { assertEquals(history, model.directoryHistory) }
        } finally {
            scenario.close()
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Suppress("DEPRECATION")
    @Test fun downloadsReflectFilesCreatedByAnotherProcess() {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        org.junit.Assume.assumeTrue(downloads.isDirectory && downloads.canWrite())
        val root = File(downloads, "subtitleedit-watch-${System.nanoTime()}").apply { check(mkdir()) }
        val file = File(root, "external.srt")
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var activity: MainActivity
        try {
            scenario.onActivity {
                activity = it
                selectPage(it, R.id.nav_directory)
                assertTrue(load(it, root))
            }
            await { onMain { screen(activity).currentDirectory == root && !screen(activity).isDirectoryLoading } }
            val command = "touch ${file.absolutePath}"
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .bufferedReader().use { assertEquals("", it.readText()) }
            assertTrue("Shell must create the test file before checking the list", file.isFile)
            await { onMain { file in screen(activity).files } }
        } finally {
            scenario.close()
            root.deleteRecursively()
        }
    }

    @Test fun displayedDirectoryFollowsWritesRenamesDeletesAndForegroundGaps() {
        val root = File(instrumentation.targetContext.cacheDir, "live-browser-${System.nanoTime()}").apply { check(mkdir()) }
        val child = File(root, "child").apply { check(mkdir()) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var activity: MainActivity
        fun waitFor(directory: File, check: (MainActivityScreenState) -> Boolean) = await {
            onMain {
                val current = screen(activity)
                current.currentDirectory == directory && !current.isDirectoryLoading && check(current)
            }
        }
        try {
            scenario.onActivity {
                activity = it
                selectPage(it, R.id.nav_directory)
                assertTrue(load(it, root))
            }
            waitFor(root) { child in it.files }
            val file = File(root, "live.srt")
            file.outputStream().use { stream ->
                stream.write("one".toByteArray())
                waitFor(root) { file in it.files && it.fileMetadata[file.path]?.size == 3L }
                stream.write("two".toByteArray())
                waitFor(root) { it.fileMetadata[file.path]?.size == 6L }
            }
            val renamed = File(root, "renamed.srt")
            check(file.renameTo(renamed))
            waitFor(root) { renamed in it.files && file !in it.files }
            val old = onMain { screen(activity).fileMetadata.getValue(renamed.path) }
            renamed.writeText("new123")
            check(renamed.setLastModified(old.modifiedTimeMillis))
            waitFor(root) { it.fileMetadata[renamed.path]?.let { entry -> entry.revision != old.revision } == true }
            check(renamed.delete())
            waitFor(root) { renamed !in it.files && renamed.path !in it.fileMetadata }
            onMain { assertTrue(load(activity, child)) }
            waitFor(child) { true }
            file.writeText("outside")
            val inside = File(child, "inside.srt").apply { writeText("child") }
            waitFor(child) { inside in it.files && file !in it.files }
            scenario.moveToState(Lifecycle.State.CREATED)
            check(inside.delete())
            val added = File(child, "background.srt").apply { writeText("during pause") }
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitFor(child) { added in it.files && inside !in it.files }
            check(added.delete())
            waitFor(child) { added !in it.files }
        } finally {
            scenario.close()
            root.deleteRecursively()
        }
    }

    @Test fun reselectingMediaLibraryPreservesItsToolbarAndCanStillReturnToDirectory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("player_settings", Context.MODE_PRIVATE)
        val previousMode = preferences.all["player_mode_enabled"] as? Boolean
        assertTrue(preferences.edit().putBoolean("player_mode_enabled", true).commit())
        val root = File(context.cacheDir, "main-tab-reselection-${System.nanoTime()}").apply { check(mkdirs()) }
        val subtitle = File(root, "kept.srt").apply { writeText("subtitle") }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            lateinit var activity: MainActivity
            scenario.onActivity {
                activity = it
                // Isolate Activity navigation callbacks from page effects publishing another toolbar.
                it.setContent { Text("Top-level navigation regression") }
                field<DirectoryWatcher>(it, "directoryWatcher").setEnabled(false)
                assertTrue(load(it, root))
            }
            await { onMain { screen(activity).currentDirectory == root && !screen(activity).isDirectoryLoading } }
            onMain {
                selectPage(activity, R.id.nav_library)
                activity.updateTopLevelToolbar("Nested media folder", true) {}
                val library = screen(activity)
                val libraryVersion = selectionVersion(activity)
                repeat(3) { selectPage(activity, R.id.nav_library) }
                assertEquals(libraryVersion, selectionVersion(activity))
                assertEquals("Nested media folder", screen(activity).toolbarTitle)
                assertTrue(screen(activity).toolbarHasBack)
                assertSame("Reselection must not publish or reset the current page", library, screen(activity))
                selectPage(activity, R.id.nav_directory)
                assertEquals(libraryVersion + 1, selectionVersion(activity))
            }
            await { onMain {
                val current = screen(activity)
                current.selectedTopLevelItem == R.id.nav_directory && current.currentDirectory == root &&
                    !current.isDirectoryLoading && subtitle in current.files
            } }
            onMain {
                val directory = screen(activity)
                val directoryVersion = selectionVersion(activity)
                repeat(3) { selectPage(activity, R.id.nav_directory) }
                assertEquals(directoryVersion, selectionVersion(activity))
                assertSame("Reselection must not reload the directory", directory, screen(activity))
            }
        } finally {
            scenario?.close()
            val editor = preferences.edit()
            if (previousMode == null) editor.remove("player_mode_enabled")
            else editor.putBoolean("player_mode_enabled", previousMode)
            assertTrue(editor.commit())
            root.deleteRecursively()
        }
    }

    @Test fun pendingNavigationKeepsTheDisplayedPathRowsMetadataAndScrollUntilTheNewSnapshotIsReady() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "main-directory-navigation-${System.nanoTime()}").apply { check(mkdirs()) }
        val child = File(root, "child").apply { check(mkdir()) }
        val sibling = File(root, "sibling").apply { check(mkdir()) }
        val old = File(root, "old.srt").apply { writeText("old") }
        val next = File(child, "new.srt").apply { writeText("new") }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val cache = BrowserDirectoryCache(listFiles = { directory ->
            if (directory.absolutePath == child.absolutePath) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "The test did not release the child-directory load" }
            }
            directory.listFiles()?.toList()
        })
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var activity: MainActivity
        try {
            scenario.onActivity {
                activity = it
                // Exercise the Activity's browser publication without a rendered list replacing our scroll provider.
                it.setContent { Text("Directory navigation snapshot test") }
                field<DirectoryWatcher>(it, "directoryWatcher").setEnabled(false)
                val loader = DirectorySnapshotLoader(scope, cache, { snapshot, restore ->
                    invoke(it, "applyDirectorySnapshot", arrayOf(BrowserDirectorySnapshot::class.java, Boolean::class.javaPrimitiveType!!), snapshot, restore)
                })
                setField(it, "directorySnapshotLoader", loader)
                assertTrue(load(it, root))
            }
            await { onMain { screen(activity).currentDirectory == root && !screen(activity).isDirectoryLoading } }
            val before = onMain { screen(activity) }
            assertTrue(old in before.files)
            assertNotNull(before.fileMetadata[old.absolutePath])
            val saved = DirectoryScrollPosition(old.absolutePath, before.files.indexOf(old), 13, FileBrowserViewMode.DETAILED)

            onMain {
                setField(activity, "directoryScrollPosition", { saved })
                assertTrue(load(activity, child))
            }
            assertTrue("The replacement directory is being read", entered.await(5, TimeUnit.SECONDS))
            try {
                onMain {
                    // Search/sort refreshes during a pending jump previously published an empty target list.
                    invoke(activity, "displayDirectoryFiles", arrayOf(Boolean::class.javaPrimitiveType!!), false)
                    invoke(activity, "clearFileSearch", arrayOf(Boolean::class.javaPrimitiveType!!), false)
                    val pending = screen(activity)
                    assertTrue(pending.isDirectoryNavigationPending)
                    assertTrue(pending.isDirectoryLoading)
                    assertEquals(before.currentDirectory, pending.currentDirectory)
                    assertEquals(before.canonicalDirectoryPath, pending.canonicalDirectoryPath)
                    assertSame(before.files, pending.files)
                    assertSame(before.fileMetadata, pending.fileMetadata)
                    assertFalse(pending.showDirectoryEmptyState)

                    invoke(activity, "enterSelectionMode", arrayOf(File::class.java), old)
                    invoke(activity, "onFileClicked", arrayOf(File::class.java), sibling)
                    val model = ViewModelProvider(activity)[MainViewModel::class.java]
                    assertTrue("Retained rows cannot start a stale selection", model.selectedPaths.isEmpty())
                    assertEquals("Retained rows cannot replace the requested destination", child, model.currentDirectory)

                    invoke(activity, "saveCurrentDirectoryScrollPosition", emptyArray())
                    assertEquals(saved, model.directoryScrollPositions[before.canonicalDirectoryPath])
                    assertFalse("The old viewport must not be saved under the pending directory", model.directoryScrollPositions.containsKey(child.canonicalPath))
                }
            } finally {
                release.countDown()
            }
            await { onMain { screen(activity).currentDirectory == child && !screen(activity).isDirectoryLoading } }
            onMain {
                val loaded = screen(activity)
                assertFalse(loaded.isDirectoryNavigationPending)
                assertTrue(next in loaded.files)
                assertFalse(old in loaded.files)
                assertEquals(next.absolutePath, loaded.fileMetadata[next.absolutePath]?.path)
                assertEquals(child.canonicalPath, loaded.canonicalDirectoryPath)
            }
        } finally {
            release.countDown()
            scenario.close()
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private fun load(activity: MainActivity, directory: File): Boolean =
        invoke(activity, "loadDirectory", arrayOf(File::class.java, Boolean::class.javaPrimitiveType!!), directory, true) as Boolean

    private fun selectPage(activity: MainActivity, itemId: Int) {
        invoke(activity, "showTopLevelPage", arrayOf(Int::class.javaPrimitiveType!!), itemId)
    }

    private fun selectionVersion(activity: MainActivity): Int =
        field<MutableIntState>(activity, "topLevelPageSelectionVersion\$delegate").intValue

    private fun screen(activity: MainActivity): MainActivityScreenState =
        invoke(activity, "getScreenState", emptyArray()) as MainActivityScreenState

    private fun invoke(target: Any, name: String, types: Array<Class<*>>, vararg arguments: Any?): Any? =
        target.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(target, *arguments)

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(target: Any, name: String): T =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target) as T

    private fun setField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "The directory snapshot did not become ready" }
            Thread.sleep(15)
        }
    }
}
