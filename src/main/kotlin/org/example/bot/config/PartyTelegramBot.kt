package org.example.bot

import org.example.entity.EventEntity
import org.example.service.AdminService
import org.example.service.EventService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import org.telegram.telegrambots.bots.TelegramLongPollingBot
import org.telegram.telegrambots.meta.api.methods.send.SendMessage
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto
import org.telegram.telegrambots.meta.api.objects.InputFile
import org.telegram.telegrambots.meta.api.objects.Message
import org.telegram.telegrambots.meta.api.objects.Update
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton

/**
 * Бот продаж: на /start отдаёт афишу активного ивента и кнопку покупки билета.
 * Розыгрыша и выдачи бесплатных билетов тут нет.
 */
@Component
class PartyTelegramBot(
    @Value("\${bot.token}") botToken: String,
    @Value("\${bot.username}") private val botName: String,
    private val adminService: AdminService,
    private val eventService: EventService
) : TelegramLongPollingBot(botToken) {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun getBotUsername(): String = botName

    override fun onUpdateReceived(update: Update) {
        try {
            if (update.hasMessage()) handleMessage(update.message)
        } catch (e: Exception) {
            log.error("Ошибка обработки апдейта", e)
        }
    }

    private fun handleMessage(message: Message) {
        val from = message.from ?: return
        val chatId = message.chatId.toString()
        adminService.touch(from.id, from.userName)

        val text = message.text?.trim()
        if (text == null || !text.startsWith("/")) {
            sendTickets(chatId)
            return
        }
        handleCommand(chatId, from.id, from.userName, text)
    }

    private fun handleCommand(chatId: String, userId: Long, username: String?, text: String) {
        val command = text.substringBefore(" ").substringBefore("@").lowercase()
        val rest = text.substringAfter(" ", "").trim()

        when (command) {
            "/start" -> sendTickets(chatId)
            "/help" -> sendHelp(chatId, userId, username)
            "/addadmin" -> requireAdmin(chatId, userId, username) { adminAddAdmin(chatId, userId, rest) }
            "/admins" -> requireAdmin(chatId, userId, username) { adminList(chatId) }
            "/newevent" -> requireAdmin(chatId, userId, username) { adminNewEvent(chatId, rest) }
            "/events" -> requireAdmin(chatId, userId, username) { adminListEvents(chatId) }
            else -> sendMessage(chatId, "Неизвестная команда. Смотри /help")
        }
    }

    // ------------------------------------------------------------------
    // /start — афиша + кнопка покупки
    // ------------------------------------------------------------------

    /** Ссылка на продажу билетов ивента (виджет FLAT). */
    private fun buyTicketUrl(event: EventEntity): String =
        "https://flat.audio/tickets/${event.flatEventId}/widget"

    private fun sendTickets(chatId: String) {
        val event = eventService.activeEvent()

        val caption = if (event != null) """
            Здарова! 🔥

            Мы *Flashing Lights*. Билеты на «${event.name}» в продаже 🎟

            Жми кнопку ниже 👇
        """.trimIndent() else """
            Здарова! 🔥

            Мы *Flashing Lights*. Билеты на ближайшую тусу появятся в продаже совсем скоро 🎟
        """.trimIndent()

        val keyboard = event?.let {
            InlineKeyboardMarkup(
                listOf(listOf(InlineKeyboardButton("🎟 Купить билет").apply { url = buyTicketUrl(it) }))
            )
        }

        try {
            val poster = ClassPathResource("afisha.jpg")
            if (poster.exists()) {
                execute(
                    SendPhoto().apply {
                        this.chatId = chatId
                        this.photo = InputFile(poster.inputStream, "afisha.jpg")
                        this.caption = caption
                        this.parseMode = "Markdown"
                        if (keyboard != null) this.replyMarkup = keyboard
                    }
                )
                return
            }
        } catch (e: Exception) {
            log.warn("Не удалось отправить афишу, шлём текстом: ${e.message}")
        }

        execute(
            SendMessage(chatId, caption).apply {
                parseMode = "Markdown"
                if (keyboard != null) replyMarkup = keyboard
            }
        )
    }

    // ------------------------------------------------------------------
    // Админ-команды
    // ------------------------------------------------------------------

    private inline fun requireAdmin(chatId: String, userId: Long, username: String?, action: () -> Unit) {
        if (!adminService.isAdmin(userId, username)) {
            sendMessage(chatId, "⛔ Команда только для админов.")
            return
        }
        action()
    }

    private fun adminAddAdmin(chatId: String, adminId: Long, args: String) {
        val raw = args.substringBefore(" ").trim()
        if (raw.isEmpty()) {
            sendMessage(chatId, "Формат: /addadmin <telegram_id | @username>")
            return
        }
        val added = adminService.addAdmin(raw, adminId)
        when (added) {
            null -> sendMessage(chatId, "Не распознал. Укажи числовой id или @username: /addadmin 123456789 или /addadmin @nickname")
            true -> sendMessage(chatId, "✅ Админ $raw добавлен.")
            false -> sendMessage(chatId, "«$raw» уже в админах.")
        }
    }

    private fun adminList(chatId: String) {
        val entries = adminService.list()
        if (entries.isEmpty()) {
            sendMessage(chatId, "Админов нет.")
            return
        }
        sendMessage(chatId, "👑 Админы (${entries.size}):\n" + entries.joinToString("\n"))
    }

    private fun adminListEvents(chatId: String) {
        val events = eventService.allEvents()
        if (events.isEmpty()) {
            sendMessage(chatId, "Ивентов нет. Добавь: /newevent <flat_event_id> <название>")
            return
        }
        val text = events.joinToString("\n") { e ->
            "#${e.id} «${e.name}» active=${e.isActive} flatEventId=${e.flatEventId}"
        }
        sendMessage(chatId, text)
    }

    private fun adminNewEvent(chatId: String, args: String) {
        val parts = args.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.size < 2) {
            sendMessage(
                chatId,
                "Формат: /newevent <flat_event_id> <название>\n" +
                        "Старые ивенты при этом выключаются (is_active=false), их история сохраняется."
            )
            return
        }
        val flatEventId = parts[0].toLongOrNull()
        val name = parts.drop(1).joinToString(" ").trim()

        if (flatEventId == null || name.isEmpty()) {
            sendMessage(chatId, "Проверь параметры: /newevent <flat_event_id> <название>")
            return
        }

        val event = eventService.createNewEvent(name, flatEventId)
        sendMessage(
            chatId,
            "✅ Новый активный ивент: «${event.name}» (id=${event.id}).\n" +
                    "Кнопка покупки будет вести на ${buyTicketUrl(event)}\n" +
                    "Старые ивенты деактивированы."
        )
    }

    private fun sendHelp(chatId: String, userId: Long, username: String?) {
        val text = buildString {
            appendLine("/start — афиша и билеты")
            if (adminService.isAdmin(userId, username)) {
                appendLine()
                appendLine("👑 Админ-команды:")
                appendLine("/addadmin <telegram_id | @username> — добавить админа")
                appendLine("/admins — список админов")
                appendLine("/newevent <flat_event_id> <название> — новый ивент")
                appendLine("/events — список ивентов")
            }
        }
        sendMessage(chatId, text)
    }

    private fun sendMessage(chatId: String, text: String) {
        execute(SendMessage(chatId, text))
    }
}
