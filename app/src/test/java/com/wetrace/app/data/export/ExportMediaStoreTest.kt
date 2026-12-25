package com.wetrace.app.data.export

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportMediaStoreTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun detectImageMimeRecognisesPng() {
        val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        assertEquals("image/png", ExportMediaStore.detectImageMime(png))
    }

    @Test
    fun detectImageMimeRecognisesJpeg() {
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10)
        assertEquals("image/jpeg", ExportMediaStore.detectImageMime(jpeg))
    }

    @Test
    fun detectImageMimeRecognisesGif() {
        val gif = bytes(0x47, 0x49, 0x46, 0x38, 0x39, 0x61)
        assertEquals("image/gif", ExportMediaStore.detectImageMime(gif))
    }

    @Test
    fun detectImageMimeRecognisesWebp() {
        val webp = bytes(0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50)
        assertEquals("image/webp", ExportMediaStore.detectImageMime(webp))
    }

    @Test
    fun detectImageMimeFallsBackToPngForUnknownOrShortInput() {
        assertEquals("image/png", ExportMediaStore.detectImageMime(ByteArray(0)))
        assertEquals("image/png", ExportMediaStore.detectImageMime(bytes(0x00, 0x01, 0x02)))
        assertEquals("image/png", ExportMediaStore.detectImageMime(bytes(0x52, 0x49, 0x46, 0x46)))
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    @Test
    fun detectAudioMimeRecognisesWechatVoiceFormats() {
        assertEquals("audio/amr", ExportMediaStore.detectAudioMime(ascii("#!AMR\n") + bytes(0, 0)))
        assertEquals("audio/silk", ExportMediaStore.detectAudioMime(ascii("#!SILK_V3") + bytes(1, 2)))
        assertEquals("audio/silk", ExportMediaStore.detectAudioMime(bytes(0x02) + ascii("#!SILK_V3") + bytes(1)))
    }

    @Test
    fun detectAudioMimeRecognisesCommonAudioFormats() {
        assertEquals("audio/mpeg", ExportMediaStore.detectAudioMime(ascii("ID3") + bytes(3, 0, 0)))
        assertEquals("audio/mpeg", ExportMediaStore.detectAudioMime(bytes(0xFF, 0xFB, 0x90, 0x00)))
        assertEquals(
            "audio/wav",
            ExportMediaStore.detectAudioMime(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WAVEfmt ")),
        )
        assertEquals("audio/ogg", ExportMediaStore.detectAudioMime(ascii("OggS") + bytes(0, 2)))
        assertEquals(
            "audio/mp4",
            ExportMediaStore.detectAudioMime(bytes(0, 0, 0, 0x18) + ascii("ftypM4A ") + bytes(0)),
        )
    }

    @Test
    fun detectAudioMimeRejectsUnknownAndEmptyInput() {
        assertEquals(null, ExportMediaStore.detectAudioMime(ByteArray(0)))
        assertEquals(null, ExportMediaStore.detectAudioMime(bytes(0x00, 0x01, 0x02, 0x03)))
        // MP4 视频（ftypisom）不应被当作语音
        assertEquals(
            null,
            ExportMediaStore.detectAudioMime(bytes(0, 0, 0, 0x18) + ascii("ftypisom") + bytes(0)),
        )
    }

    @Test
    fun extensionForMimeMapsAudioAndImageTypes() {
        assertEquals(".png", ExportMediaStore.extensionForMime("image/png"))
        assertEquals(".jpg", ExportMediaStore.extensionForMime("image/jpeg"))
        assertEquals(".gif", ExportMediaStore.extensionForMime("image/gif"))
        assertEquals(".amr", ExportMediaStore.extensionForMime("audio/amr"))
        assertEquals(".silk", ExportMediaStore.extensionForMime("audio/silk"))
        assertEquals(".mp3", ExportMediaStore.extensionForMime("audio/mpeg"))
        assertEquals(".wav", ExportMediaStore.extensionForMime("audio/wav"))
        assertEquals(".m4a", ExportMediaStore.extensionForMime("audio/mp4"))
        assertEquals(".mp4", ExportMediaStore.extensionForMime("video/mp4"))
        assertEquals(".bin", ExportMediaStore.extensionForMime("application/octet-stream"))
    }
}
