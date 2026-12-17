-- Раффл (розыгрыш): таблица админов, заявок на розыгрыш,
-- плюс правки под выдачу билетов победителям (без телефона) и
-- фикс рассинхрона схемы с сущностями.

-- 1. Админы, которые проверяют скрины.
--    Админ известен по numeric telegram_id и/или по username (нормализованный: без @, lowercase).
--    username-админ привязывается к id автоматически, как только впервые напишет боту.
CREATE TABLE admins (
    id          BIGSERIAL PRIMARY KEY,
    telegram_id BIGINT      UNIQUE,
    username    VARCHAR(64) UNIQUE,
    added_by    BIGINT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT chk_admin_identity CHECK (telegram_id IS NOT NULL OR username IS NOT NULL)
);

-- 2. flat_list_id есть в EventEntity, но отсутствовал в V1 (добавлялся только hibernate ddl-auto)
ALTER TABLE events ADD COLUMN IF NOT EXISTS flat_list_id BIGINT;

-- 3. Новый ивент заводится командой без event_url -> колонка должна быть nullable
ALTER TABLE events ALTER COLUMN event_url DROP NOT NULL;

-- 4. Победители розыгрыша получают билет без телефона
ALTER TABLE promo_claims ALTER COLUMN phone DROP NOT NULL;

-- 5. Источник билета: FREE (новичок) или RAFFLE (победитель розыгрыша)
ALTER TABLE promo_claims ADD COLUMN IF NOT EXISTS source VARCHAR(32);

-- 6. Ссылка на билет может быть длиннее 64 символов
ALTER TABLE promo_claims ALTER COLUMN promo_code TYPE VARCHAR(255);

-- 7. Заявки на розыгрыш
CREATE TABLE raffle_entries (
    id                 BIGSERIAL PRIMARY KEY,
    event_id           BIGINT       NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    telegram_id        BIGINT       NOT NULL,
    username           VARCHAR(128),
    first_name         VARCHAR(255),
    screenshot_file_id VARCHAR(512) NOT NULL,
    status             VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    is_winner          BOOLEAN      NOT NULL DEFAULT false,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by        BIGINT,
    reviewed_at        TIMESTAMPTZ,

    CONSTRAINT uq_raffle_event_telegram UNIQUE (event_id, telegram_id)
);

CREATE INDEX idx_raffle_event_status ON raffle_entries (event_id, status);
