-- Простой key-value для настроек, которые задаются из интерфейса бота (без пересборки).
-- Первый жилец: file_id кружка (video note) для рассылки — админ присылает его боту,
-- Telegram отдаёт file_id, и рассылка повторяет файл по id без повторной загрузки.

CREATE TABLE IF NOT EXISTS app_settings (
    setting_key VARCHAR(64) PRIMARY KEY,
    value       TEXT        NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
