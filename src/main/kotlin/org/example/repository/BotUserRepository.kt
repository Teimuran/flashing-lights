package org.example.repository

import org.example.entity.BotUserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository

@Repository
interface BotUserRepository : JpaRepository<BotUserEntity, Long> {
    fun findByTelegramId(telegramId: Long): BotUserEntity?

    @Query("select b.telegramId from BotUserEntity b")
    fun findAllTelegramIds(): List<Long>
}
