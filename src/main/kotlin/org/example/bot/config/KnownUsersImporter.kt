package org.example.bot.config

import org.example.service.KnownUserService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component
import java.io.File

/**
 * Импорт "известных" пользователей из CSV (восстановление после падения БД).
 * Файл кладётся ВНЕ репозитория (персональные данные), путь задаётся через env KNOWN_USERS_CSV.
 * Формат заголовка: invite_code,ticket_url,title,telegram_username,first_name,phone,multi
 * Идемпотентно: повторный запуск ничего не задваивает.
 */
@Component
class KnownUsersImporter(
    @Value("\${seed.known-users-csv:}") private val csvPath: String,
    private val knownUserService: KnownUserService
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments?) {
        if (csvPath.isBlank()) {
            log.info("seed.known-users-csv не задан — импорт известных пользователей пропущен")
            return
        }

        val file = File(csvPath)
        if (!file.exists()) {
            log.warn("seed.known-users-csv=$csvPath — файл не найден, импорт пропущен")
            return
        }

        val rows = parseCsv(file.readText(Charsets.UTF_8))
        if (rows.isEmpty()) {
            log.warn("seed.known-users-csv=$csvPath — пустой файл")
            return
        }

        val header = rows.first().map { it.trim().lowercase() }
        val iUser = header.indexOf("telegram_username")
        val iPhone = header.indexOf("phone")
        val iFirst = header.indexOf("first_name")

        var added = 0
        var skipped = 0
        rows.drop(1).forEach { row ->
            val username = iUser.takeIf { it >= 0 }?.let { row.getOrNull(it) }
            val phone = iPhone.takeIf { it >= 0 }?.let { row.getOrNull(it) }
            val first = iFirst.takeIf { it >= 0 }?.let { row.getOrNull(it) }
            if (knownUserService.addIfNew(username, phone, first, "FLAT_IMPORT")) added++ else skipped++
        }

        log.info("Импорт known_users из $csvPath: добавлено $added, пропущено (дубли/пусто) $skipped")
    }

    /** Мини-CSV парсер с поддержкой кавычек и переносов строк. */
    private fun parseCsv(content: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < content.length) {
            val c = content[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < content.length && content[i + 1] == '"') { sb.append('"'); i++ }
                        else inQuotes = false
                    } else sb.append(c)
                }
                c == '"' -> inQuotes = true
                c == ',' -> { current.add(sb.toString()); sb.clear() }
                c == '\n' -> { current.add(sb.toString()); sb.clear(); rows.add(current.toList()); current.clear() }
                c == '\r' -> {}
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotEmpty() || current.isNotEmpty()) {
            current.add(sb.toString())
            rows.add(current.toList())
        }
        return rows.filter { it.any { cell -> cell.isNotBlank() } }
    }
}
