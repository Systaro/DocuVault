package com.docuvault.service.preview

import com.docuvault.domain.space.Space
import com.docuvault.domain.space.SpaceType
import com.docuvault.domain.user.User
import com.docuvault.domain.user.UserRole
import com.docuvault.service.SpaceLogoService
import com.docuvault.service.branding.BrandingAsset
import com.docuvault.service.branding.BrandingAssetKind
import com.docuvault.service.branding.BrandingService
import com.docuvault.service.git.GitService
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import software.amazon.awssdk.core.exception.SdkClientException
import java.util.UUID

class DocumentPreviewServiceIconTest {

    private val alice = User(id = UUID.randomUUID(), email = "alice@example.com", passwordHash = "x", name = "Alice", role = UserRole.EDITOR)
    private val group = Space(id = UUID.randomUUID(), name = "Acme", slug = "acme", type = SpaceType.GROUP, createdBy = alice)
    private val handbook = Space(id = UUID.randomUUID(), name = "Handbook", slug = "handbook", parent = group, createdBy = alice)

    private val logos = mock(SpaceLogoService::class.java)
    private val branding = mock(BrandingService::class.java)
    private val service = DocumentPreviewService(mock(GitService::class.java), logos, branding)

    @Test
    fun `a space's own logo comes first`() {
        `when`(logos.load(handbook)).thenReturn(SpaceLogoService.Logo("image/jpeg", byteArrayOf(1)))
        `when`(logos.load(group)).thenReturn(SpaceLogoService.Logo("image/png", byteArrayOf(2)))

        val icon = service.icon(handbook)

        assertEquals("image/jpeg", icon.mimeType)
        assertArrayEquals(byteArrayOf(1), icon.bytes)
    }

    @Test
    fun `without a usable logo of its own a space shows the one of the space above it`() {
        `when`(logos.load(handbook)).thenReturn(SpaceLogoService.Logo("image/svg+xml", "<svg/>".toByteArray()))
        `when`(logos.load(group)).thenReturn(SpaceLogoService.Logo("image/png", byteArrayOf(2)))

        assertArrayEquals(byteArrayOf(2), service.icon(handbook).bytes)
    }

    @Test
    fun `without any space logo it is the install's favicon, if Slack can show it`() {
        `when`(branding.loadAsset(BrandingAssetKind.FAVICON)).thenReturn(BrandingAsset(byteArrayOf(3), "image/png", "1"))
        assertArrayEquals(byteArrayOf(3), service.icon(handbook).bytes)

        `when`(branding.loadAsset(BrandingAssetKind.FAVICON)).thenReturn(BrandingAsset(byteArrayOf(4), "image/x-icon", "2"))
        assertEquals(DocumentPreviewService.APP_ICON, service.icon(handbook))
    }

    @Test
    fun `the product icon is the last resort, also when storage cannot be read`() {
        `when`(logos.load(handbook)).thenThrow(SdkClientException.create("MinIO is down"))

        val icon = service.icon(handbook)

        assertEquals("image/png", icon.mimeType)
        assertArrayEquals(PNG_SIGNATURE, icon.bytes.copyOf(PNG_SIGNATURE.size))
    }

    private companion object {
        val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
