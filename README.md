# Flashing Lights

A Telegram bot written in **Kotlin** for issuing and managing tickets for club shows and music events.

## What it does

- **Free ticket for newcomers.** If a person has never received a ticket from the bot, they get one
  free pass for the current event (subscribe to the channel + share phone number).
- **Giveaway for returning users.** If the person already took a free pass once, they are offered to
  join the giveaway instead: subscribe to the channel, repost the poster on Instagram and send a
  screenshot. The screenshot goes to the admins for review; approved users become participants.
- **Draw.** An admin rolls the winners with `/draw N` before the event; winners automatically get a
  personal FLAT invite (QR ticket) in DM, losers get a "better luck next time" message. Optionally the
  winners list is posted to the channel.

## Tech Stack
- **Language:** Kotlin
- **Build System:** Gradle (Kotlin DSL)
- **Infrastructure:** Docker, Docker Compose
- **Storage:** PostgreSQL + Flyway
- **Integrations:** Telegram Bot API, FLAT.audio API

## Bot commands

User:
- `/start` — main menu (free ticket for newcomers, giveaway invite for the rest)
- `/join` — join the giveaway
- `/help` — help

Admin only:
- `/addadmin <telegram_id>` — add another admin (who reviews screenshots)
- `/admins` — list admins
- `/newevent <flat_event_id> <flat_promocode_id> <flat_list_id> <название>` — create a new active
  event; previous events are deactivated (`is_active=false`), their tickets and history are preserved
- `/events` — list events
- `/draw [N]` — roll N winners among approved entries (default 5) and issue their tickets

## Environment variables

| Variable | Purpose |
|---|---|
| `BOT_TOKEN` | Telegram bot token (from @BotFather) |
| `BOT_ADMINS` | Initial admins: Telegram IDs and/or `@usernames`, comma-separated (screenshot reviewers) |
| `BOT_CHANNELS` | Comma-separated channel usernames to check subscription against (first one receives the giveaway results) |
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
