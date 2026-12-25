-- Все, кто когда-либо писал боту (id + последние username/имя).
-- Зачем: Telegram не даёт боту ни списка своих чатов, ни резолва @username -> id, поэтому
-- единственный способ не терять аудиторию (например, после падения БД) — писать id каждого
-- входящего апдейта. /broadcast рассылает по объединению raffle_entries + promo_claims +
-- known_users + bot_users.

CREATE TABLE IF NOT EXISTS bot_users (
    id            BIGSERIAL   PRIMARY KEY,
    telegram_id   BIGINT      NOT NULL,
    username      VARCHAR(128),
    first_name    VARCHAR(255),
    first_seen_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_bot_users_telegram ON bot_users (telegram_id);
CREATE INDEX IF NOT EXISTS idx_bot_users_username ON bot_users (lower(username));
