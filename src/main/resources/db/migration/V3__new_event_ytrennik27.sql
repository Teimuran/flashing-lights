-- Ротация ивента: гасим все текущие и добавляем новый активный (FLASHING LIGHTS: YTRENNIK 27).
-- Старые ивенты НЕ удаляем: у promo_claims FK ON DELETE CASCADE, жёсткий DELETE снёс бы билеты.
-- Старые просто уходят в is_active=false — билеты и история остаются.

UPDATE events SET is_active = false WHERE is_active = true;

INSERT INTO events (name, flat_event_id, flat_promocode_id, flat_list_id, event_url, is_active)
SELECT 'FLASHING LIGHTS: YTRENNIK 27',
       1002960,                            -- flat_event_id  (https://flat.audio/e/1002960)
       0,                                  -- flat_promocode_id: у ивента нет промокода, в коде не используется
       1004913,                            -- flat_list_id   ("Общий список" посетителей для события 1002960)
       'https://flat.audio/e/1002960',
       true
WHERE NOT EXISTS (
    SELECT 1 FROM events WHERE flat_event_id = 1002960 AND is_active = true
);
