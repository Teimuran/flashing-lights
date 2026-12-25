package org.example.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * Кто-либо, кто писал боту. Держим id + последние username/имя, чтобы рассылки доставали
 * аудиторию независимо от таблиц ивента: бот не может ни запросить список своих чатов,
 * ни превратить @username в id.
 */
@Entity
@Table(name = "bot_users")
class BotUserEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "telegram_id", nullable = false)
    val telegramId: Long,

    /** Нормализованный username: без @, в lowercase. */
    @Column(name = "username")
    var username: String? = null,

    @Column(name = "first_name")
    var firstName: String? = null,

    @Column(name = "first_seen_at", nullable = false)
    val firstSeenAt: Instant = Instant.now(),

    @Column(name = "last_seen_at", nullable = false)
    var lastSeenAt: Instant = Instant.now()
)
