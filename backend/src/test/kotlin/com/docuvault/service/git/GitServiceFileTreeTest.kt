package com.docuvault.service.git

import com.docuvault.domain.space.Space
import com.docuvault.domain.user.User
import com.docuvault.service.SettingsService
import com.sun.management.UnixOperatingSystemMXBean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * The file tree lists every folder of a space on each request. A listing that is not
 * closed keeps a directory handle open for good, and on a busy install that ran the
 * backend out of file handles within a day.
 */
class GitServiceFileTreeTest {

    @TempDir
    lateinit var reposDir: Path

    private val gitService by lazy { GitService(reposDir.toString(), mock(SettingsService::class.java), "docuvault-bot@localhost") }
    private val space = Space(id = UUID.randomUUID(), name = "Handbook", slug = "handbook", createdBy = User(email = "alice@example.com", passwordHash = "", name = "Alice"))

    private fun openFiles() = (ManagementFactory.getOperatingSystemMXBean() as UnixOperatingSystemMXBean).openFileDescriptorCount

    @Test
    fun `building the file tree leaves no directory handle open`() {
        val root = gitService.getContentRoot(space)
        for (i in 1..10) {
            Files.createDirectories(root.resolve("guides/part-$i/notes"))
            Files.writeString(root.resolve("guides/part-$i/notes/page.md"), "# Page $i")
        }
        assertEquals(1, gitService.getFileTree(space).size)

        val before = openFiles()
        repeat(200) { gitService.getFileTree(space) }
        val leaked = openFiles() - before

        // 200 trees of 22 folders each would leak 4400 handles; allow a little noise.
        assertTrue(leaked < 50, "the file tree left $leaked file handles open")
    }
}
