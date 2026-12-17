-- Известные пользователи (восстановление после падения БД + учёт "уже получал проходку").
-- ВНИМАНИЕ: сами данные (username/телефон) сюда НЕ вставляются — это персональные данные,
-- репозиторий публичный. Данные заливаются отдельно из CSV через KnownUsersImporter
-- (env KNOWN_USERS_CSV), см. README.

CREATE TABLE known_users (
    id          BIGSERIAL PRIMARY KEY,
    telegram_id BIGINT,
    username    VARCHAR(128),
    phone       VARCHAR(32),
    first_name  VARCHAR(255),
    source      VARCHAR(32)  NOT NULL DEFAULT 'FLAT_IMPORT',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT chk_known_user_identity CHECK (telegram_id IS NOT NULL OR username IS NOT NULL OR phone IS NOT NULL)
);

-- username/телефон уникальны среди непустых значений (partial unique index)
CREATE UNIQUE INDEX uq_known_users_username ON known_users (username) WHERE username IS NOT NULL;
CREATE UNIQUE INDEX uq_known_users_phone ON known_users (phone) WHERE phone IS NOT NULL;
CREATE UNIQUE INDEX uq_known_users_telegram ON known_users (telegram_id) WHERE telegram_id IS NOT NULL;
