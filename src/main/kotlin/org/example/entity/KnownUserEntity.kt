package org.example.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * "Известный" пользователь: тот, кто уже получал бесплатную проходку (в т.ч. восстановленный
 * из FLAT после падения БД). Ключ может быть telegram_id, username и/или телефон.
 */
@Entity
@Table(name = "known_users")
class KnownUserEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "telegram_id")
    var telegramId: Long? = null,

    /** Нормализованный username: без @, в lowercase. */
    @Column(name = "username")
    val username: String? = null,

    /** Только цифры. */
    @Column(name = "phone")
    val phone: String? = null,

    @Column(name = "first_name")
    val firstName: String? = null,

    @Column(name = "source", nullable = false)
    val source: String = "FLAT_IMPORT",

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now()
)
