/**
 * Thin, testable wrapper around a teleproto MTProto client.
 *
 * Responsibilities:
 *  - lazily connect (with a single in-flight connect promise)
 *  - upload encrypted blobs as *documents* (forceDocument) with no compression
 *  - download a byte range of a stored document chunk-by-chunk
 *  - delete both the payload and the thumbnail messages
 *
 * The class takes an injected client factory so unit tests can run without
 * touching the network.
 */
import { logger, errorContext } from '../lib/logger.js';
import { upstream } from '../lib/errors.js';
import { FloodQueue, floodWaitSeconds } from '../lib/floodQueue.js';
import { resolveChannelRef } from './channelRef.js';

const log = logger.child({ mod: 'telegram' });

/** Telegram requires every offset to be a multiple of 4 KiB. */
export const MIN_CHUNK_SIZE = 4096;
/** Whole-megabyte chunking keeps every request "aligned" in teleproto. */
export const STREAM_CHUNK_SIZE = 1024 * 1024;

export function isRpcError(error) {
  return Boolean(
    error &&
      typeof error === 'object' &&
      (typeof error.errorMessage === 'string' || 'errorCode' in error),
  );
}

export function isFloodWait(error) {
  return floodWaitSeconds(error) !== null;
}

export function isFileReferenceExpired(error) {
  const message = error?.errorMessage || error?.message || '';
  return typeof message === 'string' && message.includes('FILE_REFERENCE_EXPIRED');
}

/** Turns Telegram's RPC codes for a bad channel into an actionable sentence. */
export function describeChannelError(error, display) {
  const raw = String(error?.errorMessage || error?.message || error || 'unknown error');
  if (/CHANNEL_INVALID|CHANNEL_PRIVATE|PEER_ID_INVALID|CHAT_ID_INVALID|Could not find the input entity|Could not resolve channel/i.test(raw)) {
    return `CHANNEL_INVALID: TG_CHANNEL_ID (${display}) is not a channel this Telegram account can see. Run \`npm run resolve-channel\` and copy the -100... id.`;
  }
  if (/CHAT_WRITE_FORBIDDEN|CHAT_ADMIN_REQUIRED/i.test(raw)) {
    return `CHAT_WRITE_FORBIDDEN: this Telegram account cannot post in ${display}. Make it an admin with "Post messages".`;
  }
  return `Telegram channel check failed (${display}): ${raw}`;
}

export class TelegramGateway {
  /**
   * @param {object} options
   * @param {object | null} [options.client] ready-made teleproto client (tests)
   * @param {() => Promise<object>} [options.clientFactory] lazy client factory
   * @param {{ value: unknown, display: string }} options.channel
   * @param {number} [options.chunkSize]
   */
  constructor({
    client = null,
    clientFactory = null,
    channel,
    channels = null,
    chunkSize = STREAM_CHUNK_SIZE,
    uploadWorkers = 4,
    writeGapMs = 1200,
    maxConcurrentDownloads = 4,
  }) {
    if (!client && !clientFactory) {
      throw new Error('TelegramGateway requires either `client` or `clientFactory`');
    }
    if (!channel) throw new Error('TelegramGateway requires a channel reference');
    this._client = client;
    this.clientFactory = clientFactory;
    this.channel = channel;
    // Optional router; without it everything uses `channel`.
    this.channels = channels;
    this.chunkSize = chunkSize;
    this.uploadWorkers = uploadWorkers;
    this.connectPromise = null;

    // All Telegram *writes* go through one queue so a bulk upload cannot trip
    // the account's flood limits. Reads (streaming) bypass it deliberately.
    this.writeQueue = new FloodQueue({ minGapMs: writeGapMs });
    this.maxConcurrentDownloads = maxConcurrentDownloads;
    this._activeDownloads = 0;
  }

  /** Resolves the channel a category should be written to. */
  channelFor(category) {
    return this.normalizeRef(this.channels ? this.channels.forCategory(category) : this.channel);
  }

  /**
   * Returns a channel reference in the one shape the gateway understands:
   * `{ kind, value, display }`.
   *
   * The category router is built from the raw config block, whose channel is
   * `{ kind, value, raw }` with no `display`; the gateway's own channel comes from
   * resolveChannelRef and has one. Handing the router's object straight to the
   * upload path gave `display === undefined`, and the lookup then asked Telegram
   * to resolve "undefined". Anything that is not already complete is rebuilt from
   * its `raw` text, and anything unusable falls back to the primary channel.
   */
  normalizeRef(ref) {
    if (ref && ref.display && ref.value !== undefined && ref.value !== null) return ref;
    if (ref?.raw) {
      try {
        return resolveChannelRef(ref.raw);
      } catch (error) {
        log.warn('could not normalise channel reference; using the primary channel', {
          message: error?.message,
        });
      }
    }
    return this.channel;
  }

  /**
   * Resolves a configured channel to a real Telegram entity (with its access hash).
   *
   * Handing teleproto the bare `-100...` number fails: even `getEntity(-100585...)`
   * throws "Cannot cast undefined to any kind of undefined", because the id is
   * larger than the library's plain-number handling and a session restored from
   * TG_SESSION_STRING has no entity cache to look it up in. So the channel is
   * found where Telegram actually lists it: in the account's own dialogs, which
   * come back as full entities. If it is not there, a BigInt lookup is tried,
   * then the raw value. The result is cached and the *entity* is what gets passed
   * to sendFile, getMessages and deleteMessages.
   */
  async resolveEntity(input) {
    const ref = this.normalizeRef(input);
    const key = ref.display;
    const cached = this._entities?.get(key);
    if (cached) return cached;
    // A client without entity lookup (a minimal stand-in) keeps the old behaviour:
    // the library is handed the raw reference and resolves it itself.
    if (typeof this.client.getEntity !== 'function') return ref.value;

    const failures = [];
    let entity = null;
    if (ref.kind === 'id') {
      try {
        entity = await this.findInDialogs(ref);
      } catch (error) {
        failures.push(`dialogs: ${error?.errorMessage || error?.message}`);
      }
    }
    if (!entity) {
      const candidates = ref.kind === 'id' ? [BigInt(ref.value), ref.value] : [ref.value];
      for (const candidate of candidates) {
        try {
          entity = await this.client.getEntity(candidate);
          break;
        } catch (error) {
          failures.push(`${typeof candidate}: ${error?.errorMessage || error?.message}`);
        }
      }
    }
    if (!entity) {
      log.error('could not resolve the Telegram channel', { channel: key, failures });
      throw new Error(`Could not resolve channel ${key} (${failures.join('; ')})`);
    }
    if (!this._entities) this._entities = new Map();
    this._entities.set(key, entity);
    return entity;
  }

  /** Finds a numeric channel id in the account's dialogs; null when absent. */
  async findInDialogs(ref) {
    if (typeof this.client.getDialogs !== 'function') return null;
    const bare = String(ref.value).replace(/^-100/, '').replace(/^-/, '');
    const dialogs = await this.client.getDialogs({ limit: 500 });
    const hit = dialogs.find((dialog) => {
      const entity = dialog?.entity;
      return entity && String(entity.id) === bare;
    });
    return hit?.entity ?? null;
  }

  /**
   * The primary channel reference.
   *
   * A method rather than a property on purpose. Behind lazyDependency every
   * property read becomes an async function, so `gateway.channel.display` was
   * `undefined` and `gateway.channel.value` threw. A method call is awaited and
   * returns the real object.
   */
  primaryChannel() {
    return this.channel;
  }

  /** Most recent messages in the primary channel, newest first (backup lookup). */
  async recentMessages(limit = 200) {
    await this.ensureConnected();
    const peer = await this.resolveEntity(this.channel);
    return this.client.getMessages(peer, { limit });
  }

  /**
   * Which of these message ids still exist, with media, in a channel.
   *
   * Telegram answers getMessages with one entry per id and an empty entry for each one
   * that was deleted, so removals made in the Telegram app are detectable. Read-only.
   *
   * @returns {Promise<Set<number>>}
   */
  async existingMessageIds(ids, channelRef) {
    const wanted = [...new Set(ids.map(Number).filter((id) => Number.isInteger(id) && id > 0))];
    const found = new Set();
    if (wanted.length === 0) return found;
    await this.ensureConnected();
    const peer = await this.resolveEntity(channelRef ?? this.channel);
    for (let index = 0; index < wanted.length; index += 100) {
      const batch = wanted.slice(index, index + 100);
      const messages = await this.client.getMessages(peer, { ids: batch });
      for (const message of messages) {
        // Presence is the liveness signal: getMessages answers with a null /
        // empty entry for deleted ids. Requiring `.media` too misreported
        // live messages whose media shape differed as deleted — which the
        // reconcile route then removed from the metadata store for good.
        if (message && message.id) found.add(Number(message.id));
      }
    }
    return found;
  }

  /** Resolves the channel an existing item lives in, falling back to default. */
  channelForItem(channelId) {
    const resolved = this.channels ? this.channels.byId(channelId) : null;
    return resolved ?? this.channel;
  }

  get client() {
    if (!this._client) {
      throw new Error('Telegram client is not initialised; call ensureConnected() first');
    }
    return this._client;
  }

  get isReady() {
    return Boolean(this._client?.connected);
  }

  /** Builds the client once (if a factory was supplied) and connects once. */
  async ensureConnected() {
    if (this.connectPromise) {
      await this.connectPromise;
      return;
    }
    if (this._client?.connected) return;

    this.connectPromise = (async () => {
      if (!this._client) {
        log.info('creating Telegram client');
        this._client = await this.clientFactory();
      }
      log.info('connecting to Telegram');
      await this._client.connect();
      if (!(await this._client.checkAuthorization())) {
        throw new Error(
          'Telegram session is not authorised. Regenerate TG_SESSION_STRING with `npm run generate-session`.',
        );
      }
      log.info('Telegram connected', { channel: this.channel.display });
    })().finally(() => {
      this.connectPromise = null;
    });

    await this.connectPromise;
  }

  /**
   * Downloads messages by id, preserving order, dropping empties.
   *
   * @param {number[]} ids
   * @param {object} [channelRef] defaults to the primary channel
   */
  async getMessagesByIds(ids, channelRef = this.channel) {
    const wanted = ids.filter((id) => Number.isInteger(id) && id > 0);
    if (wanted.length === 0) return [];
    await this.ensureConnected();
    const peer = await this.resolveEntity(channelRef);
    const messages = await this.client.getMessages(peer, { ids: wanted });
    return messages.filter(Boolean);
  }

  async getMessageById(id, channelRef = this.channel) {
    const [message] = await this.getMessagesByIds([id], channelRef);
    if (!message) {
      throw upstream(`Telegram message ${id} not found in ${channelRef.display}`, {
        tgMessageId: id,
      });
    }
    return message;
  }

  /**
   * Uploads a file already spooled to disk as an uncompressed document.
   *
   * @param {object} options
   * @param {string} options.path absolute path of the file on disk
   * @param {string} options.fileName sanitised display name
   * @param {number} options.size exact byte size
   * @param {string} [options.mimeType]
   * @param {string} [options.caption]
   * @returns {Promise<{messageId: number, size: number}>}
   */
  async uploadDocument({ path, fileName, size, mimeType, caption, channelRef, category }) {
    await this.ensureConnected();
    const target = channelRef ?? this.channelFor(category);
    const { CustomFile } = await import('teleproto/client/uploads');
    const file = new CustomFile(fileName, size, path);
    const peer = await this.resolveEntity(target);

    // Serialised: one upload at a time, 1200 ms apart by default. `workers`
    // parallelises the *chunks of this one file* across the DC, which is a
    // different limit from the per-account write rate the queue protects.
    const message = await this.writeQueue.run(
      () =>
        this.client.sendFile(peer, {
          file,
          caption: caption ?? '',
          // Never let Telegram transcode/re-compress ciphertext, and never let it
          // treat a blob as a photo/video based on its extension.
          forceDocument: true,
          // Explicit size avoids an extra stat and keeps the >10 MB path happy.
          fileSize: size,
          workers: this.uploadWorkers,
        }),
      `upload:${fileName}`,
    );

    if (!message || typeof message.id !== 'number') {
      throw upstream('Telegram accepted the upload but returned no message id');
    }

    const uploaded = message.document ?? message.media?.document;
    const storedSize = uploaded ? Number(uploaded.size) : size;
    log.info('uploaded document', {
      messageId: message.id,
      bytes: storedSize,
      mimeType: mimeType ?? 'n/a',
    });
    return { messageId: message.id, size: storedSize, message };
  }

  /**
   * Loads the InputDocumentFileLocation for a stored document.
   * Re-fetching the message first guarantees a fresh `fileReference`.
   */
  async getDocumentLocation(messageId, channelRef = this.channel) {
    const message = await this.getMessageById(messageId, channelRef);
    const document = message.document ?? message.media?.document;
    if (!document) {
      throw upstream(`Telegram message ${messageId} does not contain a document`, {
        tgMessageId: messageId,
      });
    }
    const { Api } = await import('teleproto');
    const location = new Api.InputDocumentFileLocation({
      id: document.id,
      accessHash: document.accessHash,
      fileReference: document.fileReference,
      thumbSize: '',
    });
    return { document, location, message };
  }

  /**
   * Streams `[start, end)` of a document (end exclusive) as async chunks.
   *
   * Telegram's offsets must be 4 KiB aligned, so the download is started at
   * the aligned floor and the leading bytes are trimmed here. Chunks are
   * never larger than `chunkSize`, so peak RAM stays bounded regardless of
   * the requested range length.
   *
   * @param {{ location: unknown, size: number, messageId: number } | number} target
   *   A document handle from getDocumentLocation(), or a bare Telegram message id
   * @param {number} start inclusive byte offset
   * @param {number} end exclusive byte offset
   * @param {{ signal?: AbortSignal, channelRef?: object }} [options]
   */
  async *iterRange(target, start, end, { signal, channelRef = this.channel } = {}) {
    if (!Number.isInteger(start) || !Number.isInteger(end) || start < 0 || end <= start) {
      throw new RangeError(`Invalid byte range ${start}-${end}`);
    }
    const resolved =
      typeof target === 'number' || typeof target === 'string'
        ? await this.getDocumentLocation(Number(target), channelRef)
        : target;
    const { location, document } = resolved;
    const totalSize =
      resolved.size ??
      Number(document?.size ?? (await this.getMessageById(resolved.messageId)).document?.size);
    if (end > totalSize) {
      throw new RangeError(
        `Range end ${end} exceeds Telegram document size ${totalSize} for message ${resolved.messageId}`,
      );
    }

    const alignedStart = start - (start % MIN_CHUNK_SIZE);
    let skip = start - alignedStart;
    let cursor = alignedStart;

    const iterator = this.client.iterDownload(location, {
      offset: alignedStart,
      limit: end - alignedStart,
      requestSize: this.chunkSize,
      ...(document?.dcId ? { dcId: document.dcId } : {}),
      ...(signal ? { signal } : {}),
    });

    try {
      for await (const rawChunk of iterator) {
        if (signal?.aborted) return;
        let chunk = rawChunk;
        if (skip > 0) {
          if (chunk.length <= skip) {
            skip -= chunk.length;
            continue;
          }
          chunk = chunk.subarray(skip);
          skip = 0;
        }
        // Never emit bytes past the requested end.
        const remaining = end - cursor;
        if (remaining <= 0) return;
        if (chunk.length > remaining) chunk = chunk.subarray(0, remaining);
        cursor += chunk.length;
        if (chunk.length > 0) yield chunk;
        if (cursor >= end) return;
      }
    } finally {
      if (typeof iterator.return === 'function') {
        await iterator.return().catch(() => {});
      }
    }
  }

  /** Fetches an entire document into memory (thumbnails only: keep them small). */
  async downloadBuffer(messageId, { maxBytes = 512 * 1024, channelRef = this.channel } = {}) {
    const { document } = await this.getDocumentLocation(messageId, channelRef);
    const size = Number(document.size);
    if (size > maxBytes) {
      throw upstream(`Thumbnail message ${messageId} is unexpectedly large (${size} bytes)`);
    }
    const parts = [];
    for await (const chunk of this.iterRange(messageId, 0, size, { channelRef })) parts.push(chunk);
    return Buffer.concat(parts);
  }

  /** Deletes messages in the channel, ignoring already-deleted ids. */
  async deleteMessages(ids, channelRef = this.channel) {
    const wanted = ids.filter((id) => Number.isInteger(id) && id > 0);
    if (wanted.length === 0) return { deleted: [] };
    await this.ensureConnected();
    try {
      const peer = await this.resolveEntity(channelRef);
      await this.writeQueue.run(
        () => this.client.deleteMessages(peer, wanted, { revoke: true }),
        `delete:${wanted.length}`,
      );
      log.info('deleted Telegram messages', { ids: wanted, channel: channelRef.display });
      return { deleted: wanted };
    } catch (error) {
      if (isRpcError(error) && /MESSAGE_ID_INVALID|MESSAGE_DELETE_FORBIDDEN/.test(error.errorMessage)) {
        log.warn('Telegram reported missing messages during delete', {
          ids: wanted,
          ...errorContext(error),
        });
        return { deleted: [], skipped: wanted };
      }
      throw upstream('Telegram delete failed', errorContext(error));
    }
  }

  /** Best-effort connectivity probe used by /ping when ?deep=1. */
  async probe() {
    await this.ensureConnected();
    const startedAt = Date.now();
    await this.client.getMe();

    // getMe() only proves the *login* works. A wrong TG_CHANNEL_ID passes that
    // and then fails at sendFile, so resolve the channel here as well and turn
    // Telegram's raw RPC code into something the app can show.
    let entity;
    try {
      entity = await this.resolveEntity(this.channel);
    } catch (error) {
      throw new Error(describeChannelError(error, this.channel.display));
    }

    // Posting rights: only enforced when the client can answer the question
    // and the answer is a clear "no" (broadcast channels need admin rights).
    if (typeof this.client.getPermissions === 'function') {
      try {
        const perms = await this.client.getPermissions(entity, 'me');
        const canPost =
          perms?.isAdmin || perms?.isCreator || perms?.postMessages || perms?.sendMessages;
        if (perms && canPost === false) {
          throw new Error(
            `CHAT_WRITE_FORBIDDEN: this Telegram account cannot post in ${this.channel.display}. Make it an admin with \"Post messages\".`,
          );
        }
      } catch (error) {
        if (/CHAT_WRITE_FORBIDDEN/.test(error?.message ?? '')) throw error;
        log.warn('could not read channel permissions', { message: error?.message });
      }
    }
    return { latencyMs: Date.now() - startedAt, channel: this.channel.display };
  }

  /** Snapshot used by /health without forcing a connection. */
  status() {
    return {
      connected: Boolean(this._client?.connected),
      channel: this.channel.display,
    };
  }

  async close() {
    if (this._client?.connected) await this._client.disconnect();
  }
}
