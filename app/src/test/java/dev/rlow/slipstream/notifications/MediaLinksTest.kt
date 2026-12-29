package dev.rlow.slipstream.notifications

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaLinksTest {
    @Test
    fun acceptsOnlySupportedPublicMediaAndShareLinks() {
        for (url in listOf(
            "https://media.tenor.com/abc/cat.gif",
            "https://tenor.com/view/cat-123",
            "https://klipy.com/gifs/wave",
            "https://media2.giphy.com/media/abc/giphy.gif",
            "https://cdn.discordapp.com/attachments/1/2/a.gif?ex=123&hm=456",
            "https://cdn.discordapp.com/attachments/1/2/photo.png?ex=123&hm=456",
            "https://media.discordapp.net/attachments/1/2/photo.webp",
            "https://i.imgur.com/abc.jpg",
        )) assertEquals(url, MediaLinks.find("hi <$url>"))
        for (url in listOf(
            "http://media.tenor.com/abc/cat.gif",
            "https://example.invalid/abc.gif",
            "https://media.tenor.com.example.invalid/cat.gif",
            "https://user@media.tenor.com/cat.gif",
            "https://media.tenor.com:999/cat.gif",
            "https://cdn.discordapp.com/other/1.gif",
            "https://cdn.discordapp.com/attachments/1/2/file.txt",
            "https://tenor.com/view/../private",
            "https://media.tenor.com/movie.mp4",
        )) assertNull(MediaLinks.find(url))
    }

    @Test
    fun onlyExtractsApprovedPreviewMedia() {
        assertNull(MediaLinks.previewUrl("""<meta property="og:image" content="https://example.invalid/a.gif">"""))
        val url = "https://media.tenor.com/ab/wave.gif"
        assertEquals(url, MediaLinks.previewUrl("""<meta content="$url" property="og:image" />"""))
        val image = "https://cdn.discordapp.com/attachments/1/2/photo.jpg"
        assertEquals(image, MediaLinks.previewUrl("""<meta name="twitter:image" content="$image">"""))
    }

    @Test
    fun capsDownloadsAndLimitsPreviewHtml() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertNull(MediaLinks.read(bytes.inputStream(), 3))
        assertArrayEquals(bytes, MediaLinks.read(bytes.inputStream(), 4))
        assertArrayEquals(bytes.take(3).toByteArray(), MediaLinks.read(bytes.inputStream(), 3, true))
    }
}
