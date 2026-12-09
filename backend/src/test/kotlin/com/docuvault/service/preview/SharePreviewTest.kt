package com.docuvault.service.preview

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class SharePreviewTest {

    private val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
    private val jpegDataUri = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpegBytes)

    @Test
    fun `the document's own og image wins over its first image`() {
        val html = """
            <html><head><meta content="cover.preview.jpg" property="og:image"></head>
            <body><img src="logo.png"></body></html>
        """.trimIndent()
        assertEquals("cover.preview.jpg", SharePreview.imageSource(html, "html"))
    }

    @Test
    fun `an embedded base64 preview is used and decoded`() {
        val html = """<head><meta property="og:image" content="$jpegDataUri"></head><body><p>Text</p></body>"""
        val src = SharePreview.imageSource(html, "html")
        assertEquals(jpegDataUri, src)
        val image = SharePreview.decodeDataImage(src!!)!!
        assertEquals("image/jpeg", image.mimeType)
        assertArrayEquals(jpegBytes, image.bytes)
    }

    @Test
    fun `SVG is skipped, the next raster image is used`() {
        val html = """<img class="wm" src="../logo/wordmark.svg"><img src="data:image/svg+xml;base64,PHN2Zz4="><img src="img/hero.webp">"""
        assertEquals("img/hero.webp", SharePreview.imageSource(html, "html"))
    }

    @Test
    fun `an og image that cannot be rendered falls back to the first raster image`() {
        val html = """<meta property="og:image" content="cover.svg"><img src="photo.png?v=2">"""
        assertEquals("photo.png?v=2", SharePreview.imageSource(html, "html"))
    }

    @Test
    fun `a document with only SVG or no images has no preview image`() {
        assertNull(SharePreview.imageSource("""<svg><path d="M0 0"/></svg><img src="a.svg">""", "html"))
        assertNull(SharePreview.imageSource("# Title\n\nNo pictures here.", "md"))
    }

    @Test
    fun `markdown takes its first raster image, without the title`() {
        val md = "# Guide\n\n![Diagram](flow.svg)\n\n![Screen](shots/screen.png \"The screen\")\n"
        assertEquals("shots/screen.png", SharePreview.imageSource(md, "md"))
    }

    @Test
    fun `an external image without an extension is kept`() {
        val html = """<meta property="og:image" content="https://cdn.example.com/img?id=42&amp;w=1200">"""
        assertEquals("https://cdn.example.com/img?id=42&w=1200", SharePreview.imageSource(html, "html"))
    }

    @Test
    fun `a data URI that is not an image is never decoded`() {
        assertNull(SharePreview.decodeDataImage("data:text/html;base64,PHNjcmlwdD4="))
        assertNull(SharePreview.decodeDataImage("data:image/svg+xml;base64,PHN2Zz4="))
        assertNull(SharePreview.imageSource("""<img src="data:text/html;base64,PHNjcmlwdD4=">""", "html"))
    }

    @Test
    fun `line breaks and blocks in a heading become spaces, inline tags do not`() {
        val html = """<h1>The <em>new</em><br><span class="nw">Team-Handbook</span></h1>"""
        assertEquals("The new Team-Handbook", SharePreview.title(html, "html"))
    }

    @Test
    fun `the document's own description wins`() {
        val html = """
            <head><meta name="description" content="A short tour of the platform &amp; its parts."></head>
            <body><p>Some long first paragraph that would otherwise be used here.</p></body>
        """.trimIndent()
        assertEquals("A short tour of the platform & its parts.", SharePreview.description(html, "html"))
    }

    @Test
    fun `drawings are not mistaken for the first paragraph`() {
        // <pattern> and <path> start with "p": they used to open the "first paragraph".
        val html = """
            <body><svg><defs><pattern id="dots"><circle r="1"/></pattern></defs>
            <text>Core</text><text>Package</text><path d="M0 0"/></svg>
            <div><p>Acme runs every module on one shared core.</p></div></body>
        """.trimIndent()
        assertEquals("Acme runs every module on one shared core.", SharePreview.description(html, "html"))
    }

    @Test
    fun `text in neighbouring blocks is not glued together`() {
        val html = """<body><section><h2>Core</h2><div>Package or your own app</div><div>Objects, views</div></section></body>"""
        assertEquals("Core Package or your own app Objects, views", SharePreview.description(html, "html"))
    }
}
