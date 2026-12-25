package com.subtitleedit.nativebridge

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.compose.ui.unit.IntRect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DirectoryImageDecoderDeviceTest {
    @Test fun squareThumbnailsFilterFineLinesInTheCentralCrop() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("folder-artwork-", ".png", cache)
        val original = Bitmap.createBitmap(1024, 256, Bitmap.Config.ARGB_8888)
        try {
            original.eraseColor(Color.RED)
            val canvas = Canvas(original)
            val paint = Paint()
            for (x in 384 until 640 step 2) {
                paint.color = if (x % 4 == 0) Color.BLACK else Color.WHITE
                canvas.drawRect(x.toFloat(), 0f, x + 2f, 256f, paint)
            }
            file.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val source = checkNotNull(DirectoryImageDecoder.open(file, cache))
            try {
                // 4:1 averages each black/white pair. At 3.2:1 no line should go solid black or white.
                for ((edge, range) in listOf(64 to 120..136, 80 to 60..195)) {
                    val thumbnail = checkNotNull(source.decodeSquareThumbnail(edge))
                    val embedded = checkNotNull(DirectoryImageDecoder.decodeSquareThumbnail(file.readBytes(), edge))
                    assertEquals(edge, thumbnail.width)
                    assertEquals(edge, thumbnail.height)
                    assertTrue(embedded.sameAs(thumbnail))
                    for (x in 0 until edge) {
                        val pixel = thumbnail.getPixel(x, edge / 2)
                        assertTrue("edge=$edge x=$x red=${Color.red(pixel)}", Color.red(pixel) in range)
                        assertEquals(Color.red(pixel), Color.green(pixel))
                        assertEquals(Color.green(pixel), Color.blue(pixel))
                    }
                }
            } finally {
                source.close()
            }
        } finally {
            original.recycle()
            file.delete()
        }
    }

    @Test fun regionDecoderPreviewsAnOversizedImageAndRetainsOriginalPixels() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val workDir = File(cache, "image-decode-${System.nanoTime()}").apply { check(mkdir()) }
        val source = File(workDir, "原图 01.png")
        val original = Bitmap.createBitmap(10_000, 128, Bitmap.Config.ARGB_8888)
        try {
            original.setPixel(9999, 127, Color.RED)
            source.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val opened = checkNotNull(DirectoryImageDecoder.open(source, workDir))
            try {
                assertEquals(original.width, opened.size.width)
                assertEquals(original.height, opened.size.height)
                val overview = checkNotNull(opened.decode(IntRect(0, 0, 10_000, 128), 8))
                val detail = checkNotNull(opened.decode(IntRect(9936, 64, 10_000, 128), 1))
                try {
                    assertEquals(1250, overview.width)
                    assertEquals(64, detail.width)
                    assertEquals(Color.TRANSPARENT, detail.getPixel(0, 0))
                    assertEquals(Color.RED, detail.getPixel(63, 63))
                } finally {
                    detail.recycle()
                    overview.recycle()
                }
                assertEquals(listOf(source), workDir.listFiles()?.toList())
            } finally {
                opened.close()
            }
        } finally {
            original.recycle()
            workDir.deleteRecursively()
        }
    }

    @Test fun ffmpegMakesUnsupportedFormatsAvailableForRegionDecoding() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val workDir = File(cache, "image-fallback-${System.nanoTime()}").apply { check(mkdir()) }
        try {
            val source = File(workDir, "原图 01.gif")
            source.writeBytes(Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT))
            val opened = checkNotNull(DirectoryImageDecoder.open(source, workDir))
            try {
                assertTrue(workDir.listFiles().orEmpty().any { it.extension == "png" })
                val decoded = checkNotNull(opened.decode(IntRect(0, 0, 1, 1), 1))
                try {
                    assertEquals(Color.TRANSPARENT, decoded.getPixel(0, 0))
                } finally {
                    decoded.recycle()
                }
            } finally {
                opened.close()
            }
            assertEquals(listOf(source), workDir.listFiles()?.toList())
        } finally {
            workDir.deleteRecursively()
        }
    }
}
