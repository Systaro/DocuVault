package com.docuvault.service.slack

import com.docuvault.domain.space.ShareType
import com.docuvault.domain.space.SharedLink
import com.docuvault.domain.space.Space
import com.docuvault.domain.user.SlackIdentity
import com.docuvault.domain.user.User
import com.docuvault.domain.user.UserRole
import com.docuvault.infrastructure.repository.SlackIdentityRepository
import com.docuvault.infrastructure.repository.SpaceRepository
import com.docuvault.infrastructure.repository.UserRepository
import com.docuvault.service.PermissionService
import com.docuvault.service.SettingsService
import com.docuvault.service.SharedLinkService
import com.docuvault.service.SpaceLogoService
import com.docuvault.service.branding.BrandingService
import com.docuvault.service.git.GitService
import com.docuvault.service.preview.DocumentPreviewService
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID

class SlackUnfurlServiceTest {

    @TempDir
    lateinit var repo: Path

    private val json = ObjectMapper()
    private val alice = User(id = UUID.randomUUID(), email = "alice@example.com", passwordHash = "x", name = "Alice", role = UserRole.EDITOR)
    private val bob = User(id = UUID.randomUUID(), email = "bob@example.com", passwordHash = "x", name = "Bob", role = UserRole.VIEWER)
    private val space = Space(id = UUID.randomUUID(), name = "Handbook", slug = "handbook", createdBy = alice)

    private val settings = mock(SettingsService::class.java)
    private val users = mock(UserRepository::class.java)
    private val spaces = mock(SpaceRepository::class.java)
    private val permissions = mock(PermissionService::class.java)
    private val shares = mock(SharedLinkService::class.java)
    private val branding = mock(BrandingService::class.java)
    private val identities = mock(SlackIdentityRepository::class.java)
    private val connect = mock(SlackConnectService::class.java)
    private val spaceLogos = mock(SpaceLogoService::class.java)

    /** Slack's answers by user id, and every call the service made. */
    private val slackEmails = mutableMapOf("UALICE" to "Alice@Example.com", "UBOB" to "bob@example.com")
    private val calls = mutableListOf<Pair<String, Map<String, String>>>()
    private var refuseSlackFiles = false

    @Suppress("UNCHECKED_CAST")
    private val slack = mock(SlackApi::class.java, Answer { inv ->
        when (inv.method.name) {
            "call" -> {
                val method = inv.arguments[1] as String
                val params = inv.arguments[2] as Map<String, String>
                calls += method to params
                when (method) {
                    "users.info" -> slackEmails[params["user"]]
                        ?.let { json.readTree("""{"ok":true,"user":{"profile":{"email":"$it"}}}""") }
                        ?: json.readTree("""{"ok":false,"error":"user_not_found"}""")
                    "chat.unfurl" -> json.readTree(
                        if (refuseSlackFiles && params["unfurls"]!!.contains("slack_file")) """{"ok":false,"error":"invalid_blocks"}""" else """{"ok":true}"""
                    )
                    else -> json.readTree("""{"ok":false,"error":"unexpected"}""")
                }
            }
            "uploadImage" -> {
                calls += "upload" to mapOf("filename" to inv.arguments[1] as String)
                "F0PREVIEW"
            }
            else -> null
        }
    })

    private val gitService = mock(GitService::class.java, Answer { inv ->
        when (inv.method.name) {
            "getContentRoot" -> repo
            "readFile" -> repo.resolve(inv.arguments[1] as String).takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
            else -> null
        }
    })

    private val service = SlackUnfurlService(
        settings, slack, users, spaces, permissions, shares, DocumentPreviewService(gitService, spaceLogos, branding), branding, json, identities, connect,
        mock(PlatformTransactionManager::class.java, Answer { inv ->
            if (inv.method.name == "getTransaction") SimpleTransactionStatus() else null
        }),
        "https://docs.example.com"
    ).apply { retryDelayMs = 0 }

    private val docUrl = "https://docs.example.com/spaces/handbook/doc?path=reports%2Fq3.html"

    @BeforeEach
    fun setUp() {
        `when`(settings.getSlackBotToken()).thenReturn("xoxb-test")
        `when`(branding.appName()).thenReturn("Acme Docs")
        `when`(users.findByEmail("alice@example.com")).thenReturn(alice)
        `when`(users.findByEmail("bob@example.com")).thenReturn(bob)
        `when`(users.findById(alice.id!!)).thenReturn(java.util.Optional.of(alice))
        `when`(connect.connectPageUrl()).thenReturn("https://docs.example.com/account?slack=connect#slack")
        `when`(spaces.findBySlugAndParentIsNull("handbook")).thenReturn(space)
        `when`(permissions.hasAccess(alice.id!!, space.id!!, alice.role)).thenReturn(true)
        `when`(permissions.hasAccess(bob.id!!, space.id!!, bob.role)).thenReturn(false)

        Files.createDirectories(repo.resolve("reports"))
        Files.write(repo.resolve("reports/q3.preview.jpg"), byteArrayOf(1, 2, 3))
        Files.writeString(
            repo.resolve("reports/q3.html"),
            """<html><head><meta name="description" content="Revenue & churn for Q3">
               <meta property="og:image" content="q3.preview.jpg"></head><body><h1>Q3 <em>report</em></h1></body></html>"""
        )
    }

    private fun event(url: String, user: String = "UALICE", source: String? = null, external: Boolean = false): JsonNode {
        val composer = if (source != null) ""","unfurl_id":"C1.123.abc","source":"$source"""" else ""
        return json.readTree(
            """{"type":"event_callback","team_id":"T1","is_ext_shared_channel":$external,
               "event":{"type":"link_shared","channel":"C1","message_ts":"123.456","user":"$user"$composer,
               "links":[{"domain":"docs.example.com","url":"$url"}]}}"""
        )
    }

    private fun unfurlCalls() = calls.filter { it.first == "chat.unfurl" }.map { it.second }

    private fun blocks(params: Map<String, String>, url: String = docUrl) = json.readTree(params["unfurls"]).path(url).path("blocks")

    @Test
    fun `a poster who can open the document gets title, description, space and preview image`() {
        service.unfurl(event(docUrl))

        val unfurl = unfurlCalls().single()
        assertEquals("C1", unfurl["channel"])
        assertEquals("123.456", unfurl["ts"])
        val blocks = blocks(unfurl)
        assertEquals("*<$docUrl|Q3 report>*\nRevenue &amp; churn for Q3", blocks[0].path("text").path("text").asText())
        assertEquals("F0PREVIEW", blocks[1].path("slack_file").path("id").asText())
        assertEquals("Acme Docs · Handbook · reports/q3.html", blocks[2].path("elements")[0].path("text").asText())
    }

    @Test
    fun `the same image is uploaded once`() {
        service.unfurl(event(docUrl))
        service.unfurl(event(docUrl))
        assertEquals(1, calls.count { it.first == "upload" })
    }

    @Test
    fun `a poster without access, without an account or with an unknown email gets nothing`() {
        service.unfurl(event(docUrl, user = "UBOB"))
        service.unfurl(event(docUrl, user = "UNKNOWN"))
        slackEmails["UCAROL"] = "carol@example.com"
        service.unfurl(event(docUrl, user = "UCAROL"))
        assertTrue(unfurlCalls().isEmpty())
    }

    @Test
    fun `a channel shared with another organisation never shows the document`() {
        service.unfurl(event(docUrl, external = true))
        assertTrue(unfurlCalls().isEmpty())
        assertFalse(calls.any { it.first == "users.info" })
    }

    @Test
    fun `the message box gets a preview built from the URL alone`() {
        service.unfurl(event(docUrl, source = "composer"))

        val unfurl = unfurlCalls().single()
        assertEquals("C1.123.abc", unfurl["unfurl_id"])
        assertEquals("composer", unfurl["source"])
        val blocks = blocks(unfurl)
        assertEquals("*<$docUrl|q3>*", blocks[0].path("text").path("text").asText())
        assertEquals("Acme Docs · handbook", blocks[1].path("elements")[0].path("text").asText())
        assertFalse(calls.any { it.first == "users.info" || it.first == "upload" })
    }

    @Test
    fun `when Slack refuses the image the preview goes out without it`() {
        refuseSlackFiles = true
        service.unfurl(event(docUrl))

        val attempts = unfurlCalls()
        assertEquals(3, attempts.size)
        assertFalse(attempts.last()["unfurls"]!!.contains("slack_file"))
    }

    @Test
    fun `a share link shows its public preview anywhere, and only its name behind a password`() {
        val open = SharedLink(token = "ab12", space = space, filePath = "reports/q3.html", createdBy = alice, shareType = ShareType.FILE)
        val locked = SharedLink(token = "cd34", space = space, filePath = "reports/q3.html", createdBy = alice, shareType = ShareType.FILE)
            .apply { passwordHash = "hash" }
        `when`(shares.findActiveByToken("ab12")).thenReturn(open)
        `when`(shares.findActiveByToken("cd34")).thenReturn(locked)

        val openUrl = "https://docs.example.com/share/ab12"
        service.unfurl(event(openUrl, external = true))
        val openBlocks = blocks(unfurlCalls().last(), openUrl)
        assertTrue(openBlocks[0].path("text").path("text").asText().startsWith("*<$openUrl|Q3 report>*"))
        assertEquals("https://docs.example.com/api/shared/ab12/og-image", openBlocks[1].path("image_url").asText())

        val lockedUrl = "https://docs.example.com/share/cd34"
        service.unfurl(event(lockedUrl))
        val lockedBlocks = blocks(unfurlCalls().last(), lockedUrl)
        assertEquals("*<$lockedUrl|q3>*", lockedBlocks[0].path("text").path("text").asText())
        assertEquals("context", lockedBlocks[1].path("type").asText())
    }

    @Test
    fun `an embedded base64 preview is uploaded, SVG and WebP are left out`() {
        val jpeg = Base64.getEncoder().encodeToString(byteArrayOf(9, 9, 9))
        Files.writeString(repo.resolve("reports/q3.html"), """<meta property="og:image" content="data:image/jpeg;base64,$jpeg"><h1>Q3</h1>""")
        service.unfurl(event(docUrl))
        assertEquals("F0PREVIEW", blocks(unfurlCalls().last())[1].path("slack_file").path("id").asText())

        Files.writeString(repo.resolve("reports/q3.html"), """<meta property="og:image" content="q3.webp"><h1>Q3</h1>""")
        Files.write(repo.resolve("reports/q3.webp"), byteArrayOf(4, 5, 6))
        service.unfurl(event(docUrl))
        val blocks = blocks(unfurlCalls().last())
        assertEquals("context", blocks[1].path("type").asText())
        assertEquals("F0PREVIEW", blocks[0].path("accessory").path("slack_file").path("id").asText())
    }

    @Test
    fun `a document without a preview image shows the space's logo beside the text`() {
        `when`(spaceLogos.load(space)).thenReturn(SpaceLogoService.Logo("image/png", byteArrayOf(7, 7, 7)))
        Files.writeString(repo.resolve("reports/notes.md"), "# Notes\n\nWhat we decided on Monday.")
        val url = "https://docs.example.com/spaces/handbook/doc?path=reports%2Fnotes.md"

        service.unfurl(event(url))

        val blocks = blocks(unfurlCalls().single(), url)
        assertEquals(2, blocks.size())
        val accessory = blocks[0].path("accessory")
        assertEquals("F0PREVIEW", accessory.path("slack_file").path("id").asText())
        assertEquals("Icon of Notes", accessory.path("alt_text").asText())
        assertTrue(calls.single { it.first == "upload" }.second["filename"]!!.endsWith(".png"))
    }

    @Test
    fun `a link to a space shows its name and icon`() {
        `when`(spaceLogos.load(space)).thenReturn(SpaceLogoService.Logo("image/jpeg", byteArrayOf(8, 8, 8)))
        val url = "https://docs.example.com/spaces/handbook"

        service.unfurl(event(url))

        val blocks = blocks(unfurlCalls().single(), url)
        assertEquals("*<$url|Handbook>*", blocks[0].path("text").path("text").asText())
        assertEquals("F0PREVIEW", blocks[0].path("accessory").path("slack_file").path("id").asText())
    }

    @Test
    fun `mrkdwn control characters in a title are escaped`() {
        val preview = SlackUnfurlService.Preview("<b>R&D</b>", null, "Acme Docs", null)
        val text = SlackUnfurlService.blocks("https://docs.example.com/x", preview, null)[0]["text"] as Map<*, *>
        assertEquals("*<https://docs.example.com/x|&lt;b&gt;R&amp;D&lt;/b&gt;>*", text["text"])
    }

    @Test
    fun `links that are not to this install are not answered`() {
        assertNull(service.previewFor("https://elsewhere.example.org/spaces/handbook/doc?path=a.md", false, alice))
        service.unfurl(event("https://docs.example.com/spaces/missing/doc?path=a.md"))
        assertTrue(unfurlCalls().isEmpty())
    }

    @Test
    fun `a connected Slack account wins over a Slack email that matches no one`() {
        slackEmails["UALIAS"] = "a.liddell@example.com"
        `when`(identities.findBySlackTeamIdAndSlackUserId("T1", "UALIAS"))
            .thenReturn(SlackIdentity(userId = alice.id!!, slackTeamId = "T1", slackUserId = "UALIAS"))

        service.unfurl(event(docUrl, user = "UALIAS"))

        assertTrue(blocks(unfurlCalls().single())[0].path("text").path("text").asText().contains("Q3 report"))
        assertFalse(calls.any { it.first == "users.info" })
    }

    @Test
    fun `a poster nobody recognises is invited to connect, without a preview`() {
        `when`(connect.isAvailable()).thenReturn(true)
        slackEmails["UCAROL"] = "carol@example.com"

        service.unfurl(event(docUrl, user = "UCAROL"))

        val unfurl = unfurlCalls().single()
        assertEquals("https://docs.example.com/account?slack=connect#slack", unfurl["user_auth_url"])
        assertTrue(unfurl["user_auth_message"]!!.contains("Connect Slack"))
        assertEquals("{}", unfurl["unfurls"])
    }

    @Test
    fun `no invitation when connecting is not set up, for a share link, or for a known poster without access`() {
        slackEmails["UCAROL"] = "carol@example.com"
        service.unfurl(event(docUrl, user = "UCAROL"))

        `when`(connect.isAvailable()).thenReturn(true)
        service.unfurl(event("https://docs.example.com/share/ffff", user = "UCAROL"))
        service.unfurl(event(docUrl, user = "UBOB"))

        assertTrue(unfurlCalls().isEmpty())
    }
}
