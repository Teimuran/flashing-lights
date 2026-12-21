package org.example.bot

import org.example.entity.EventEntity
import org.example.entity.RaffleEntryEntity
import org.example.entity.RaffleStatus
import org.example.service.AdminService
import org.example.service.PromoService
import org.example.service.RaffleService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import org.telegram.telegrambots.bots.TelegramLongPollingBot
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember
import org.telegram.telegrambots.meta.api.methods.send.SendMessage
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageCaption
import org.telegram.telegrambots.meta.api.objects.CallbackQuery
import org.telegram.telegrambots.meta.api.objects.InputFile
import org.telegram.telegrambots.meta.api.objects.Message
import org.telegram.telegrambots.meta.api.objects.Update
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton

@Component
class PartyTelegramBot(
    @Value("\${bot.token}") botToken: String,
    @Value("\${bot.username}") private val botName: String,
    @Value("\${bot.channels}") private val channelsRaw: String,
    @Value("\${raffle.announce-in-channel:true}") private val announceInChannel: Boolean,
    private val promoService: PromoService,
    private val adminService: AdminService,
    private val raffleService: RaffleService
) : TelegramLongPollingBot(botToken) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** Каналы, подписку на которые проверяем. Первый — основной (туда постим итоги розыгрыша). */
    private val channels: List<String> = channelsRaw
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { if (it.startsWith("@")) it else "@$it" }

    override fun getBotUsername(): String = botName

    override fun onUpdateReceived(update: Update) {
        try {
            when {
                update.hasCallbackQuery() -> handleCallback(update.callbackQuery)
                update.hasMessage() -> handleMessage(update.message)
            }
        } catch (e: Exception) {
            log.error("Ошибка обработки апдейта", e)
        }
    }

    // ------------------------------------------------------------------
    // Входящие сообщения
    // ------------------------------------------------------------------

    private fun handleMessage(message: Message) {
        val from = message.from ?: return
        val chatId = message.chatId.toString()
        val userId = from.id
        adminService.touch(userId, from.userName)

        if (message.hasText()) {
            val text = message.text.trim()
            if (text.startsWith("/")) {
                handleCommand(chatId, userId, from.userName, text)
            } else {
                sendMessage(chatId, "Отправь /start, чтобы начать 👋")
            }
            return
        }

        if (message.hasContact()) {
            // Кнопка запроса контакта убрана из приветствия: контакт больше ничего не выдаёт.
            log.info("Контакт от $userId проигнорирован (выдача фри-билетов отключена)")
            handleStart(chatId, userId)
            return
        }

        if (message.hasPhoto()) {
            handleRaffleScreenshot(chatId, userId, from.userName, from.firstName, message)
            return
        }
    }

    private fun handleCommand(chatId: String, userId: Long, username: String?, text: String) {
        val command = text.substringBefore(" ").substringBefore("@").lowercase()
        val rest = text.substringAfter(" ", "").trim()

        when (command) {
            "/start" -> handleStart(chatId, userId)
            "/help" -> sendHelp(chatId, userId, username)
            "/join" -> startRaffleJoin(chatId, userId)
            "/addadmin" -> requireAdmin(chatId, userId, username) { adminAddAdmin(chatId, userId, rest) }
            "/admins" -> requireAdmin(chatId, userId, username) { adminList(chatId) }
            "/newevent" -> requireAdmin(chatId, userId, username) { adminNewEvent(chatId, rest) }
            "/events" -> requireAdmin(chatId, userId, username) { adminListEvents(chatId) }
            "/draw" -> requireAdmin(chatId, userId, username) { adminDraw(chatId, rest) }
            "/members" -> requireAdmin(chatId, userId, username) { adminMembers(chatId) }
            "/remove" -> requireAdmin(chatId, userId, username) { adminRemove(chatId, rest) }
            else -> sendMessage(chatId, "Неизвестная команда. Смотри /help")
        }
    }

    /** /start: все идут в розыгрыш — выдача фри-билетов отключена. */
    private fun handleStart(chatId: String, userId: Long) {
        val event = raffleService.activeEventOrNull()
        if (event == null) {
            sendMessage(chatId, "Сейчас активных тусовок нет, заглядывай позже 🙌")
            return
        }

        val existing = raffleService.findEntry(event.id!!, userId)
        // терминальные статусы показываем как есть; после отказа даём участвовать заново
        if (existing != null && existing.status != RaffleStatus.REJECTED) {
            sendRaffleStatus(chatId, existing)
            return
        }

        sendWelcomeWithPoster(chatId)
    }

    // ------------------------------------------------------------------
    // Розыгрыш
    // ------------------------------------------------------------------

    private fun startRaffleJoin(chatId: String, userId: Long) {
        val event = raffleService.activeEventOrNull()
        if (event == null) {
            sendMessage(chatId, "Сейчас нет активного розыгрыша 🤷")
            return
        }

        val existing = raffleService.findEntry(event.id!!, userId)
        // отклонённую заявку можно подать заново; остальные статусы просто показываем
        if (existing != null && existing.status != RaffleStatus.REJECTED) {
            sendRaffleStatus(chatId, existing)
            return
        }

        val missingChannels = missingSubscriptions(userId)
        if (missingChannels.isNotEmpty()) {
            sendSubscribeRequired(chatId, missingChannels)
            return
        }

        sendRaffleInvite(chatId, event)
    }

    private fun handleRaffleScreenshot(
        chatId: String,
        userId: Long,
        username: String?,
        firstName: String?,
        message: Message
    ) {
        val event = raffleService.activeEventOrNull()
        if (event == null) {
            sendMessage(chatId, "Сейчас нет активного розыгрыша 🤷")
            return
        }

        val missingChannels = missingSubscriptions(userId)
        if (missingChannels.isNotEmpty()) {
            sendSubscribeRequired(chatId, missingChannels)
            return
        }

        val fileId = message.photo.lastOrNull()?.fileId
        if (fileId == null) {
            sendMessage(chatId, "Не смог прочитать картинку, попробуй ещё раз.")
            return
        }

        val entry = try {
            raffleService.submitEntry(event, userId, username, firstName, fileId)
        } catch (e: IllegalStateException) {
            sendMessage(chatId, "⚠️ ${e.message}")
            return
        }

        sendMessage(chatId, "✅ Скрин отправлен на проверку! Как только админ одобрит — ты в списке участников розыгрыша.")
        notifyAdminsAboutEntry(entry, event)
    }

    private fun notifyAdminsAboutEntry(entry: RaffleEntryEntity, event: EventEntity) {
        val caption = buildString {
            appendLine("🎟 Новая заявка на розыгрыш #${entry.id}")
            appendLine("Событие: «${event.name}»")
            appendLine("👤 ${entry.firstName ?: "Гость"}${entry.username?.let { " (@$it)" } ?: ""}")
            append("🆔 ${entry.telegramId}")
        }

        val keyboard = InlineKeyboardMarkup(
            listOf(
                listOf(
                    InlineKeyboardButton("✅ Принять").apply { callbackData = "${CB_PREFIX}approve:${entry.id}" },
                    InlineKeyboardButton("❌ Отклонить").apply { callbackData = "${CB_PREFIX}reject:${entry.id}" }
                )
            )
        )

        val admins = adminService.listIds()
        if (admins.isEmpty()) {
            log.warn("Админов нет — заявка #${entry.id} никому не отправлена")
        }
        admins.forEach { adminId ->
            try {
                execute(
                    SendPhoto().apply {
                        this.chatId = adminId.toString()
                        this.photo = InputFile(entry.screenshotFileId)
                        this.caption = caption
                        this.replyMarkup = keyboard
                    }
                )
            } catch (e: Exception) {
                log.error("Не смог отправить заявку #${entry.id} админу $adminId: ${e.message}")
            }
        }
    }

    private fun handleCallback(cb: CallbackQuery) {
        val data = cb.data ?: return
        val userId = cb.from.id
        adminService.touch(userId, cb.from.userName)

        when {
            data == CB_JOIN -> {
                answerCallback(cb.id, null)
                startRaffleJoin(cb.from.id.toString(), userId)
            }

            data.startsWith(CB_PREFIX) -> {
                if (!adminService.isAdmin(userId, cb.from.userName)) {
                    answerCallback(cb.id, "⛔ Нет доступа")
                    return
                }
                val approve = data.startsWith("${CB_PREFIX}approve:")
                val entryId = data.substringAfterLast(":").toLongOrNull()
                if (entryId == null) {
                    answerCallback(cb.id, "Некорректная заявка")
                    return
                }
                reviewEntry(cb, entryId, userId, approve)
            }

            else -> answerCallback(cb.id, null)
        }
    }

    private fun reviewEntry(cb: CallbackQuery, entryId: Long, adminId: Long, approve: Boolean) {
        val entry = try {
            raffleService.review(entryId, adminId, approve)
        } catch (e: Exception) {
            answerCallback(cb.id, "Заявка не найдена")
            return
        }

        answerCallback(cb.id, if (approve) "Принято ✅" else "Отклонено ❌")

        val msg = cb.message as? Message
        if (msg != null) {
            val base = msg.caption ?: "Заявка #$entryId"
            val verdict = if (approve) "✅ ПРИНЯТА в участники" else "❌ ОТКЛОНЕНА"
            try {
                execute(
                    EditMessageCaption().apply {
                        this.chatId = msg.chatId.toString()
                        this.messageId = msg.messageId
                        this.caption = "$base\n\n$verdict (админ $adminId)"
                        this.replyMarkup = InlineKeyboardMarkup(emptyList())
                    }
                )
            } catch (e: Exception) {
                log.warn("Не смог обновить сообщение заявки #$entryId: ${e.message}")
            }
        }

        val userText = if (approve) {
            "🎉 Твоя заявка одобрена! Ты в списке участников розыгрыша. Победителей объявим перед тусовкой — держим кулачки!"
        } else {
            "😔 К сожалению, заявка отклонена. Отправь скриншот снова — жми /join."
        }
        try {
            sendMessage(entry.telegramId.toString(), userText)
        } catch (e: Exception) {
            log.warn("Не смог уведомить юзера ${entry.telegramId}: ${e.message}")
        }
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
        val events = raffleService.allEvents()
        if (events.isEmpty()) {
            sendMessage(chatId, "Ивентов нет. Добавь: /newevent <flat_event_id> <flat_promocode_id> <flat_list_id> <название>")
            return
        }
        val text = events.joinToString("\n") { e ->
            "#${e.id} «${e.name}» active=${e.isActive} flatEventId=${e.flatEventId} flatListId=${e.flatListId}"
        }
        sendMessage(chatId, text)
    }

    private fun adminNewEvent(chatId: String, args: String) {
        val parts = args.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.size < 4) {
            sendMessage(
                chatId,
                "Формат: /newevent <flat_event_id> <flat_promocode_id> <flat_list_id> <название>\n" +
                        "Старые ивенты при этом выключаются (is_active=false), их билеты и история сохраняются."
            )
            return
        }
        val flatEventId = parts[0].toLongOrNull()
        val flatPromocodeId = parts[1].toLongOrNull()
        val flatListId = parts[2].toLongOrNull()
        val name = parts.drop(3).joinToString(" ").trim()

        if (flatEventId == null || flatPromocodeId == null || flatListId == null || name.isEmpty()) {
            sendMessage(chatId, "Проверь числа в параметрах: /newevent <flat_event_id> <flat_promocode_id> <flat_list_id> <название>")
            return
        }

        val event = raffleService.createNewEvent(name, flatEventId, flatPromocodeId, flatListId)
        sendMessage(chatId, "✅ Новый активный ивент: «${event.name}» (id=${event.id}).\nСтарые ивенты деактивированы.")
    }

    private fun adminDraw(chatId: String, args: String) {
        val count = args.substringBefore(" ").trim().toIntOrNull() ?: DEFAULT_WINNERS
        if (count <= 0) {
            sendMessage(chatId, "Укажи положительное число: /draw 5")
            return
        }

        val event = raffleService.activeEventOrNull()
        if (event == null) {
            sendMessage(chatId, "Нет активного ивента 🤷")
            return
        }

        val result = raffleService.draw(event, count)
        if (result.winners.isEmpty()) {
            sendMessage(chatId, "Одобренных заявок нет — роллить нечего.")
            return
        }

        result.winners.forEach { winner ->
            sendTicketToUser(winner.entry.telegramId, event.name, winner.ticketUrl)
        }
        result.losers.forEach { loser ->
            try {
                sendMessage(loser.telegramId.toString(), "😔 В этот раз не повезло — но ты был в списке! Следи за новыми розыгрышами 🔥")
            } catch (e: Exception) {
                log.warn("Не смог уведомить проигравшего ${loser.telegramId}: ${e.message}")
            }
        }

        sendMessage(chatId, "🎲 Готово! Победителей: ${result.winners.size}, проигравших: ${result.losers.size}.")

        if (announceInChannel) {
            announceWinnersInChannel(event, result.winners)
        }
    }

    /** /members: список заявок активного ивента (для чистки — тут видно telegram_id). */
    private fun adminMembers(chatId: String) {
        val event = raffleService.activeEventOrNull()
        if (event == null) {
            sendMessage(chatId, "Нет активного ивента 🤷")
            return
        }

        val entries = raffleService.listEntries(event.id!!)
        if (entries.isEmpty()) {
            sendMessage(chatId, "Заявок на «${event.name}» пока нет.")
            return
        }

        val text = buildString {
            appendLine("👥 «${event.name}» — заявок: ${entries.size}")
            appendLine(
                "⏳ ${entries.count { it.status == RaffleStatus.PENDING }}, " +
                        "✅ ${entries.count { it.status == RaffleStatus.APPROVED }}, " +
                        "❌ ${entries.count { it.status == RaffleStatus.REJECTED }}, " +
                        "🎟 победителей: ${entries.count { it.isWinner }}"
            )
            appendLine()
            entries.forEach { e ->
                val mark = when (e.status) {
                    RaffleStatus.APPROVED -> "✅"
                    RaffleStatus.REJECTED -> "❌"
                    RaffleStatus.PENDING -> "⏳"
                }
                val nick = e.username?.let { " @$it" } ?: ""
                val name = e.firstName?.trim()?.takeIf { it.isNotEmpty() }?.let { " $it" } ?: ""
                appendLine("$mark ${e.telegramId}$nick$name${if (e.isWinner) " 🎟" else ""}")
            }
            appendLine()
            append("\nЧистка: /remove <telegram_id | @username>")
        }
        text.chunked(3800).forEach { sendMessage(chatId, it) }
    }

    /** /remove <telegram_id|@username>: удаляет заявку из активного ивента. */
    private fun adminRemove(chatId: String, args: String) {
        val arg = args.substringBefore(" ").trim()
        if (arg.isEmpty()) {
            sendMessage(chatId, "Формат: /remove <telegram_id | @username>")
            return
        }

        val event = raffleService.activeEventOrNull()
        if (event == null) {
            sendMessage(chatId, "Нет активного ивента 🤷")
            return
        }

        val removed = if (arg.startsWith("@")) {
            raffleService.removeEntryByUsername(event.id!!, arg)
        } else {
            val telegramId = arg.toLongOrNull()
            if (telegramId == null) {
                sendMessage(chatId, "Не распознал «$arg». Укажи telegram_id (число) или @username.")
                return
            }
            raffleService.removeEntry(event.id!!, telegramId)
        }

        if (removed) {
            sendMessage(chatId, "🗑 Удалил заявку $arg из «${event.name}». Юзер сможет подать заново.")
        } else {
            sendMessage(chatId, "Заявки $arg в «${event.name}» нет.")
        }
    }

    private fun sendTicketToUser(telegramId: Long, eventName: String, ticketUrl: String) {
        val text = "🎉 Поздравляем! Ты выиграл бесплатный билет на «$eventName»!\n\nЖми кнопку ниже — там твой билет с QR-кодом."
        val button = InlineKeyboardButton("🎟 Открыть мой билет").apply { url = ticketUrl }
        try {
            execute(
                SendMessage(telegramId.toString(), text).apply {
                    replyMarkup = InlineKeyboardMarkup(listOf(listOf(button)))
                }
            )
        } catch (e: Exception) {
            log.warn("Не смог отправить билет юзеру $telegramId: ${e.message}")
        }
    }

    private fun announceWinnersInChannel(event: EventEntity, winners: List<RaffleService.Winner>) {
        val list = winners.mapIndexed { i, w ->
            val who = w.entry.username?.let { "@$it" } ?: (w.entry.firstName ?: "гость")
            "${i + 1}. $who"
        }.joinToString("\n")

        val text = "🎉 Розыгрыш на «${event.name}» завершён!\n\nБесплатные проходки получают:\n$list\n\nПоздравляем! 🔥"
        try {
            execute(SendMessage(announceChannel(), text))
        } catch (e: Exception) {
            log.warn("Не смог запостить в канал: ${e.message}")
        }
    }

    private fun sendHelp(chatId: String, userId: Long, username: String?) {
        val text = buildString {
            appendLine("/start — главное меню")
            appendLine("/join — участвовать в розыгрыше")
            if (adminService.isAdmin(userId, username)) {
                appendLine()
                appendLine("👑 Админ-команды:")
                appendLine("/addadmin <telegram_id | @username> — добавить админа")
                appendLine("/admins — список админов")
                appendLine("/newevent <flat_event_id> <flat_promocode_id> <flat_list_id> <название> — новый ивент")
                appendLine("/events — список ивентов")
                appendLine("/draw [N] — разыграть N билетов (по умолчанию $DEFAULT_WINNERS)")
                appendLine("/members — заявки активного ивента (с telegram_id)")
                appendLine("/remove <telegram_id | @username> — удалить заявку")
            }
        }
        sendMessage(chatId, text)
    }

    // ------------------------------------------------------------------
    // Тексты и утилиты
    // ------------------------------------------------------------------

    private fun isSubscribed(userId: Long, channel: String): Boolean {
        return try {
            val member = execute(GetChatMember(channel, userId))
            member.status in listOf("member", "creator", "administrator")
        } catch (e: Exception) {
            log.error("Не смог проверить подписку юзера $userId на канал $channel: ${e.message}")
            true // fail-open, как раньше
        }
    }

    /** Каналы из [channels], на которые юзер НЕ подписан. */
    private fun missingSubscriptions(userId: Long): List<String> =
        channels.filter { !isSubscribed(userId, it) }

    private fun announceChannel(): String = channels.first()

    private fun sendWelcomeWithPoster(chatId: String) {
        val caption = """
            Здарова! 🔥

            Мы *Flashing Lights* — разыгрываем бесплатную проходку на тусу 🎁

            📌 Как участвовать:
            1. Быть подписанным на наши каналы
            2. Нажать кнопку ниже
            3. Сделать репост афиши и прислать нам скрин на проверку
        """.trimIndent()

        val button = InlineKeyboardButton("🎁 Участвовать в розыгрыше").apply { callbackData = CB_JOIN }
        val keyboard = InlineKeyboardMarkup(listOf(listOf(button)))

        try {
            val posterResource = ClassPathResource("afisha.jpg")
            if (posterResource.exists()) {
                val sendPhoto = SendPhoto().apply {
                    this.chatId = chatId
                    this.photo = InputFile(posterResource.inputStream, "afisha.jpg")
                    this.caption = caption
                    this.parseMode = "Markdown"
                    this.replyMarkup = keyboard
                }
                execute(sendPhoto)
                return
            }
        } catch (e: Exception) {
            log.warn("Не удалось отправить картинку афиши, отправляем обычный текст: ${e.message}")
        }

        execute(SendMessage(chatId, caption).apply {
            parseMode = "Markdown"
            replyMarkup = keyboard
        })
    }

    /** Инструкция по участию: показывается после проверки подписки. */
    private fun sendRaffleInvite(chatId: String, event: EventEntity) {
        val text = """
            Погнали! Участвуем в розыгрыше «${event.name}» 🎁

            📌 Что нужно сделать:
            1. Сделать репост афиши в [ТГК](https://t.me/flashinglightskrsk/169) / сторис ТГ / [сторис Инсты](https://www.instagram.com/p/DhDaJoHo7mT/?hvrq=MmZxbWZ5dDdoamNk)
            2. Прислать нам сюда скрин подтверждения 📸

            Просто отправь фото в этот чат.
        """.trimIndent()

        try {
            val poster = ClassPathResource("raffle.jpg")
            if (poster.exists()) {
                execute(
                    SendPhoto().apply {
                        this.chatId = chatId
                        this.photo = InputFile(poster.inputStream, "raffle.jpg")
                        this.caption = text
                        this.parseMode = "Markdown"
                    }
                )
                return
            }
        } catch (e: Exception) {
            log.warn("Не удалось отправить постер розыгрыша, шлём текстом: ${e.message}")
        }

        execute(SendMessage(chatId, text).apply { parseMode = "Markdown" })
    }

    private fun sendRaffleStatus(chatId: String, entry: RaffleEntryEntity) {
        val text = when (entry.status) {
            RaffleStatus.PENDING -> "⏳ Твоя заявка на розыгрыш ещё на проверке. Немного терпения!"
            RaffleStatus.APPROVED ->
                if (entry.isWinner)
                    "🎉 Поздравляем, ты в списке победителей! Билет уже отправлен выше."
                else
                    "✅ Ты в списке участников розыгрыша. Победителей объявим перед тусовкой!"
            RaffleStatus.REJECTED -> "😔 Твоя заявка была отклонена. Отправь скриншот снова — жми /join 📸"
        }
        sendMessage(chatId, text)
    }

    private fun sendSubscribeRequired(chatId: String, missing: List<String>) {
        val text = """
            ⚠️ Ты ещё не подписан на наши каналы!

            Бесплатный вход доступен только подписчикам нашего комьюнити.

            1. Подпишись на каналы по кнопкам ниже 👇
            2. После этого снова нажми кнопку ещё раз!
        """.trimIndent()

        val rows = missing.map { ch ->
            listOf(
                InlineKeyboardButton("📢 Подписаться на $ch").apply {
                    url = "https://t.me/${ch.removePrefix("@")}"
                }
            )
        }

        execute(SendMessage(chatId, text).apply {
            replyMarkup = InlineKeyboardMarkup(rows)
        })
    }

    private fun sendSuccess(chatId: String, ticketUrl: String, eventName: String) {
        val text = """
            🎉 *Поздравляем! Твой бесплатный билет готов!*
            
            Тусовка: *«$eventName»*
            
            👇 Нажми на кнопку ниже, чтобы открыть свой **электронный билет с QR-кодом**.
            
            ⚠️ Сохрани ссылку или сделай скриншот — на входе охрана отсканирует этот QR-код для прохода!
        """.trimIndent()

        val linkButton = InlineKeyboardButton("🎟 Открыть мой билет (QR-код)").apply {
            url = ticketUrl
        }
        val inlineMarkup = InlineKeyboardMarkup(listOf(listOf(linkButton)))

        execute(SendMessage(chatId, text).apply {
            parseMode = "Markdown"
            replyMarkup = inlineMarkup
        })
    }

    private fun answerCallback(callbackId: String, text: String?) {
        try {
            execute(AnswerCallbackQuery(callbackId).apply {
                this.text = text
                this.showAlert = false
            })
        } catch (e: Exception) {
            log.warn("answerCallbackQuery failed: ${e.message}")
        }
    }

    private fun sendMessage(chatId: String, text: String) {
        execute(SendMessage(chatId, text))
    }

    companion object {
        private const val CB_JOIN = "join_raffle"
        private const val CB_PREFIX = "raffle:"
        private const val DEFAULT_WINNERS = 5
    }
}
