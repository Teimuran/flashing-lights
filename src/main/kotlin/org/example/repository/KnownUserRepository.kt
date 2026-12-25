package org.example.repository

import org.example.entity.KnownUserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository

@Repository
interface KnownUserRepository : JpaRepository<KnownUserEntity, Long> {
    fun existsByTelegramId(telegramId: Long): Boolean
    fun existsByUsername(username: String): Boolean
    fun existsByPhone(phone: String): Boolean
    fun findByUsername(username: String): KnownUserEntity?

    /** Числовые telegram_id известных юзеров (для служебных рассылок). */
    @Query("select distinct k.telegramId from KnownUserEntity k where k.telegramId is not null")
    fun findDistinctTelegramIds(): List<Long>

    /** Сколько известных юзеров восстановлено без числового id (написать им бот не может). */
    fun countByTelegramIdIsNull(): Long
}
