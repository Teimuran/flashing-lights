package org.example.service

import org.example.entity.EventEntity
import org.example.repository.EventRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Ивенты, на которые бот продаёт билеты: активный, список, ротация.
 */
@Service
class EventService(
    private val eventRepository: EventRepository
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Активный ивент (последний включённый) или null, если сейчас ничего нет. */
    fun activeEvent(): EventEntity? = eventRepository.findFirstByIsActiveTrueOrderByIdDesc()

    fun allEvents(): List<EventEntity> = eventRepository.findAll()

    /**
     * Новый активный ивент. Старые гасим (is_active=false): билеты и история остаются.
     */
    @Transactional
    fun createNewEvent(name: String, flatEventId: Long): EventEntity {
        eventRepository.findByIsActiveTrue().forEach { it.isActive = false }
        val event = eventRepository.save(
            EventEntity(
                name = name,
                flatEventId = flatEventId,
                flatPromocodeId = 0,
                flatListId = null
            )
        )
        log.info("Создан новый активный ивент #${event.id} «$name» (flatEventId=$flatEventId), старые деактивированы")
        return event
    }
}
