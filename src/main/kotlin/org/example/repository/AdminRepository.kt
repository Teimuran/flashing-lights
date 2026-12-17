package org.example.repository

import org.example.entity.AdminEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface AdminRepository : JpaRepository<AdminEntity, Long> {
    fun existsByTelegramId(telegramId: Long): Boolean
    fun findByTelegramId(telegramId: Long): AdminEntity?
    fun findByUsername(username: String): AdminEntity?
    fun findAllByOrderByIdAsc(): List<AdminEntity>
}
