package org.example.service

import org.example.entity.AdminEntity
import org.example.repository.AdminRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AdminService(
    private val adminRepository: AdminRepository
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Админ по numeric id ИЛИ по @username. */
    fun isAdmin(telegramId: Long, username: String?): Boolean {
        if (adminRepository.existsByTelegramId(telegramId)) return true
        val norm = normalize(username) ?: return false
        return adminRepository.findByUsername(norm) != null
    }

    /**
     * Вызывается на каждом апдейте от юзера. Если он админ по username, но ещё без id —
     * привязываем id, иначе в личку ему заявки не отправить (Telegram требует известный chat id).
     */
    @Transactional
    fun touch(telegramId: Long, username: String?) {
        val norm = normalize(username)
        val byId = adminRepository.findByTelegramId(telegramId)
        if (byId != null) {
            if (norm != null && byId.username != norm) {
                adminRepository.save(copy(byId, telegramId = telegramId, username = norm))
                log.info("Админ id=$telegramId: обновлён username на @$norm")
            }
            return
        }
        if (norm != null) {
            val byName = adminRepository.findByUsername(norm)
            if (byName != null && byName.telegramId == null) {
                adminRepository.save(copy(byName, telegramId = telegramId, username = norm))
                log.info("Админ @$norm привязан к id=$telegramId")
            }
        }
    }

    /** numeric id всех админов — кому можно слать заявки в личку. */
    fun listIds(): List<Long> = adminRepository.findAllByOrderByIdAsc().mapNotNull { it.telegramId }

    /** Человекочитаемый список админов. */
    fun list(): List<String> = adminRepository.findAllByOrderByIdAsc().map { a ->
        when {
            a.telegramId != null && a.username != null -> "id=${a.telegramId} (@${a.username})"
            a.telegramId != null -> "id=${a.telegramId}"
            else -> "@${a.username} (ещё не писал боту)"
        }
    }

    /**
     * Принимает numeric id или @username.
     * @return true — добавлен; false — уже есть; null — не распознан.
     */
    @Transactional
    fun addAdmin(raw: String, addedBy: Long?): Boolean? {
        val value = raw.trim()
        if (value.isEmpty()) return null

        val asId = value.toLongOrNull()
        if (asId != null) {
            if (adminRepository.existsByTelegramId(asId)) return false
            adminRepository.save(AdminEntity(telegramId = asId, addedBy = addedBy))
            log.info("Добавлен админ id=$asId (кем: $addedBy)")
            return true
        }

        val norm = normalize(value) ?: return null
        if (adminRepository.findByUsername(norm) != null) return false
        adminRepository.save(AdminEntity(username = norm, addedBy = addedBy))
        log.info("Добавлен админ @$norm (кем: $addedBy)")
        return true
    }

    /** Идемпотентно заводит стартовых админов из конфига (id или @username). */
    @Transactional
    fun bootstrap(entries: List<String>) {
        entries.forEach { entry ->
            val value = entry.trim()
            if (value.isEmpty()) return@forEach

            val asId = value.toLongOrNull()
            if (asId != null) {
                if (!adminRepository.existsByTelegramId(asId)) {
                    adminRepository.save(AdminEntity(telegramId = asId))
                    log.info("Стартовый админ id=$asId заведён из конфига")
                }
            } else {
                val norm = normalize(value) ?: return@forEach
                if (adminRepository.findByUsername(norm) == null) {
                    adminRepository.save(AdminEntity(username = norm))
                    log.info("Стартовый админ @$norm заведён из конфига")
                }
            }
        }
    }

    private fun copy(a: AdminEntity, telegramId: Long?, username: String?): AdminEntity =
        AdminEntity(
            id = a.id,
            telegramId = telegramId,
            username = username,
            addedBy = a.addedBy,
            createdAt = a.createdAt
        )

    private fun normalize(raw: String?): String? {
        if (raw == null) return null
        val v = raw.trim().removePrefix("@").lowercase()
        if (v.isEmpty() || v.any { it.isWhitespace() }) return null
        return v
    }
}
