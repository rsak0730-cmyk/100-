-- ---------------------------------------------------------------------------
-- AegisVault Bridge - Supabase schema
-- Run this in the Supabase SQL editor (Dashboard -> SQL -> New query).
-- The service uses the service_role key, which bypasses RLS. RLS is enabled
-- with no policies so that the anon/public key can never read vault metadata.
-- ---------------------------------------------------------------------------

create extension if not exists "pgcrypto";

create table if not exists public.vault_items (
    id                uuid primary key default gen_random_uuid(),
    -- AES-GCM ciphertext of the real filename, produced on the device.
    -- Format is opaque to the server: v1:<iv-b64>:<ciphertext-b64>
    encrypted_name    text        not null,
    -- PHOTOS | VIDEOS | DOCS | APKS | AUDIO | OTHER
    category          text        not null default 'OTHER',
    -- Virtual folder identifier. NULL means "Unsorted".
    folder_id         text,
    -- Opaque, client-encrypted tag strings.
    tags              text[]      not null default '{}',
    -- Original (plaintext) mime type, used to choose the in-app viewer.
    mime_type         text        not null default 'application/octet-stream',
    -- Size of the *ciphertext* in bytes. AES-CTR keeps this equal to the
    -- plaintext length, which lets HTTP ranges map 1:1 to the local file.
    size_bytes        bigint      not null check (size_bytes >= 0),
    -- 16 byte AES-CTR IV (hex) for the payload.
    iv_hex            text        not null,
    -- 12 byte AES-GCM IV (hex) for the encrypted thumbnail, if any.
    thumb_iv_hex      text,
    -- Telegram message ids inside TG_CHANNEL_ID.
    tg_message_id     bigint      not null,
    thumb_message_id  bigint,
    -- Channel holding this item's blobs ('-100...' display id). Message ids
    -- are only unique per channel, so (channel_id, tg_message_id) is the
    -- unique key; NULL means "primary channel at upload time" for old rows.
    channel_id        text,
    -- SHA-256 hex of the plaintext, for cross-device duplicate detection.
    content_sha256    text,
    -- Soft delete (30-day trash) flag.
    is_trashed        boolean     not null default false,
    -- Split-upload linkage: NULL/NULL means the file was uploaded whole;
    -- otherwise part_index is the 0-based position within total_parts.
    part_index        integer check (part_index is null or part_index >= 0),
    total_parts       integer check (total_parts is null or total_parts >= 1),
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);

comment on table public.vault_items is
    'Metadata index for encrypted blobs stored in a private Telegram channel.';

-- Idempotent column additions for deployments created before the columns
-- existed in this file (safe to re-run alongside the CREATE TABLE above).
alter table public.vault_items add column if not exists part_index integer;
alter table public.vault_items add column if not exists total_parts integer;
alter table public.vault_items add column if not exists channel_id text;
alter table public.vault_items add column if not exists content_sha256 text;
alter table public.vault_items add column if not exists is_trashed boolean not null default false;
-- Account ownership (added for per-account isolation). Nullable on purpose:
-- rows written before the owner migration stays NULL and remain reachable
-- under the legacy bridge secret until backfilled (see docs/AUTH_OWNER_MIGRATION.md).
-- No FK here: the Supabase pair-store deployment has no vault_accounts table.
alter table public.vault_items add column if not exists owner_id text;

-- Composite uniqueness: the same Telegram message id can legitimately exist
-- in two channels. NULL channel rows stay distinct under the default
-- NULLS DISTINCT semantics, which matches rows written before channel
-- recording existed.
create unique index if not exists vault_items_channel_message_uidx
    on public.vault_items (channel_id, tg_message_id);
create index if not exists vault_items_tg_message_idx
    on public.vault_items (tg_message_id);
create index if not exists vault_items_updated_idx2
    on public.vault_items (updated_at, id);
create index if not exists vault_items_trashed_idx
    on public.vault_items (is_trashed) where is_trashed;

-- Hard-delete tombstones for the incremental sync change feed.
create table if not exists public.vault_tombstones (
    id         uuid primary key,
    deleted_at timestamptz not null default now()
);
alter table public.vault_tombstones enable row level security;
revoke all on public.vault_tombstones from anon;
revoke all on public.vault_tombstones from authenticated;
grant all on public.vault_tombstones to service_role;

create index if not exists vault_items_category_created_idx
    on public.vault_items (category, created_at desc);

create index if not exists vault_items_folder_idx
    on public.vault_items (folder_id);

create index if not exists vault_items_created_idx
    on public.vault_items (created_at desc);

create index if not exists vault_items_owner_idx
    on public.vault_items (owner_id, created_at desc);

create index if not exists vault_items_tags_idx
    on public.vault_items using gin (tags);

create index if not exists vault_items_updated_idx
    on public.vault_items (updated_at);

-- Keep updated_at honest even when a client forgets to send it.
create or replace function public.vault_items_touch_updated_at()
returns trigger
language plpgsql
as $$
begin
    new.updated_at := now();
    return new;
end;
$$;

drop trigger if exists vault_items_touch_updated_at on public.vault_items;

create trigger vault_items_touch_updated_at
    before update on public.vault_items
    for each row
    execute function public.vault_items_touch_updated_at();

-- Lock the table down: only the service role (used by this server) may touch it.
alter table public.vault_items enable row level security;

revoke all on public.vault_items from anon;
revoke all on public.vault_items from authenticated;
grant all on public.vault_items to service_role;
