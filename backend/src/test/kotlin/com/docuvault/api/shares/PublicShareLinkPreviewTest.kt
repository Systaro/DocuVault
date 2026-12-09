package com.docuvault.api.shares

import com.docuvault.config.GlobalExceptionHandler
import com.docuvault.domain.space.ShareType
import com.docuvault.domain.space.SharedLink
import com.docuvault.domain.space.Space
import com.docuvault.domain.user.User
import com.docuvault.domain.user.UserRole
import com.docuvault.service.AnnotationService
import com.docuvault.service.ShareAccessTokenService
import com.docuvault.service.ShareAssetResolver
import com.docuvault.service.SharedLinkService
import com.docuvault.service.SpaceLogoService
import com.docuvault.service.branding.BrandingService
import com.docuvault.service.git.GitService
import com.docuvault.service.preview.DocumentPreviewService
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID

/**
 * Slack, Teams and the like unfurl a share link from `/og` and load its image from
 * `/og-image`. They render neither SVG nor data: URIs, so the image has to be a
 * raster file served from a real URL.
 */
class PublicShareLinkPreviewTest {

    @TempDir
    lateinit var repo: Path

    private val owner = User(id = UUID.randomUUID(), email = "alice@example.com", passwordHash = "x", name = "Alice", role = UserRole.EDITOR)
    private val space = Space(id = UUID.randomUUID(), name = "Handbook", slug = "handbook", createdBy = owner)

    private val sharedLinkService = mock(SharedLinkService::class.java)
    private val brandingService = mock(BrandingService::class.java)

    private val gitService = mock(GitService::class.java, Answer { inv ->
        when (inv.method.name) {
            "getContentRoot" -> repo
            "readFile" -> repo.resolve(inv.arguments[1] as String).takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
            else -> null
        }
    })

    private val mockMvc = MockMvcBuilders
        .standaloneSetup(
            PublicShareController(
                sharedLinkService,
                gitService,
                mock(ShareAccessTokenService::class.java),
                mock(AnnotationService::class.java),
                mock(ShareAssetResolver::class.java),
                brandingService,
                DocumentPreviewService(gitService, mock(SpaceLogoService::class.java), brandingService)
            )
        )
        .setControllerAdvice(GlobalExceptionHandler())
        .build()

    private val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)

    @BeforeEach
    fun files() {
        Files.createDirectories(repo.resolve("reports/assets"))
        Files.write(repo.resolve("reports/report.preview.jpg"), jpegBytes)
        Files.writeString(repo.resolve("reports/assets/logo.svg"), "<svg xmlns=\"http://www.w3.org/2000/svg\"/>")
        `when`(brandingService.appName()).thenReturn("Docs")
    }

    private fun share(path: String, password: Boolean = false): String {
        val token = UUID.randomUUID().toString().replace("-", "")
        val link = SharedLink(token = token, space = space, filePath = path, createdBy = owner, shareType = ShareType.FILE)
        if (password) link.passwordHash = "hash"
        `when`(sharedLinkService.findActiveByToken(token)).thenReturn(link)
        return token
    }

    private fun html(path: String, body: String) = Files.writeString(repo.resolve(path), body)

    @Test
    fun `the preview file a document names is served as a JPEG`() {
        html("reports/report.html", """
            <html><head><meta property="og:image" content="report.preview.jpg"></head>
            <body><img src="assets/logo.svg"><h1>Quarterly report</h1></body></html>
        """.trimIndent())
        val token = share("reports/report.html")

        mockMvc.perform(get("/shared/$token/og"))
            .andExpect(status().isOk)
            .andExpect(content().string(containsString("/api/shared/$token/og-image")))
            .andExpect(content().string(containsString("summary_large_image")))
        mockMvc.perform(get("/shared/$token/og-image"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Type", "image/jpeg"))
            .andExpect(content().bytes(jpegBytes))
    }

    @Test
    fun `an embedded base64 preview is served from a real URL`() {
        val dataUri = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpegBytes)
        html("reports/inline.html", """<head><meta property="og:image" content="$dataUri"></head><body><p>Hello there, world of reports.</p></body>""")
        val token = share("reports/inline.html")

        mockMvc.perform(get("/shared/$token/og-image"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Type", "image/jpeg"))
            .andExpect(content().bytes(jpegBytes))
    }

    @Test
    fun `a document whose only image is an SVG gets no og image`() {
        html("reports/logo-only.html", """<body><img src="assets/logo.svg"><p>Only a logo on this page, nothing else.</p></body>""")
        val token = share("reports/logo-only.html")

        mockMvc.perform(get("/shared/$token/og"))
            .andExpect(status().isOk)
            .andExpect(content().string(not(containsString("og:image"))))
        mockMvc.perform(get("/shared/$token/og-image"))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `a password-protected share unfurls with its name only`() {
        html("reports/secret.html", """
            <head><meta name="description" content="Salaries for next year"></head>
            <body><h1>Confidential plan</h1><img src="report.preview.jpg"></body>
        """.trimIndent())
        val token = share("reports/secret.html", password = true)

        mockMvc.perform(get("/shared/$token/og"))
            .andExpect(status().isOk)
            .andExpect(content().string(containsString("<title>secret ")))
            .andExpect(content().string(not(containsString("Confidential plan"))))
            .andExpect(content().string(not(containsString("Salaries"))))
            .andExpect(content().string(not(containsString("og:image"))))
        mockMvc.perform(get("/shared/$token/og-image"))
            .andExpect(status().isNotFound)
    }
}
