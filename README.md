# Flashing Lights

A Telegram bot written in **Kotlin** for issuing and managing tickets for club shows and music events.

## What it does

- **Ticket sales.** `/start` sends the poster of the active event with a "🎟 Купить билет" button that
  opens its FLAT ticket widget (`https://flat.audio/tickets/<flat_event_id>/widget`, built from the
  event, not hardcoded). Any other message gets the same button.
- Nothing else: the giveaway / free-pass flow has been removed from the bot.

> The giveaway tables (`raffle_entries`) and the FLAT ticket-issuing code (`PromoService`,
> `FlatPromoClient`) are still in the tree and the migrations are untouched, so the sales bot can be
> extended (or the giveaway restored) without a DB migration.

## Tech Stack
- **Language:** Kotlin
- **Build System:** Gradle (Kotlin DSL)
- **Infrastructure:** Docker, Docker Compose
- **Storage:** PostgreSQL + Flyway
- **Integrations:** Telegram Bot API, FLAT.audio API

## Bot commands

User:
- `/start` — poster + "🎟 Купить билет" button
- `/help` — help

Admin only:
- `/addadmin <telegram_id | @username>` — add another admin
- `/admins` — list admins
- `/newevent <flat_event_id> <название>` — create a new active event; previous events are deactivated
  (`is_active=false`), their history is preserved
- `/events` — list events

## Environment variables

| Variable | Purpose |
|---|---|
| `BOT_TOKEN` | Telegram bot token (from @BotFather) |
| `BOT_ADMINS` | Initial admins: Telegram IDs and/or `@usernames`, comma-separated |
| `KNOWN_USERS_CSV` | Path to a CSV of "known" users to import at startup (PII - keep it OUTSIDE the repo, mount it into the container) |
| `FLAT_API_TOKEN` | Token for the FLAT.audio API |
| `DB_URL` | JDBC URL of PostgreSQL |
| `DB_USERNAME` / `DB_PASSWORD` | DB credentials |

## Database

Compose brings up its own independent PostgreSQL 16 (`flashing-lights-postgres`, named volume
`flashing_pgdata`) - there is no shared/external database or network any more. The bot waits for it to
become healthy (`depends_on: condition: service_healthy`) and connects to
`jdbc:postgresql://postgres:5432/party_db` with `DB_USERNAME` / `DB_PASSWORD` (default `postgres`).

### Importing known users (PII - kept out of the repo)

`known_users.csv` (usernames/phones of people who already got a pass) must NOT be committed. Two ways
to feed it to the bot:

1. Put `known_users.csv` next to `docker-compose.yml`, uncomment the bind mount in the `bot` service and
   set `KNOWN_USERS_CSV=/data/known_users.csv`.
2. Keep the shared compose untouched and create a local `docker-compose.override.yml` (git-ignored,
   picked up automatically by `docker compose up`):

```yaml
services:
  bot:
    environment:
      - KNOWN_USERS_CSV=/data/known_users.csv
    volumes:
      - ./known_users.csv:/data/known_users.csv:ro
```

The importer is idempotent: re-running never duplicates rows.

## How to Run

1. Clone the repository:
```bash
git clone https://github.com/Teimuran/flashing-lights.git
cd flashing-lights
```

2. Set up the required environment variables (see the table above).

3. Build and start the service using Docker Compose:
```bash
docker compose up -d --build
```

Admins added at runtime via `/addadmin` must have started a chat with the bot (Telegram only allows
DMs to users who contacted the bot first).
