package org.example.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/** Настройка бота, которую можно поменять из интерфейса (например, file_id кружка для рассылки). */
@Entity
@Table(name = "app_settings")
class AppSettingEntity(
    @Id
    @Column(name = "setting_key", length = 64)
    val key: String,

    @Column(name = "value", nullable = false, columnDefinition = "text")
    var value: String,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now()
)
