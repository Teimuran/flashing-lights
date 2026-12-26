# Flashing Lights

A Telegram bot written in **Kotlin** for issuing and managing tickets for club shows and music events.

## What it does

- **Giveaway.** Everyone who starts the bot is offered a chance to win the free pass for the current
  event: subscribe to the channels, repost the poster (TG channel / TG stories / Instagram stories) and
  send a screenshot in the chat. The screenshot goes to the admins for review; approved users become
  participants, rejected ones can re-submit the screenshot.
- **Ticket sales open after the draw.** While the giveaway is running the `/start` poster offers only
  the "Участвовать в розыгрыше" button. Once the draw has been run (`/draw`), the giveaway is closed and
  `/start` answers **everyone the same way** - participants and winners included: "розыгрыш прошёл" +
  a "🎟 Купить билет" button pointing at the FLAT widget of the active event
  (`https://flat.audio/tickets/<flat_event_id>/widget`, built from the event, not hardcoded). The losers
  of that draw also get the purchase link in DM as the tickets go out.
- **Draw.** An admin rolls the winners with `/draw N` before the event; the winners list goes to the
  admin (the channel is not posted to by default); each winner then gets their ticket in DM with a small
  delay between sends.

> **Free passes are currently disabled** — the bot only runs the giveaway: the "share your phone
> number" button is gone and sending a contact no longer issues a ticket. The ticket-issuing code
> (`PromoService.claimTicketForActiveEvent`, `sendSuccess`) is kept in the tree for when free passes are
> switched back on; winners still receive their ticket through that path.

## Tech Stack
- **Language:** Kotlin
- **Build System:** Gradle (Kotlin DSL)
- **Infrastructure:** Docker, Docker Compose
- **Storage:** PostgreSQL + Flyway
- **Integrations:** Telegram Bot API, FLAT.audio API

## Bot commands

User:
- `/start` — poster + giveaway invite (everyone joins the giveaway)
- `/join` — join the giveaway
- `/help` — help

Admin only:
- `/addadmin <telegram_id>` — add another admin (who reviews screenshots)
- `/admins` — list admins
- `/newevent <flat_event_id> <flat_promocode_id> <flat_list_id> <название>` — create a new active
  event; previous events are deactivated (`is_active=false`), their tickets and history are preserved
- `/events` — list events
- `/draw [N]` — roll N winners among approved entries (default 5). The winners list goes to the admin
  who ran the command (the channel is NOT posted to by default); each winner then gets their ticket in
  DM with a small delay between sends
- `/clearkb` — send `ReplyKeyboardRemove` to every known user, wiping the stale "получить бесплатный
  билет" reply keyboard that the old welcome message left under the input field of their clients
- `/broadcast [test]` (alias `/rassylka`) — mass-send the video with a caption and a "🎟 Купить билет"
  button to everyone the bot can DM (raffle participants + known users with a numeric id + past ticket
  holders). Asks for confirmation with inline buttons first; `test` sends the preview to the admin only.
  The first send goes to the admin and yields a `file_id`, the rest are re-sent by that id, so the file
  is uploaded once instead of once per recipient

- `/broadcast circle [test]` — the same broadcast, but as a video note ("кружок"). Send the bot a video
  note once (`sendVideoNote`) and it stores the `file_id` in `app_settings`; the circle goes out first and
  the caption with the "🎟 Купить билет" button follows as a second message, because a video note has no
  caption and cannot carry a keyboard

- **Audience is persisted.** Every incoming update upserts a `bot_users` row (telegram_id + last
  username/first name, migration `V5`), so the broadcast audience survives a database wipe and grows
  with every new contact. When somebody restored from FLAT by `@username` writes to the bot again, the
  real telegram_id is linked onto their `known_users` row - Telegram never lets a bot resolve a
  username into an id, so this backfill is the only way such a row becomes reachable again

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
| `RAFFLE_ANNOUNCE_IN_CHANNEL` | Post the winners list to the main channel after `/draw` (default `false` - list goes to the admin only) |
| `RAFFLE_TICKET_DELAY_MS` | Delay between ticket DMs after `/draw`, ms (default `3000`) |
| `BROADCAST_VIDEO_PATH` | Video used by `/broadcast` (default `/data/promo.mp4`); if the file is absent, the `promo.mp4` classpath resource is used |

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

### Broadcast video

`/broadcast` looks for the video in this order: the file at `BROADCAST_VIDEO_PATH` (default
`/data/promo.mp4`), then the classpath resource `src/main/resources/promo.mp4` - drop the file there and
it ships inside the jar, so there is nothing to mount and it survives container re-creates. Telegram
accepts bot uploads up to 50 MB; a bigger video must be re-encoded first.

The caption is `BROADCAST_TEXT` in `PartyTelegramBot.kt` (edited in code, ships with a rebuild); the
button is the same FLAT widget URL as the `/start` poster.

Mounted-video route (keeps the binary out of the repo) - add to `docker-compose.override.yml`:

```yaml
services:
  bot:
    environment:
      - BROADCAST_VIDEO_PATH=/data/promo.mp4
    volumes:
      - ./promo.mp4:/data/promo.mp4:ro
```

### Broadcast circle (video note)

Record a round video in the chat with the bot and send it: the bot stores its `file_id` (table
`app_settings`, key `broadcast.video_note_file_id`) and replies with the id. `/broadcast circle` then
sends that circle to everyone, `/broadcast circle test` previews it to the admin.

Telegram accepts only a **square** MPEG4 (H.264, `yuv420p`), up to 60 s, and never by URL - so record
the circle square, or crop an existing video:

```bash
ffmpeg -i promo.mp4 -vf "crop='min(iw,ih)':'min(iw,ih)',scale=640:640,format=yuv420p" -c:v libx264 -crf 23 -an -movflags +faststart circle.mp4
```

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
