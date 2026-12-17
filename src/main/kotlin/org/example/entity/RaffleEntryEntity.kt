package org.example.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant

enum class RaffleStatus { PENDING, APPROVED, REJECTED }

@Entity
@Table(
    name = "raffle_entries",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_raffle_event_telegram", columnNames = ["event_id", "telegram_id"])
    ]
)
class RaffleEntryEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "event_id", nullable = false)
    val event: EventEntity,

    @Column(name = "telegram_id", nullable = false)
    val telegramId: Long,

    @Column(name = "username")
    val username: String? = null,

    @Column(name = "first_name")
    val firstName: String? = null,

    @Column(name = "screenshot_file_id", nullable = false, length = 512)
    val screenshotFileId: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    var status: RaffleStatus = RaffleStatus.PENDING,

    @Column(name = "is_winner", nullable = false)
    var isWinner: Boolean = false,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "reviewed_by")
    var reviewedBy: Long? = null,

    @Column(name = "reviewed_at")
    var reviewedAt: Instant? = null
)
