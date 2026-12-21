package org.example.repository

import org.example.entity.RaffleEntryEntity
import org.example.entity.RaffleStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface RaffleEntryRepository : JpaRepository<RaffleEntryEntity, Long> {
    fun existsByEventIdAndTelegramId(eventId: Long, telegramId: Long): Boolean
    fun findByEventIdAndTelegramId(eventId: Long, telegramId: Long): RaffleEntryEntity?
    fun findByEventIdAndStatus(eventId: Long, status: RaffleStatus): List<RaffleEntryEntity>
    fun findAllByEventIdOrderByIdAsc(eventId: Long): List<RaffleEntryEntity>

    fun deleteByEventIdAndTelegramId(eventId: Long, telegramId: Long): Long
    fun deleteByEventIdAndUsernameIgnoreCase(eventId: Long, username: String): Long
}
