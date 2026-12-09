package com.docuvault.infrastructure.repository

import com.docuvault.domain.user.SlackIdentity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
interface SlackIdentityRepository : JpaRepository<SlackIdentity, UUID> {
    fun findBySlackTeamIdAndSlackUserId(slackTeamId: String, slackUserId: String): SlackIdentity?
    fun findByUserId(userId: UUID): List<SlackIdentity>

    @Modifying
    @Query("DELETE FROM SlackIdentity s WHERE s.userId = :userId OR (s.slackTeamId = :teamId AND s.slackUserId = :slackUserId)")
    fun deleteConflicting(userId: UUID, teamId: String, slackUserId: String)

    @Modifying
    @Query("DELETE FROM SlackIdentity s WHERE s.userId = :userId")
    fun deleteByUser(userId: UUID)
}
