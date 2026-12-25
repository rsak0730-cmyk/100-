# AEGISVAULT — Storage & Streaming Architecture (audit, 2026-12-25)

Cloud-first constraints: Telegram holds complete encrypted files; Android
holds metadata, keys, bounded caches, and transient buffers. Budgets below
are code-derived; **nothing here is device-measured** (no device in the
build environment) — treat sizes as configured ceilings, not evidence.

## Local storage inventory

| Store | Location | Contents | Bound / lifecycle |
|---|---|---|---|
| Room DB | app data | Item/folder/playlist metadata, `display_name` plaintext projection while unlocked | Unbounded by design (metadata only, KBs-row); titles purged on lock |
| EncryptedSharedPreferences | app data | Wrapped master key, salt, biometric cache, backup flag | Key material only |
| Upload spool | `cacheDir/uploads/<nano>-<name>` | Full plaintext copy of picked `content://` files | Deleted in `finally` after encrypt+upload (`localCopy`/`workingFile`); startup sweeper removes crash leftovers (60 s grace) |
| EXIF scrub copy | sibling `scrubbed-<name>` | Re-encoded photo when EXIF stripping on | Deleted after use (warn-logged if delete fails) |
| Encrypted spool (server-side equivalent) | bridge temp dir | Upload ciphertext spool | Deleted before response; TTL sweeper backstop |
| Artwork cache | `cacheDir/artwork/art-<thumbId>.jpg` | Decrypted 320px JPEG covers | 32 MB / 7 d LRU cap enforced on every write + startup sweep; cleared on lock |
| Preview temps | `cacheDir/previews/preview-<id>.jpg` | Decoded JPEG re-encodes for Coil | 64 MB / 7 d cap on write + startup sweep (loader currently has no callers) |
| Media cache (music) | `cacheDir/<DIR_NAME>` via LruMediaCache | Downloaded audio | LRU eviction; ceiling from Settings `cacheLimitMb` (100–2048 MB, default 500); crashed-put `.part` temps swept at startup |
| Cached blobs | Room `cached_blobs` + files | Explicit downloads | Row/file deleted on forget/reconcile |
| Thumbs dir | `cacheDir/thumbs/thumb-<nano>.jpg` (ThumbnailFactory.writeTemp) | Decrypted thumbs for Coil | Age sweep at startup (1 d); `writeTemp` currently has no callers |
| Coil disk cache | `cacheDir/image_cache` | Fetched image bytes for AsyncImage | 64 MB cap pinned in Application (framework default was 2% of storage); Coil-internal LRU |
| PDF/share scratch spools | `cacheDir/pdf_scratch`, `vault_picker_share`, `thumb_scratch` | Transient decrypted copies (PDF pages, shares, provider thumbs) | Unlinked/TTL during use; startup sweep removes crash leftovers |
| Incoming drive files | `cacheDir/incoming_drive` | Plaintext files other apps wrote via the virtual drive | **Not** swept by CacheSweeper — owned by IncomingFileWatcher (drains on unlock; unreferenced/>24 h sweep) |

Phase 2 (`e92af35`) closed the sweeper/cap gaps: every directory above is
byte/age-capped (`CacheBudgets` in `core/storage/CacheSweeper.kt`) and the
startup sweeper removes what process death strands. Remaining known gap:
upload still makes a full plaintext copy in cacheDir — streaming
URI→encrypt would halve peak disk (Phase 3 optimisation). Device-measured
sizes remain Phase 10.

## Upload path (today)

Picker/share URI → (content:// copied to cacheDir spool) → EXIF scrub
(photos, optional) → thumbnail generation (GCM-sealed, aesKey) → stream-
encrypt file (AES-256-CTR, 16B IV; seekable by counter block) → multipart
to bridge → bridge spools to its temp dir → Telegram `sendDocument`
(forceDocument, per-category channel, FloodQueue ≥1200ms gaps) → metadata
row (PG/PostgREST/file store). Temp copies deleted in `finally`.
Files >~1.9 GB: split send + download reassembly implemented (`873418e`) —
wire `part_index`/`total_parts`, a shared `groupId` inside the encrypted
metadata, and sequential per-part-IV decryption into one plaintext file;
incomplete groups fail closed. Player-side concatenation is still Phase 5,
and parts uploaded before linkage existed remain unlinked singles.

## Download / streaming path (today)

Bridge `/stream/:id` proxies Telegram ranges (channel-aware since `873418e`:
resolves the item's channel; a miss answers 410 and keeps the row —
reconcile is the only path that deletes dead rows).
Client decrypts CTR locally. RemoteImageLoader downloads the **whole**
ciphertext into RAM (32 MB cap; CTR slices can't decode standalone
*images* — true for JPEG regardless of crypto). PDF viewer: whole-file
in RAM (64 MB cap). Video: Media3 over bridge ranges with block-aligned
CTR seek (counter = IV + offset/16) — streaming works at block
granularity today.

## Authenticated streaming — options (Phase 5/8 decision)

CTR payloads are unauthenticated (old B5/S4); `macKey` is derived but
unused. Constraints: seekable playback, no whole-file buffering, legacy
files must keep reading, no unauthenticated plaintext to players.

- **Option A (recommended for new uploads): chunked AEAD v2.** Split
  plaintext into fixed 1 MiB chunks; each chunk AES-256-GCM(nonce =
  fileNonce‖chunkIndex, AAD = header‖index‖last-flag). Random access =
  fetch chunk range, verify tag, decrypt — seekable, bounded RAM, and
  every byte the player sees is authenticated. Cost: format versioning,
  ~16B overhead/MiB + tag, player range math changes (bridge unchanged:
  byte ranges over the blob still work, client maps chunk↔offset).
- **Option B: CTR + per-file HMAC verified before playback**
  (download-whole-then-verify) — defeats streaming for large files;
  acceptable only as legacy verification. Not sufficient alone.
- **Legacy:** keep CTR reads forever; optionally verify HMAC if an
  integrity tag was stored (upload path: check whether tags are written
  today — audit said macKey unused, so legacy = unverifiable; document).

Do not release unauthenticated plaintext to Media3 for v2 files; buffer
one authenticated chunk ahead only.

## Telegram constraints (hard limits)

2 GB per file (split above that), `getMessages` batch ≤100 ids for
liveness (reconcile), FloodQueue pacing, channel scan windows for
caption-based lookups (`recentMessages` limit 200 — key-backup fallback
scan shares this; the dedicated DB record is why restore no longer
depends on it).

## Measurement status

No device/emulator available: RAM/disk figures are config budgets.
Phase 10 must produce measured startup/scroll/transfer numbers before
any performance claim is made.
