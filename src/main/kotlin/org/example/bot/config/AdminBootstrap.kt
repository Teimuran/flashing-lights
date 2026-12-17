package org.example.bot.config

import org.example.service.AdminService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

/**
 * Заводит стартовых админов из конфига (bot.admins / BOT_ADMINS).
 * Принимает numeric id и/или @username через запятую. Дальше — командой /addadmin.
 */
@Component
class AdminBootstrap(
    @Value("\${bot.admins:}") private val rawAdmins: String,
    private val adminService: AdminService
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments?) {
        val entries = rawAdmins
            .split(",", ";", "\n", " ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (entries.isEmpty()) {
            log.warn(
                "bot.admins пуст — админов нет. Заявки на розыгрыш будет некому проверять. " +
                        "Задай BOT_ADMINS=<id1,@nickname,...>."
            )
            return
        }

        adminService.bootstrap(entries)
        log.info("Стартовые админы из конфига обработаны: $entries")
    }
}
