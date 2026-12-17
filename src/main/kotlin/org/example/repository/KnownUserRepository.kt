package org.example.repository

import org.example.entity.KnownUserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface KnownUserRepository : JpaRepository<KnownUserEntity, Long> {
    fun existsByTelegramId(telegramId: Long): Boolean
    fun existsByUsername(username: String): Boolean
    fun existsByPhone(phone: String): Boolean
}
