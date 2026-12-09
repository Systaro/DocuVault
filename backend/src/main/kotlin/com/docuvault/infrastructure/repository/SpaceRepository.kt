package com.docuvault.infrastructure.repository

import com.docuvault.domain.space.Space
import com.docuvault.domain.space.SpaceType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.*

@Repository
interface SpaceRepository : JpaRepository<Space, UUID> {
    fun findBySlug(slug: String): Space?
    fun existsBySlug(slug: String): Boolean

    // Hierarchy queries
    fun findByParentId(parentId: UUID): List<Space>

    @Query("SELECT s FROM Space s WHERE s.parent IS NULL")
    fun findByParentIdIsNull(): List<Space>

    fun findBySlugAndParentId(slug: String, parentId: UUID?): Space?

    @Query("SELECT s FROM Space s WHERE s.slug = :slug AND s.parent IS NULL")
    fun findBySlugAndParentIsNull(slug: String): Space?

    @Query("SELECT COUNT(s) FROM Space s WHERE s.parent.id = :parentId")
    fun countChildren(parentId: UUID): Long

    // User access queries
    @Query("SELECT s FROM Space s JOIN s.permissions p WHERE p.user.id = :userId")
    fun findAllByUserId(userId: UUID): List<Space>

    @Query("SELECT s FROM Space s JOIN s.permissions p WHERE p.user.id = :userId AND s.parent IS NULL")
    fun findTopLevelByUserId(userId: UUID): List<Space>

    /** Spaces the user reaches through a team they belong to, rather than a direct grant. */
    @Query(
        """
        SELECT DISTINCT p.space FROM TeamSpacePermission p
        WHERE p.team.id IN (SELECT m.team.id FROM TeamMembership m WHERE m.user.id = :userId)
        """
    )
    fun findAllByTeamMemberUserId(userId: UUID): List<Space>

    // Sync queries - only for repositories
    @Query("SELECT s FROM Space s WHERE s.syncEnabled = true AND s.type = 'REPOSITORY'")
    fun findAllRepositoriesWithSyncEnabled(): List<Space>

    @Query("SELECT s FROM Space s WHERE s.syncEnabled = true")
    fun findAllWithSyncEnabled(): List<Space>

    @Modifying
    @Query("UPDATE Space s SET s.lastSyncedAt = :syncedAt, s.lastSyncError = :error, s.lastSyncFilesChanged = :filesChanged WHERE s.id = :id")
    fun updateSyncStatus(id: UUID, syncedAt: Instant?, error: String?, filesChanged: Int? = null)

    @Modifying(clearAutomatically = true)
    @Query(value = "UPDATE spaces SET parent_id = :parentId, updated_at = NOW() WHERE id = :id", nativeQuery = true)
    fun updateParent(id: UUID, parentId: UUID?)

    @Query("SELECT s FROM Space s WHERE s.slug = :slug AND s.parent.id = :parentId AND s.id != :excludeId")
    fun findBySlugAndParentIdExcluding(slug: String, parentId: UUID?, excludeId: UUID): Space?

    @Query("SELECT s FROM Space s WHERE s.slug = :slug AND s.parent IS NULL AND s.id != :excludeId")
    fun findBySlugAndParentIsNullExcluding(slug: String, excludeId: UUID): Space?

    // Type-based queries
    fun findByType(type: SpaceType): List<Space>

    @Query("SELECT s FROM Space s WHERE s.type = :type AND s.parent IS NULL")
    fun findTopLevelByType(type: SpaceType): List<Space>
}

/** Walks a slug path (`team/handbook`) down the space tree, ignoring permissions. */
fun SpaceRepository.findByPath(slugs: List<String>): Space? {
    if (slugs.isEmpty()) return null
    var current = findBySlugAndParentIsNull(slugs[0])
    for (slug in slugs.drop(1)) {
        current = findBySlugAndParentId(slug, (current ?: return null).id)
    }
    return current
}
