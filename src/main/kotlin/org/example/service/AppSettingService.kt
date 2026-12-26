package org.example.service

import org.example.entity.AppSettingEntity
import org.example.repository.AppSettingRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/** Мелкие настройки бота в БД: чтобы менять их из чата, а не пересборкой. */
@Service
class AppSettingService(
    private val appSettingRepository: AppSettingRepository
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun get(key: String): String? =
        appSettingRepository.findById(key).orElse(null)?.value

    @Transactional
    fun set(key: String, value: String) {
        val existing = appSettingRepository.findById(key).orElse(null)
        if (existing == null) {
            appSettingRepository.save(AppSettingEntity(key = key, value = value))
        } else {
            existing.value = value
            existing.updatedAt = Instant.now()
            appSettingRepository.save(existing)
        }
        log.info("Настройка $key обновлена")
    }

    companion object {
        /** file_id кружка (video note), который рассылает /broadcast circle. */
        const val CIRCLE_FILE_ID = "broadcast.video_note_file_id"
    }
}
