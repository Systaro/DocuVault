package com.docuvault.service.preview

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreviewImageHintTest {

    @Test
    fun `an HTML page without an og image is reminded and told what its links show`() {
        val plain = PreviewImageHint.forDocument("reports/q3.html", "<html><head><title>Q3</title></head><body><h1>Q3</h1></body></html>")!!
        assertTrue(plain.startsWith("Preview image missing"), plain)
        assertTrue(plain.contains("no picture of the page"), plain)

        val withImage = PreviewImageHint.forDocument("reports/q3.htm", """<body><img src="logo.png"></body>""")!!
        assertTrue(withImage.contains("its first image"), withImage)
    }

    @Test
    fun `a page that names a preview image is left alone`() {
        assertNull(PreviewImageHint.forDocument("q3.html", """<head><meta property="og:image" content="q3.preview.jpg"></head>"""))
        assertNull(PreviewImageHint.forUpload("Q3.HTML", """<head><meta content="https://cdn.example/q3" property="og:image"></head>""".toByteArray()))
    }

    @Test
    fun `an og image link previews cannot show still counts as missing`() {
        assertTrue(PreviewImageHint.forDocument("q3.html", """<head><meta property="og:image" content="q3.svg"></head>""") != null)
    }

    @Test
    fun `other files get no reminder and an upload is only read when it is HTML`() {
        assertNull(PreviewImageHint.forDocument("notes.md", "# Notes"))
        assertNull(PreviewImageHint.forUpload("chart.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertTrue(PreviewImageHint.forUpload("page.html", "<h1>Page</h1>".toByteArray()) != null)
    }
}
