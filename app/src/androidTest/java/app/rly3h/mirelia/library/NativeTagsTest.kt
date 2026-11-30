package app.rly3h.mirelia.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reads tags through the real library. Every test touches `NativeTags` before anything uses
 * `NativeEngine`, so run this class alone to check the load order in a fresh process:
 * `NativeTags` must load the library through `NativeEngine` without a nested load.
 */
@RunWith(AndroidJUnit4::class)
class NativeTagsTest {
    private val files = mutableListOf<File>()

    @After
    fun deleteFiles() {
        files.forEach { it.delete() }
    }

    private fun write(name: String, bytes: ByteArray): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return File(context.cacheDir, name).also {
            it.writeBytes(bytes)
            files += it
        }
    }

    private fun id3v2Frame(id: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0, 0, (body.size shr 8).toByte(), body.size.toByte()))
        out.write(byteArrayOf(0, 0))
        out.write(body)
        return out.toByteArray()
    }

    private fun latin1Text(id: String, text: String) =
        id3v2Frame(id, byteArrayOf(0) + text.toByteArray(Charsets.ISO_8859_1))

    /** An ID3v2.3 tag followed by 12 MPEG-1 Layer III frames (44.1 kHz, stereo, 128 kbit/s). */
    private fun taggedMp3(): ByteArray {
        val picture = id3v2Frame(
            "APIC",
            byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + COVER,
        )
        val frames = latin1Text("TIT2", "Test Title") + latin1Text("TPE1", "Test Artist") +
            latin1Text("TALB", "Test Album") + latin1Text("TYER", "1999") +
            latin1Text("TRCK", "3/12") + latin1Text("TPOS", "2/2") + picture
        val size = frames.size
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            ((size shr 21) and 0x7F).toByte(), ((size shr 14) and 0x7F).toByte(),
            ((size shr 7) and 0x7F).toByte(), (size and 0x7F).toByte(),
        )
        val frame = ByteArray(MP3_FRAME_SIZE).also {
            it[0] = 0xFF.toByte(); it[1] = 0xFB.toByte(); it[2] = 0x90.toByte(); it[3] = 0x64
        }
        val audio = ByteArrayOutputStream()
        repeat(12) { audio.write(frame) }
        return header + frames + audio.toByteArray()
    }

    @Test
    fun readsTagsAndStreamPropertiesFromMp3() {
        val file = write("native-tags.mp3", taggedMp3())

        val tags = NativeTags.read(file.path, null)

        assertNotNull(tags)
        tags!!
        assertEquals("Test Title", tags.title)
        assertEquals("Test Artist", tags.artist)
        assertEquals("Test Album", tags.album)
        assertNull(tags.albumArtist)
        assertEquals(1999, tags.year)
        assertEquals(3, tags.trackNumber)
        assertEquals(2, tags.discNumber)
        assertEquals(44_100, tags.sampleRate)
        assertEquals(2, tags.channels)
        assertTrue(tags.hasArtwork)
    }

    @Test
    fun readsArtworkFromMp3() {
        val file = write("native-tags-art.mp3", taggedMp3())

        assertArrayEquals(COVER, NativeTags.readArtwork(file.path))
    }

    @Test
    fun missingFileGivesNullAndIoCode() {
        val missing = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "absent.mp3")
        val numbers = LongArray(NativeTags.NUM_COUNT)

        assertNull(NativeTags.readTags(missing.path, null, numbers))
        assertEquals(-6L, numbers[NativeTags.NUM_RESULT_CODE])
        assertNull(NativeTags.read(missing.path, null))
        assertNull(NativeTags.readArtwork(missing.path))
    }

    @Test
    fun nonAudioFileIsUnsupportedAndShortArrayIsInvalid() {
        val file = write("native-tags.txt", ByteArray(512) { 'x'.code.toByte() })
        val numbers = LongArray(NativeTags.NUM_COUNT)

        assertNull(NativeTags.readTags(file.path, null, numbers))
        assertEquals(-2L, numbers[NativeTags.NUM_RESULT_CODE])

        val tooShort = LongArray(2)
        assertNull(NativeTags.readTags(file.path, null, tooShort))
        assertEquals(-1L, tooShort[0])
    }

    @Test
    fun decodeLegacyKeepsAsciiAndNormalizesHint() {
        assertEquals("plain", NativeTags.decodeLegacy("plain".toByteArray(), null))
        assertEquals("plain", NativeTags.decodeLegacy("plain".toByteArray(), "JP"))
        assertEquals("plain", NativeTags.decodeLegacy("plain".toByteArray(), "not a tld!"))
        assertFalse(NativeTags.decodeLegacy("café".toByteArray(), "jp").isEmpty())
    }

    private companion object {
        const val MP3_FRAME_SIZE = 417
        val COVER = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)
    }
}
