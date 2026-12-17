package org.example.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * Админ (проверяющий скрины). Известен по numeric [telegramId] и/или по [username].
 * username-админ привязывается к id автоматически, как только впервые напишет боту.
 */
@Entity
@Table(name = "admins")
class AdminEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "telegram_id", unique = true)
    val telegramId: Long? = null,

    /** Нормализованный username: без @, в lowercase. */
    @Column(name = "username", unique = true)
    val username: String? = null,

    @Column(name = "added_by")
    val addedBy: Long? = null,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)
