package org.example.service

import org.example.entity.EventEntity
import org.example.entity.RaffleEntryEntity
import org.example.entity.RaffleStatus
import org.example.repository.EventRepository
import org.example.repository.RaffleEntryRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Service
class RaffleService(
    private val raffleEntryRepository: RaffleEntryRepository,
    private val eventRepository: EventRepository,
    private val promoService: PromoService
) {
    private val log = LoggerFactory.getLogger(javaClass)

    data class Winner(val entry: RaffleEntryEntity, val ticketUrl: String)
    data class DrawResult(val winners: List<Winner>, val losers: List<RaffleEntryEntity>)

    fun activeEventOrNull(): EventEntity? = eventRepository.findFirstByIsActiveTrueOrderByIdDesc()

    fun activeEvent(): EventEntity = activeEventOrNull()
        ?: throw IllegalStateException("Сейчас нет активной тусовки с розыгрышем!")

    fun allEvents(): List<EventEntity> = eventRepository.findAll()

    fun findEntry(eventId: Long, telegramId: Long): RaffleEntryEntity? =
        raffleEntryRepository.findByEventIdAndTelegramId(eventId, telegramId)

    fun submitEntry(
        event: EventEntity,
        telegramId: Long,
        username: String?,
        firstName: String?,
        screenshotFileId: String
    ): RaffleEntryEntity {
        if (raffleEntryRepository.existsByEventIdAndTelegramId(event.id!!, telegramId)) {
            throw IllegalStateException("Ты уже участвуешь в розыгрыше 👌")
        }
        return raffleEntryRepository.save(
            RaffleEntryEntity(
                event = event,
                telegramId = telegramId,
                username = username,
                firstName = firstName,
                screenshotFileId = screenshotFileId
            )
        )
    }

    @Transactional
    fun review(entryId: Long, adminId: Long, approve: Boolean): RaffleEntryEntity {
        val entry = raffleEntryRepository.findById(entryId).orElseThrow {
            IllegalStateException("Заявка #$entryId не найдена")
        }
        entry.status = if (approve) RaffleStatus.APPROVED else RaffleStatus.REJECTED
        entry.reviewedBy = adminId
        entry.reviewedAt = Instant.now()
        val saved = raffleEntryRepository.save(entry)
        log.info("Заявка #$entryId -> ${saved.status} (админ $adminId)")
        return saved
    }

    @Transactional
    fun createNewEvent(name: String, flatEventId: Long, flatPromocodeId: Long, flatListId: Long): EventEntity {
        eventRepository.findByIsActiveTrue().forEach { it.isActive = false }
        val event = eventRepository.save(
            EventEntity(
                name = name,
                flatEventId = flatEventId,
                flatPromocodeId = flatPromocodeId,
                flatListId = flatListId
            )
        )
        log.info("Создан новый активный ивент #${event.id} «$name», старые деактивированы")
        return event
    }

    /**
     * Роллит [count] победителей среди одобренных заявок ивента и выдаёт им билеты.
     * Уже выигравшие повторно не участвуют.
     */
    fun draw(event: EventEntity, count: Int): DrawResult {
        val approved = raffleEntryRepository.findByEventIdAndStatus(event.id!!, RaffleStatus.APPROVED)
            .filter { !it.isWinner }

        if (approved.isEmpty()) return DrawResult(emptyList(), emptyList())

        val chosen = approved.shuffled().take(count)
        val winners = chosen.map { entry ->
            val ticketUrl = promoService.issueTicket(
                event = event,
                telegramId = entry.telegramId,
                username = entry.username,
                firstName = entry.firstName ?: "Гость",
                phone = null,
                source = "RAFFLE"
            )
            entry.isWinner = true
            raffleEntryRepository.save(entry)
            log.info("Победитель розыгрыша ивента #${event.id}: ${entry.telegramId} -> $ticketUrl")
            Winner(entry, ticketUrl)
        }
        val losers = approved.filter { !it.isWinner }
        return DrawResult(winners, losers)
    }
}
