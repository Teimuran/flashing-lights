package org.example.service

import org.example.entity.KnownUserEntity
import org.example.repository.KnownUserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class KnownUserService(
    private val knownUserRepository: KnownUserRepository
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Знаком ли пользователь по telegram_id / username / телефону. */
    fun isKnown(telegramId: Long, username: String?, phone: String?): Boolean {
        if (knownUserRepository.existsByTelegramId(telegramId)) return true
        if (username != null && knownUserRepository.existsByUsername(username)) return true
        if (phone != null && knownUserRepository.existsByPhone(phone)) return true
        return false
    }

    /**
     * Добавляет запись, если её ещё нет (сверка по username и телефону).
     * @return true — добавлено, false — дубль/пусто.
     */
    @Transactional
    fun addIfNew(username: String?, phone: String?, firstName: String?, source: String): Boolean {
        val u = normalizeUsername(username)
        val p = normalizePhone(phone)
        if (u == null && p == null) return false

        if (u != null && knownUserRepository.existsByUsername(u)) return false
        if (p != null && knownUserRepository.existsByPhone(p)) return false

        knownUserRepository.save(
            KnownUserEntity(username = u, phone = p, firstName = firstName, source = source)
        )
        return true
    }

    /** Числовые telegram_id известных юзеров — кому бот может написать (для рассылок). */
    fun allTelegramIds(): List<Long> = knownUserRepository.findDistinctTelegramIds()

    /** Сколько известных юзеров восстановлено без числового id (по @username бот писать не умеет). */
    fun countWithoutTelegramId(): Long = knownUserRepository.countByTelegramIdIsNull()

    private fun normalizeUsername(raw: String?): String? {
        if (raw == null) return null
        val v = raw.trim().removePrefix("@").lowercase()
        return v.ifEmpty { null }
    }

    private fun normalizePhone(raw: String?): String? {
        if (raw == null) return null
        val v = raw.filter { it.isDigit() }
        return v.ifEmpty { null }
    }
}
