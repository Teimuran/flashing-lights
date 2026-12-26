package org.example.bot

import org.example.entity.EventEntity
import org.example.entity.RaffleEntryEntity
import org.example.entity.RaffleStatus
import org.example.service.AdminService
import org.example.service.AppSettingService
import org.example.service.BotUserService
import org.example.service.KnownUserService
import org.example.service.PromoService
import org.example.service.RaffleService
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import org.telegram.telegrambots.bots.TelegramLongPollingBot
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember
import org.telegram.telegrambots.meta.api.methods.send.SendMessage
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto
import org.telegram.telegrambots.meta.api.methods.send.SendVideo
import org.telegram.telegrambots.meta.api.methods.send.SendVideoNote
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageCaption
import org.telegram.telegrambots.meta.api.objects.CallbackQuery
import org.telegram.telegrambots.meta.api.objects.InputFile
import org.telegram.telegrambots.meta.api.objects.Message
import org.telegram.telegrambots.meta.api.objects.Update
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboardRemove
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@Component
class PartyTelegramBot(
    @Value("\${bot.token}") botToken: String,
    @Value("\${bot.username}") private val botName: String,
    @Value("\${bot.channels}") private val channelsRaw: String,
    @Value("\${raffle.announce-in-channel:false}") private val announceInChannel: Boolean,
    @Value("\${raffle.ticket-delay-ms:3000}") private val ticketDelayMs: Long,
    @Value("\${app.broadcast.video-path:/data/promo.mp4}") private val broadcastVideoPath: String,
    private val promoService: PromoService,
    private val adminService: AdminService,
    private val raffleService: RaffleService,
    private val knownUserService: KnownUserService,
    private val botUserService: BotUserService,
    private val appSettingService: AppSettingService
) : TelegramLongPollingBot(botToken) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** Рассылка билетов идёт отдельным потоком, чтобы пауза не блокировала обработку апдейтов. */
    private val ticketSender: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ticket-sender").apply { isDaemon = true }
    }

    /** Массовая рассылка /broadcast — своим потоком, чтобы не тормозить билеты и апдейты. */
    private val broadcastSender: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "broadcast-sender").apply { isDaemon = true }
    }

    @PreDestroy
    fun shutdownSenders() {
        ticketSender.shutdownNow()
        broadcastSender.shutdownNow()
    }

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
        botUserService.touch(userId, from.userName, from.firstName)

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

        if (message.hasVideoNote()) {
            handleVideoNote(message)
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
            "/clearkb" -> requireAdmin(chatId, userId, username) { adminClearKeyboard(chatId) }
            "/broadcast", "/rassylka" -> requireAdmin(chatId, userId, username) { adminBroadcast(chatId, rest) }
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

        // Розыгрыш уже сыгран — всем один и тот же текст про билеты, личные статусы не шлём.
        if (raffleService.isDrawDone(event.id!!)) {
            sendWelcomeWithPoster(chatId, event)
            return
        }

        val existing = raffleService.findEntry(event.id, userId)
        // терминальные статусы показываем как есть; после отказа даём участвовать заново
        if (existing != null && existing.status != RaffleStatus.REJECTED) {
            sendRaffleStatus(chatId, existing)
            return
        }

        sendWelcomeWithPoster(chatId, event)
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

        // розыгрыш уже прошёл — всем одно и то же: билеты в продаже
        if (raffleService.isDrawDone(event.id!!)) {
            sendBuyTicket(chatId, event)
            return
        }

        val existing = raffleService.findEntry(event.id, userId)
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
        botUserService.touch(userId, cb.from.userName, cb.from.firstName)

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

            data == CB_BC_GO || data == CB_BC_GO_CIRCLE || data == CB_BC_CANCEL -> {
                if (!adminService.isAdmin(userId, cb.from.userName)) {
                    answerCallback(cb.id, "⛔ Нет доступа")
                    return
                }
                answerCallback(cb.id, if (data == CB_BC_CANCEL) "Ок, отменил" else "Запускаю 📣")
                when (data) {
                    CB_BC_GO -> runBroadcast(cb.from.id.toString(), cb.from.id)
                    CB_BC_GO_CIRCLE -> runCircleBroadcast(cb.from.id.toString(), cb.from.id)
                }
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

    /** /draw: роллит победителей, список уходит админу; билеты летят юзерам с задержкой. */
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

        // Итоги — только админу, в канал ничего не постим.
        val list = result.winners.joinToString("\n") { w ->
            val nick = w.entry.username?.trim()?.takeIf { it.isNotEmpty() }?.let { "@$it" } ?: "без @"
            val name = w.entry.firstName?.trim()?.takeIf { it.isNotEmpty() } ?: ""
            "• $nick $name".trimEnd()
        }
        sendMessage(
            chatId,
            "🎲 Разыграно билетов: ${result.winners.size}\n\n$list\n\n" +
                    "Билеты уходят победителям с задержкой ${ticketDelayMs / 1000} с."
        )

        // Билеты и уведомления — в фоне, чтобы пауза не тормозила бота.
        ticketSender.execute {
            result.winners.forEachIndexed { index, winner ->
                if (index > 0) sleepQuietly(ticketDelayMs)
                sendTicketToUser(winner.entry.telegramId, event.name, winner.ticketUrl)
            }
            result.losers.forEach { loser ->
                try {
                    sendMessage(
                        loser.telegramId.toString(),
                        "😔 В этот раз не повезло — но ты был в списке! Следи за новыми розыгрышами 🔥\n\n" +
                                "Хочешь быть на тусовке — билеты в продаже 👉 ${buyTicketUrl(event)}"
                    )
                } catch (e: Exception) {
                    log.warn("Не смог уведомить проигравшего ${loser.telegramId}: ${e.message}")
                }
            }
            log.info("Розыгрыш ивента #${event.id} завершён: победителей ${result.winners.size}, уведомления разосланы")
        }

        if (announceInChannel) {
            announceWinnersInChannel(event, result.winners)
        }
    }

    /**
     * /clearkb: разослать всем известным юзерам ReplyKeyboardRemove — снести reply-клавиатуру
     * «Забрать бесплатный билет», которая осталась у тех, кто получал старое приветствие.
     */
    private fun adminClearKeyboard(chatId: String) {
        val ids = (raffleService.allTelegramIds() + promoService.allTelegramIds()).distinct()
        if (ids.isEmpty()) {
            sendMessage(chatId, "Некому чистить — известных юзеров нет.")
            return
        }
        sendMessage(chatId, "🧹 Чищу клавиатуру у ${ids.size} юзеров, пара секунд...")
        ticketSender.execute {
            var ok = 0
            ids.forEach { id ->
                try {
                    execute(
                        SendMessage(
                            id.toString(),
                            "Обновил меню: старая кнопка «Забрать бесплатный билет» больше не нужна 👋\n\nБилеты и розыгрыш — по команде /start"
                        ).apply { replyMarkup = ReplyKeyboardRemove(true) }
                    )
                    ok++
                } catch (e: Exception) {
                    log.warn("Не смог убрать клавиатуру у $id: ${e.message}")
                }
                sleepQuietly(70)
            }
            sendMessage(chatId, "✅ Готово: клавиатуру убрал у $ok из ${ids.size}.")
        }
    }

    /**
     * Админ прислал кружок (видеосообщение) — запоминаем file_id, чтобы /broadcast circle
     * мог разослать его дальше по id, без повторной загрузки файла.
     */
    private fun handleVideoNote(message: Message) {
        val from = message.from ?: return
        val chatId = message.chatId.toString()
        if (!adminService.isAdmin(from.id, from.userName)) {
            log.info("Кружок от ${from.id} проигнорирован (не админ)")
            return
        }

        val note = message.videoNote
        val fileId = note?.fileId
        if (fileId == null) {
            sendMessage(chatId, "Кружок пришёл без file_id, попробуй прислать ещё раз.")
            return
        }

        appSettingService.set(AppSettingService.CIRCLE_FILE_ID, fileId)
        sendMessage(
            chatId,
            "🎥 Кружок сохранён (длительность ${note.duration ?: "?"} с, ${note.length ?: "?"} px).\n\n" +
                    "file_id:\n$fileId\n\n" +
                    "Рассылка кружком: /broadcast circle (превью — /broadcast circle test)"
        )
    }

    // ------------------------------------------------------------------
    // Рассылка «видео + текст + кнопка»
    // ------------------------------------------------------------------

    /**
     * /broadcast — рассылка видео с подписью и кнопкой всем, кому бот может написать.
     * `/broadcast test` — превью только себе.
     */
    private fun adminBroadcast(chatId: String, args: String) {
        val event = raffleService.activeEventOrNull()
        val parts = args.trim().lowercase().split(" ").filter { it.isNotEmpty() }
        val circle = parts.any { it.startsWith("circle") || it.startsWith("кружок") }
        val test = parts.any { it in listOf("test", "тест", "dry") }

        if (circle) {
            val circleFileId = appSettingService.get(AppSettingService.CIRCLE_FILE_ID)
            if (circleFileId == null) {
                sendMessage(
                    chatId,
                    "Кружка пока нет: пришли боту видеосообщение (кружок) — запомню его file_id и смогу рассылать."
                )
                return
            }
            if (test) {
                sendMessage(chatId, "👀 Превью рассылки кружком — уйдёт только тебе:")
                try {
                    sendCirclePair(chatId, circleFileId, event)
                } catch (e: Exception) {
                    sendMessage(chatId, "❌ Кружок не ушёл: ${e.message}")
                }
                return
            }
            askBroadcastConfirm(chatId, "кружок", broadcastRecipients().size, CB_BC_GO_CIRCLE, event)
            return
        }

        if (test) {
            sendMessage(chatId, "👀 Превью рассылки — уйдёт только тебе:")
            try {
                sendBroadcastMessage(chatId, BROADCAST_TEXT, null, event)
            } catch (e: Exception) {
                sendMessage(
                    chatId,
                    "❌ Превью не ушло: ${e.message}\n\nВидео ищу в $broadcastVideoPath, иначе в src/main/resources/promo.mp4"
                )
            }
            return
        }

        askBroadcastConfirm(chatId, "видео", broadcastRecipients().size, CB_BC_GO, event)
    }

    /** Подтверждение рассылки: что уйдёт, скольким и куда ведёт кнопка. */
    private fun askBroadcastConfirm(
        chatId: String,
        what: String,
        count: Int,
        goCallback: String,
        event: EventEntity?
    ) {
        if (count == 0) {
            sendMessage(chatId, "Рассылать некому: ни одного числового telegram_id не знаю.")
            return
        }
        val text = buildString {
            appendLine("📣 Рассылка ($what) уйдёт $count юзерам.")
            if (event != null) appendLine("Кнопка «Купить билет» ведёт на: ${buyTicketUrl(event)}")
            val noId = knownUserService.countWithoutTelegramId()
            if (noId > 0) {
                appendLine("⚠️ Ещё $noId известных из known_users — без числового id: Telegram не даёт написать им по @username.")
            }
            appendLine()
            append("Отправляем? Посмотреть, как выглядит: /broadcast test или /broadcast circle test")
        }
        execute(
            SendMessage(chatId, text).apply {
                replyMarkup = InlineKeyboardMarkup(
                    listOf(
                        listOf(
                            InlineKeyboardButton("✅ Отправить $count").apply { callbackData = goCallback },
                            InlineKeyboardButton("❌ Отмена").apply { callbackData = CB_BC_CANCEL }
                        )
                    )
                )
            }
        )
    }

    /**
     * Фоновая рассылка. Первый рендер уходит админу и даёт file_id — дальше Telegram отдаёт
     * то же видео по id, без 300 повторных загрузок файла.
     */
    private fun runBroadcast(chatId: String, adminId: Long) {
        val event = raffleService.activeEventOrNull()
        if (resolveBroadcastVideo() == null) {
            sendMessage(
                chatId,
                "❌ Видео не нашёл. Положи файл в $broadcastVideoPath (или в src/main/resources/promo.mp4) и повтори."
            )
            return
        }

        sendMessage(chatId, "📣 Рассылаю… Отчёт пришлю, как закончу.")
        broadcastSender.execute {
            val recipients = broadcastRecipients().filter { it != adminId }

            val fileId = try {
                sendBroadcastMessage(adminId.toString(), BROADCAST_TEXT, null, event)?.video?.fileId
            } catch (e: Exception) {
                log.warn("Рассылка: видео админу не ушло: ${e.message}")
                null
            }
            if (fileId == null) {
                sendMessage(chatId, "❌ Видео не ушло даже тебе — рассылку остановил, никому не отправил.")
                return@execute
            }

            var ok = 1
            var failed = 0
            recipients.forEach { id ->
                try {
                    sendBroadcastMessage(id.toString(), BROADCAST_TEXT, fileId, event)
                    ok++
                } catch (e: Exception) {
                    failed++
                    log.warn("Рассылка: не дошло до $id: ${e.message}")
                }
                sleepQuietly(BROADCAST_DELAY_MS)
            }
            log.info("Рассылка завершена: доставлено $ok, ошибок $failed, получателей ${recipients.size}")
            sendMessage(chatId, "✅ Рассылка завершена: доставлено $ok, не дошло $failed (всего ${recipients.size + 1}).")
        }
    }

    /**
     * Фоновая рассылка кружком: сам кружок по file_id + текст с кнопкой вторым сообщением
     * (у video note нет подписи и нельзя повесить кнопку).
     */
    private fun runCircleBroadcast(chatId: String, adminId: Long) {
        val circleFileId = appSettingService.get(AppSettingService.CIRCLE_FILE_ID)
        if (circleFileId == null) {
            sendMessage(chatId, "Кружок не сохранён — пришли боту видеосообщение и повтори.")
            return
        }
        val event = raffleService.activeEventOrNull()

        sendMessage(chatId, "📣 Рассылаю кружок… Отчёт пришлю, как закончу.")
        broadcastSender.execute {
            val recipients = broadcastRecipients().filter { it != adminId }

            try {
                sendCirclePair(adminId.toString(), circleFileId, event)
            } catch (e: Exception) {
                log.warn("Рассылка кружка: админу не ушло: ${e.message}")
                sendMessage(chatId, "❌ Кружок не ушёл даже тебе (${e.message}) — рассылку остановил.")
                return@execute
            }

            var ok = 1
            var failed = 0
            recipients.forEach { id ->
                try {
                    sendCirclePair(id.toString(), circleFileId, event)
                    ok++
                } catch (e: Exception) {
                    failed++
                    log.warn("Рассылка кружка: не дошло до $id: ${e.message}")
                }
                sleepQuietly(BROADCAST_DELAY_MS)
            }
            log.info("Рассылка кружка завершена: доставлено $ok, ошибок $failed")
            sendMessage(chatId, "✅ Кружок разослан: доставлено $ok, не дошло $failed (всего ${recipients.size + 1}).")
        }
    }

    /** Кружок по file_id + отдельным сообщением текст с кнопкой «Купить билет». */
    private fun sendCirclePair(chatId: String, circleFileId: String, event: EventEntity?) {
        execute(
            SendVideoNote().apply {
                this.chatId = chatId
                this.videoNote = InputFile(circleFileId)
            }
        )
        val markup = event?.let {
            InlineKeyboardMarkup(
                listOf(listOf(InlineKeyboardButton("🎟 Купить билет").apply { url = buyTicketUrl(it) }))
            )
        }
        execute(
            SendMessage(chatId, BROADCAST_TEXT).apply {
                if (markup != null) this.replyMarkup = markup
            }
        )
    }

    /** Все, кому бот может написать: участники розыгрыша + известные + те, кто получал билет + все, кто писал боту. */
    private fun broadcastRecipients(): List<Long> =
        (raffleService.allTelegramIds() +
                promoService.allTelegramIds() +
                knownUserService.allTelegramIds() +
                botUserService.allTelegramIds())
            .filter { it > 0 }
            .distinct()

    /** Видео рассылки: сначала файл с диска, потом ресурс из jar. */
    private fun resolveBroadcastVideo(): InputFile? {
        val file = File(broadcastVideoPath)
        if (file.isFile) return InputFile(file)
        val resource = ClassPathResource("promo.mp4")
        return if (resource.exists()) InputFile(resource.inputStream, "promo.mp4") else null
    }

    /** Отправляет видео с подписью и кнопкой; с готовым [videoFileId] — без повторной загрузки файла. */
    private fun sendBroadcastMessage(
        chatId: String,
        caption: String,
        videoFileId: String?,
        event: EventEntity?
    ): Message? {
        val video = videoFileId?.let { InputFile(it) }
            ?: resolveBroadcastVideo()
            ?: throw IllegalStateException("видео не найдено")
        val markup = event?.let {
            InlineKeyboardMarkup(
                listOf(listOf(InlineKeyboardButton("🎟 Купить билет").apply { url = buyTicketUrl(it) }))
            )
        }
        try {
            return execute(
                SendVideo().apply {
                    this.chatId = chatId
                    this.video = video
                    this.caption = caption
                    if (markup != null) this.replyMarkup = markup
                }
            )
        } finally {
            try {
                video.newMediaStream?.close()
            } catch (e: Exception) {
                log.warn("Не смог закрыть поток видео: ${e.message}")
            }
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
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
                appendLine("/clearkb — снести залипшую reply-кнопку «Забрать бесплатный билет» у всех")
                appendLine("/broadcast [test] — рассылка: видео + текст + кнопка (test — превью себе)")
                appendLine("/broadcast circle [test] — та же рассылка кружком (текст с кнопкой идёт вторым сообщением)")
                appendLine("— пришли боту видеосообщение (кружок), чтобы задать его для рассылки")
            }
        }
        sendMessage(chatId, text)
    }

    // ------------------------------------------------------------------
    // Тексты и утилиты
    // ------------------------------------------------------------------

    /** Ссылка на продажу билетов активного ивента (виджет FLAT). */
    private fun buyTicketUrl(event: EventEntity): String =
        "https://flat.audio/tickets/${event.flatEventId}/widget"

    /** Розыгрыш прошёл — билеты только за деньги. */
    private fun sendBuyTicket(chatId: String, event: EventEntity) {
        sendMessage(
            chatId,
            "Розыгрыш на «${event.name}» уже прошёл 🎲\n\nБилеты в продаже 👉 ${buyTicketUrl(event)}"
        )
    }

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

    private fun sendWelcomeWithPoster(chatId: String, event: EventEntity) {
        val drawDone = raffleService.isDrawDone(event.id!!)

        val caption = if (drawDone) """
            Здарова! 🔥

            Розыгрыш на «${event.name}» уже прошёл 🎲

            Билеты в продаже — жми кнопку ниже 👇
        """.trimIndent() else """
            Здарова! 🔥

            Мы *Flashing Lights* — разыгрываем бесплатную проходку на тусу 🎁

            📌 Как участвовать:
            1. Быть подписанным на наши каналы
            2. Нажать «Участвовать в розыгрыше»
            3. Сделать репост афиши и прислать нам скрин на проверку

            Билеты появятся в продаже сразу после розыгрыша.
        """.trimIndent()

        val rows = mutableListOf<List<InlineKeyboardButton>>()
        if (!drawDone) {
            rows += listOf(InlineKeyboardButton("🎁 Участвовать в розыгрыше").apply { callbackData = CB_JOIN })
        } else {
            rows += listOf(
                InlineKeyboardButton("🎟 Купить билет").apply { url = buyTicketUrl(event) }
            )
        }
        val keyboard = InlineKeyboardMarkup(rows)

        // Афишу шлём отдельным сообщением с ReplyKeyboardRemove: так у тех, кто поймал старое
        // приветствие, сносится залипшая reply-клавиатура «Забрать бесплатный билет».
        try {
            val posterResource = ClassPathResource("afisha.jpg")
            if (posterResource.exists()) {
                execute(
                    SendPhoto().apply {
                        this.chatId = chatId
                        this.photo = InputFile(posterResource.inputStream, "afisha.jpg")
                        this.replyMarkup = ReplyKeyboardRemove(true)
                    }
                )
            }
        } catch (e: Exception) {
            log.warn("Не удалось отправить картинку афиши: ${e.message}")
        }

        // Текст с inline-кнопкой — отдельным сообщением (под полем ввода он ничего не создаёт).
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

    /** Любое сообщение бота заодно сносит залипшую reply-клавиатуру. */
    private fun sendMessage(chatId: String, text: String) {
        execute(
            SendMessage(chatId, text).apply {
                replyMarkup = ReplyKeyboardRemove(true)
            }
        )
    }

    companion object {
        private const val CB_JOIN = "join_raffle"
        private const val CB_PREFIX = "raffle:"
        private const val CB_BC_GO = "broadcast:go"
        private const val CB_BC_GO_CIRCLE = "broadcast:go:circle"
        private const val CB_BC_CANCEL = "broadcast:cancel"
        private const val DEFAULT_WINNERS = 5

        /** Пауза между сообщениями массовой рассылки, мс. */
        private const val BROADCAST_DELAY_MS = 70L

        /** Текст рассылки /broadcast. Правится здесь и уезжает с пересборкой. */
        private const val BROADCAST_TEXT =
            "привет, уже завтра повышаем цены на билеты на новогоднюю тусу, быстрее покупай билеты по промику своего любимого артиста!!!\n\n(в видео гайд как пользоваться промокодом)"
    }
}
