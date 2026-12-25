package org.example.service

import org.example.entity.BotUserEntity
import org.example.repository.BotUserRepository
import org.example.repository.KnownUserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

/**
 * Постоянная запись аудитории: id каждого, кто написал боту (любой апдейт).
 * Заодно «оживляет» восстановленные из FLAT записи: если известный юзер вернулся и его
 * username совпал — привязываем к known_users настоящий telegram_id, и он снова достижим
 * для рассылок. Бот сам получить id по @username не может.
 */
@Service
class BotUserService(
    private val botUserRepository: BotUserRepository,
    private val knownUserRepository: KnownUserRepository
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Upsert на каждый входящий апдейт; last_seen_at обновляем не чаще раза в час. */
    @Transactional
    fun touch(telegramId: Long, username: String?, firstName: String?) {
        val u = normalizeUsername(username)
        val existing = botUserRepository.findByTelegramId(telegramId)
        if (existing == null) {
            botUserRepository.save(
                BotUserEntity(telegramId = telegramId, username = u, firstName = firstName)
            )
            log.info("Новый контакт бота: $telegramId (@${u ?: "-"})")
        } else {
            val stale = existing.lastSeenAt.isBefore(Instant.now().minus(Duration.ofHours(1)))
            if (existing.username != u || existing.firstName != firstName || stale) {
                existing.username = u
                existing.firstName = firstName
                if (stale) existing.lastSeenAt = Instant.now()
                botUserRepository.save(existing)
            }
        }
        linkKnownUser(telegramId, u)
    }

    /** Все известные боту id — для рассылок. */
    fun allTelegramIds(): List<Long> = botUserRepository.findAllTelegramIds()

    /**
     * Известный юзер с таким username восстановлен из FLAT без id — юзер вернулся, привязываем id.
     * С этого момента ему можно писать, а проверка «уже получал проходку» работает по id, а не по нику.
     */
    private fun linkKnownUser(telegramId: Long, username: String?) {
        if (username == null) return
        val known = knownUserRepository.findByUsername(username) ?: return
        if (known.telegramId == telegramId) return
        known.telegramId = telegramId
        knownUserRepository.save(known)
        log.info("Привязал telegram_id $telegramId к known_users.username=$username")
    }

    private fun normalizeUsername(raw: String?): String? {
        if (raw == null) return null
        val v = raw.trim().removePrefix("@").lowercase()
        return v.ifEmpty { null }
    }
}
