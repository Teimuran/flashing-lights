package org.example.service

import org.example.client.FlatPromoClient
import org.example.dto.request.CreateInviteItem
import org.example.dto.request.CreateInviteRequest
import org.example.entity.EventEntity
import org.example.entity.PromoClaimEntity
import org.example.repository.EventRepository
import org.example.repository.PromoClaimRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class PromoService(
    private val flatClient: FlatPromoClient,
    private val claimRepository: PromoClaimRepository,
    private val eventRepository: EventRepository,
    private val eventStateService: EventStateService,
    private val knownUserService: KnownUserService
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun activeEvent(): EventEntity =
        eventRepository.findFirstByIsActiveTrueOrderByIdDesc()
            ?: throw IllegalStateException("Сейчас нет активных вечеринок с акциями!")

    /**
     * Получал ли юзер когда-нибудь бесплатную проходку (на любой ивент).
     * Матчим по telegram_id ИЛИ username ИЛИ телефону — чтобы восстановленные из FLAT
     * (у которых нет числового tg-id) тоже шли в розыгрыш, а не получали вторую фришку.
     */
    fun hasEverClaimed(telegramId: Long, username: String? = null, phone: String? = null): Boolean {
        if (claimRepository.existsByTelegramId(telegramId)) return true

        val u = username?.trim()?.removePrefix("@")?.lowercase()?.takeIf { it.isNotEmpty() }
        if (u != null && claimRepository.existsByUsernameIgnoreCase(u)) return true

        val p = phone?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
        if (p != null && claimRepository.existsByPhone(p)) return true

        return knownUserService.isKnown(telegramId, u, p)
    }

    /** Все telegram_id, кому бот что-либо выдавал (для служебных рассылок). */
    fun allTelegramIds(): List<Long> = claimRepository.findAll().map { it.telegramId }.distinct()

    /**
     * Бесплатный билет для новичка (первый раз в боте) на активный ивент.
     */
    @Transactional
    fun claimTicketForActiveEvent(
        telegramId: Long,
        phone: String,
        username: String?,
        firstName: String
    ): Pair<String, EventEntity> {
        val event = activeEvent()

        val normalizedPhone = phone.replace(Regex("[^0-9]"), "")

        val existing = claimRepository.findByEventIdAndTelegramId(event.id!!, telegramId)
        if (existing != null) {
            log.info("Юзер $telegramId уже получал билет ${existing.promoCode}, отдаем повторно")
            return Pair(existing.promoCode, event)
        }

        if (eventStateService.isEventStarted()) {
            throw IllegalStateException(
                "Мероприятие уже началось, бесплатная выдача закрыта! ⏳\n\n" +
                        "Но ты еще можешь залететь на тусу!\n\n" +
                        "Купить билет онлайн:\n" +
                        "👉 https://flat.audio/tickets/${event.flatEventId}/widget\n\n" +
                        "Либо прямо на входе у админов. Ждем тебя! 🎫"
            )
        }

        if (claimRepository.existsByEventIdAndPhone(event.id, normalizedPhone)) {
            throw IllegalStateException("На этот номер уже был получен билет на данную тусовку!")
        }

        val ticketUrl = issueTicket(
            event = event,
            telegramId = telegramId,
            username = username,
            firstName = firstName,
            phone = normalizedPhone,
            source = "FREE"
        )
        return Pair(ticketUrl, event)
    }

    /**
     * Создаёт персональный инвайт во FLAT и сохраняет билет.
     * Используется и для новичков (FREE), и для победителей розыгрыша (RAFFLE).
     */
    @Transactional
    fun issueTicket(
        event: EventEntity,
        telegramId: Long,
        username: String?,
        firstName: String,
        phone: String?,
        source: String
    ): String {
        log.info("Создаем персональный инвайт [$source] во FLAT для юзера $telegramId ($firstName)...")

        val title = username?.let { "@$it ($firstName)" }
            ?: phone?.let { "$firstName ($it)" }
            ?: firstName

        val response = flatClient.createInvite(
            listId = event.flatListId,
            body = CreateInviteRequest(
                items = listOf(
                    CreateInviteItem(
                        inviteLink = true,
                        multi = true,
                        multiLimit = 1,
                        qrCount = 1,
                        title = title
                    )
                )
            )
        )

        val inviteItem = response.items.firstOrNull()
            ?: throw IllegalStateException("Не удалось получить инвайт от FLAT!")

        val inviteCode = inviteItem.inviteCode ?: inviteItem.inviteId
        ?: throw IllegalStateException("FLAT не вернул код инвайта!")

        val ticketUrl = "https://flat.audio/personal/$inviteCode"

        claimRepository.save(
            PromoClaimEntity(
                event = event,
                telegramId = telegramId,
                phone = phone,
                username = username,
                promoCode = ticketUrl,
                source = source
            )
        )

        log.info("Инвайт успешно создан: $ticketUrl")
        return ticketUrl
    }
}
