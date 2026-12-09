package com.docuvault.service

import com.docuvault.domain.space.Space
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException

/** Reads a space's logo, stored in the logo bucket as `<space id>.<extension>`. */
@Service
class SpaceLogoService(
    private val s3Client: S3Client,
    @Value("\${minio.bucket}") private val bucket: String
) {
    class Logo(val mimeType: String, val bytes: ByteArray)

    fun load(space: Space): Logo? {
        if (space.logoUrl == null) return null
        for ((extension, mimeType) in TYPES) {
            try {
                val bytes = s3Client.getObject(GetObjectRequest.builder().bucket(bucket).key("${space.id}.$extension").build())
                    .use { it.readAllBytes() }
                return Logo(mimeType, bytes)
            } catch (_: NoSuchKeyException) {
                continue
            }
        }
        return null
    }

    companion object {
        /** The extensions an upload is stored under, in the order they are looked for. */
        val TYPES = listOf("png" to "image/png", "jpg" to "image/jpeg", "svg" to "image/svg+xml", "webp" to "image/webp")
    }
}
