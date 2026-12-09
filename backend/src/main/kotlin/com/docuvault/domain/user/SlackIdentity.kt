package com.docuvault.domain.user

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/** A Slack account a user proved is theirs with Sign in with Slack. */
@Entity
@Table(name = "slack_identities")
class SlackIdentity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,

    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    @Column(name = "slack_team_id", nullable = false)
    val slackTeamId: String,

    @Column(name = "slack_user_id", nullable = false)
    val slackUserId: String,

    @Column(name = "slack_name")
    val slackName: String? = null,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)
