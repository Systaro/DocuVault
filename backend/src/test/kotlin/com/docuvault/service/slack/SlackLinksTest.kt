package com.docuvault.service.slack

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SlackLinksTest {
    private val base = "https://docs.example.com"

    @Test
    fun `a document link carries the space path and the decoded file path`() {
        assertEquals(
            LinkTarget.Document(listOf("team", "handbook"), "guides/setup guide.md"),
            SlackLinks.parse("https://docs.example.com/spaces/team/handbook/doc?path=guides%2Fsetup%20guide.md", base)
        )
    }

    @Test
    fun `a plus in the file path stays a plus when it is escaped`() {
        assertEquals(
            LinkTarget.Document(listOf("handbook"), "c++/notes.md"),
            SlackLinks.parse("https://docs.example.com/spaces/handbook/doc?path=c%2B%2B%2Fnotes.md", base)
        )
    }

    @Test
    fun `space pages and the space itself point at the space`() {
        assertEquals(LinkTarget.SpaceHome(listOf("team", "handbook")), SlackLinks.parse("$base/spaces/team/handbook", base))
        assertEquals(LinkTarget.SpaceHome(listOf("team", "handbook")), SlackLinks.parse("$base/spaces/team/handbook/tasks", base))
        assertEquals(LinkTarget.SpaceHome(listOf("tasks")), SlackLinks.parse("$base/spaces/tasks", base))
    }

    @Test
    fun `a share link gives its token, also for a file inside a shared folder`() {
        assertEquals(LinkTarget.Share("ab12cd"), SlackLinks.parse("$base/share/ab12cd", base))
        assertEquals(LinkTarget.Share("ab12cd"), SlackLinks.parse("$base/share/ab12cd/docs/a.md", base))
        assertNull(SlackLinks.parse("$base/share/not-a-token", base))
    }

    @Test
    fun `links to another host, other pages or without a path are ignored`() {
        assertNull(SlackLinks.parse("https://evil.example.org/spaces/team/doc?path=a.md", base))
        assertNull(SlackLinks.parse("$base/ask", base))
        assertNull(SlackLinks.parse("$base/spaces/team/doc", base))
        assertNull(SlackLinks.parse("$base/spaces/team/doc?path=%zz", base))
        assertNull(SlackLinks.parse("not a url", base))
    }

    @Test
    fun `an install below a sub-path only matches links under it`() {
        val sub = "https://example.com/docs/"
        assertEquals(LinkTarget.SpaceHome(listOf("team")), SlackLinks.parse("https://example.com/docs/spaces/team", sub))
        assertNull(SlackLinks.parse("https://example.com/spaces/team", sub))
    }
}
