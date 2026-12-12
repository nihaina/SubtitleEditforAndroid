package com.subtitleedit.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FunAsrNanoHotwordFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun roundTripAndImportKeepPhrasesAndIgnoreDuplicates() {
        val file = folder.newFile("词表.json")
        val words = listOf("USB DAC", "C++", "采样率", "a\"b\\c")
        FunAsrNanoHotwordFile.write(file, words)
        assertEquals(words, FunAsrNanoHotwordFile.read(file))
        file.writeText("""[" USB DAC ", "采样率", "USB DAC"]""")
        assertEquals(words.take(1) + "采样率", FunAsrNanoHotwordFile.read(file))
    }

    @Test fun invalidFilesCannotPartiallyImport() {
        val file = folder.newFile("invalid.json")
        for (json in listOf(
            """{"hotwords":["a",2]}""", """["a", null]""", """["a","b,c"]""",
            """["a", "b\nc"]""", """{"wrong":[]}""", """["a"] extra""", """[" "]""",
            """["abc"""", "[]", " ".repeat(256 * 1024 + 1),
        )) {
            file.writeText(json)
            assertTrue(runCatching { FunAsrNanoHotwordFile.read(file) }.isFailure)
        }
    }
}
