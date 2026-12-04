# AegisVault Bridge

Node.js (Express 5) service that sits between the **AegisVault** Android app and a
**private Telegram channel**. The phone encrypts everything before it leaves the
device; this bridge only ever stores and streams ciphertext, and keeps the
metadata index in **Supabase**.

```
Android app ──HTTPS──▶ Render (this service) ──MTProto──▶ Private Telegram channel
        │                     │
        │                     └──▶ Supabase (vault_items index)
        └── zero-knowledge crypto happens here, before upload
```

## What it does

| Endpoint | Purpose |
| --- | --- |
| `GET /ping` | Public, instant health check. Wakes a sleeping Render instance on app unlock. |
| `GET /health` | Authenticated diagnostics (`?deep=1` also probes Telegram). |
| `POST /upload` | Streams a multipart upload to disk, pushes it to Telegram as an **uncompressed document** (`forceDocument: true`), inserts the Supabase row, deletes the temp files. |
| `GET /stream/:messageId` | Full HTTP **Range** support (`206`, `Content-Range`, `Accept-Ranges`), downloading from Telegram in 1 MiB chunks so video seeking never buffers whole files. |
| `GET /items` | Metadata rows, newest first (`category`, `folder_id`, `tag`, `limit`, `offset` filters). |
| `GET /items/:id` | Single row. |
| `PATCH /items/:id` | Virtual re-organisation only (`encrypted_name`, `category`, `folder_id`, `tags`). Never touches Telegram. |
| `DELETE /items/:id` | Deletes the payload **and** thumbnail messages from Telegram, then the row. |

Every route except `/ping` requires `Authorization: Bearer <VAULT_API_SECRET>`.

## Directory layout

```
aegisvault/server
├── index.js                # `node index.js` -> src/index.js
├── package.json
├── schema.sql              # reference only; the table is created on boot
├── render.yaml             # Render blueprint
├── .env.example
├── src
│   ├── index.js            # boot: HTTP first, store + Telegram in the background
│   ├── app.js              # Express factory (accepts ready deps or promises)
│   ├── db.js               # pg pool: SSL, sizing, boot-time sanity query
│   ├── config.js           # fail-fast env validation
│   ├── lib                 # logger, errors, range parsing, validation, gate
│   ├── middleware          # auth, rate limits, request log, error handler
│   ├── routes              # health, items, upload, stream
│   ├── services            # upload pipeline, ephemeral temp storage
│   ├── store               # PostgreSQL (pg) + PostgREST + in-memory
│   ├── telegram.js         # public façade + error diagnosis
│   └── telegram            # teleproto client + gateway (upload/range/delete)
├── scripts                 # session generator, channel resolver, syntax gate
└── tests                   # node:test suites (no network required)
```

## 1. Supabase (no SQL to run)

1. Create a project at [supabase.com](https://supabase.com).
2. Copy the connection string from **Project Settings → Database →
   Connection string → URI**. It looks like:

   ```
   postgresql://postgres.<ref>:<password>@aws-0-<region>.pooler.supabase.com:5432/postgres?sslmode=require
   ```

   Use the **pooler** host (port 5432 or 6543); the direct `db.<ref>.supabase.co`
   host is IPv6-only and Render's free tier cannot reach it.
3. Paste it as `DATABASE_URL`. **Nothing else.** On boot the service runs

   ```sql
   CREATE TABLE IF NOT EXISTS vault_items (...);
   CREATE INDEX IF NOT EXISTS idx_vault_items_category  ON vault_items (category);
   CREATE INDEX IF NOT EXISTS idx_vault_items_folder_id ON vault_items (folder_id);
   ```

   so an empty project is a valid target and re-deploys are no-ops. TLS is
   enabled with `rejectUnauthorized: false`, which Supabase's pooler requires.

`schema.sql` is kept only as reference for the legacy PostgREST path
(`SUPABASE_URL` + `SUPABASE_SERVICE_ROLE_KEY`); it is not part of the setup.

## 2. Telegram MTProto credentials

1. Go to [my.telegram.org/apps](https://my.telegram.org/apps) and create an app.
   Copy `api_id` → `TG_API_ID` and `api_hash` → `TG_API_HASH`.
2. Create a **private channel** (e.g. "AegisVault storage") and add the account
   whose session you are about to generate as an administrator.
3. Generate the session string:

   ```bash
   cp .env.example .env      # fill TG_API_ID / TG_API_HASH
   npm install
   npm run generate-session
   ```

   Enter the phone number, the login code Telegram sends, and the 2FA password
   if the account has one. The script prints a `TG_SESSION_STRING`. Treat it
   like a password: anyone holding it controls the account.
4. Resolve the channel id:

   ```bash
   npm run resolve-channel --            # lists every channel the account joined
   npm run resolve-channel -- @my_channel
   npm run resolve-channel -- https://t.me/+AbCdEf...
   ```

   Copy the printed `TG_CHANNEL_ID` (a `-100...` value).

> **Note:** a user session (not a bot session) is required, because bots cannot
> download arbitrary files from a channel they did not upload with a bot token.

## 3. Run locally

```bash
cp .env.example .env
npm install
npm test          # 48 tests, no network access needed
npm start         # http://localhost:3000
```

If `SUPABASE_URL` is empty the service falls back to an in-memory store and logs
a warning — handy for poking at the API, not for production.

```bash
curl http://localhost:3000/ping
curl -H "Authorization: Bearer $VAULT_API_SECRET" http://localhost:3000/items
```

## 4. Deploy to Render

**Blueprint route (recommended)**

1. Push this repository to GitHub.
2. Render → **New** → **Blueprint** → select the repo. `render.yaml` points
   Render at `aegisvault/server`.
3. Fill in the `sync: false` secrets in the Render dashboard:

   | Variable | Value |
   | --- | --- |
   | `VAULT_API_SECRET` | 64 hex chars: `node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"` |
   | `TG_API_ID` / `TG_API_HASH` | from my.telegram.org |
   | `TG_SESSION_STRING` | printed by `npm run generate-session` |
   | `TG_CHANNEL_ID` | `-100...` or `@channel` |
   | `SUPABASE_URL` / `SUPABASE_SERVICE_ROLE_KEY` | Supabase settings |

4. Set `NODE_ENV=production` so missing Supabase credentials become a hard failure.

**Manual route:** create a Web Service with Root Directory `aegisvault/server`,
Build Command `npm ci --omit=dev`, Start Command `npm start`, Health Check Path `/ping`.

### Render free tier notes

* The instance sleeps after ~15 minutes of inactivity. The Android app calls
  `GET /ping` on unlock; the first call may take ~30 s while Render boots.
* 512 MB RAM. Uploads are spooled to disk (never buffered in memory) and
  deleted before the response is sent; streaming pulls 1 MiB chunks.
* Ephemeral disk: nothing on disk survives a restart — metadata lives in
  Supabase, blobs live in Telegram. A background sweeper removes any spool file
  older than `TEMP_DIR_TTL_MS`.
* `MAX_CONCURRENT_STREAMS` (default 4) protects the instance from many
  simultaneous video seeks; extra requests queue, then get `429`.

## 5. Range streaming notes (for the Android player)

* `size_bytes` in Supabase is the **ciphertext** length. AES-CTR keeps it equal
  to the plaintext length, so `Range: bytes=a-b` maps 1:1 onto the local
  ciphertext and the device can decrypt exactly that slice.
* Responses include `Accept-Ranges: bytes`, `Content-Range`, a strong `ETag`
  (`If-None-Match` → `304`) and `X-Vault-Iv-Hex` so a client can verify the IV.
* Requests are aligned to Telegram's 4 KiB requirement internally; the client
  can ask for any byte boundary.

## 6. Environment variables

| Variable | Required | Default | Notes |
| --- | --- | --- | --- |
| `PORT` | no | `3000` | Render injects this. |
| `VAULT_API_SECRET` | yes | – | ≥ 16 chars, shared with the app. |
| `TG_API_ID` / `TG_API_HASH` | yes | – | my.telegram.org. |
| `TG_SESSION_STRING` | yes | – | User session. |
| `TG_CHANNEL_ID` | yes | – | `-100...` or `@username`. |
| `SUPABASE_URL` | prod | – | Required when `NODE_ENV=production`. |
| `SUPABASE_SERVICE_ROLE_KEY` | prod | – | Server-side only. |
| `CORS_ORIGIN` | no | `*` | Comma separated origins. |
| `MAX_UPLOAD_MB` | no | `1900` | Telegram document ceiling is 2 GB. |
| `MAX_CONCURRENT_STREAMS` | no | `4` | 1–32. |
| `STREAM_QUEUE_TIMEOUT_MS` | no | `30000` | Queue wait before `429`. |
| `TEMP_DIR_TTL_MS` | no | `900000` | Spool-file sweeper threshold. |
| `LOG_LEVEL` | no | `info` | `debug` logs every range request. |

## 7. Scripts

| Command | Description |
| --- | --- |
| `npm start` | Start the server. |
| `npm run dev` | Start with `node --watch`. |
| `npm test` | `node:test` suite (range parsing, validation, config, full HTTP contract). |
| `npm run check` | Import every module; used as a CI gate. |
| `npm run generate-session` | Produce `TG_SESSION_STRING`. |
| `npm run resolve-channel` | Produce `TG_CHANNEL_ID`. |

## 8. Security model

* The server never sees plaintext, filenames, thumbnails or tags: every one of
  those fields arrives already encrypted (`encrypted_name` is opaque, `tags`
  are opaque strings).
* `VAULT_API_SECRET` is compared in constant time; failures return `401`
  without leaking length.
* Error payloads are whitelisted (`field`, `code`, `retryAfter`, ...) — internal
  Telegram/Supabase messages and stack traces stay in server logs.
* Uploads are size-capped, tag/folder/name lengths are bounded, MIME types are
  validated, and UUIDs are enforced on path parameters.
* Rate limits: 600 req/min per IP overall, 60 uploads/min, 240 stream requests
  per 10 s.
