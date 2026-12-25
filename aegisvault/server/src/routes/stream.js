/**
 * GET /stream/:messageId
 *
 * Serves the encrypted Telegram document with full HTTP Range support so that
 * ExoPlayer can seek without downloading the whole blob:
 *
 *   GET /stream/12345                       -> 200 (whole file)
 *   GET /stream/12345   Range: bytes=0-1023 -> 206 Partial Content
 *   GET /stream/12345   Range: bytes=5000-  -> 206 from 5000 to EOF
 *   GET /stream/12345   Range: bytes=-4096  -> 206 last 4096 bytes
 *   GET /stream/12345   HEAD                 -> 200 + lengths, no body
 *
 * Bytes are pulled from Telegram in 1 MiB chunks, so RAM stays flat even for
 * multi-gigabyte videos.
 */
import { Router } from 'express';
import { logger, errorContext } from '../lib/logger.js';
import { HttpError, gone } from '../lib/errors.js';
import { contentRange, parseRangeHeader, unsatisfiedRange } from '../lib/range.js';
import { normaliseMessageId } from '../lib/validation.js';
import { ConcurrencyGate } from '../lib/async.js';

const log = logger.child({ mod: 'stream' });

export function createStreamRouter({ store, gateway, config }) {
  const router = Router();
  const gate = new ConcurrencyGate(config.limits.maxConcurrentStreams, {
    queueTimeoutMs: config.limits.streamQueueTimeoutMs,
    name: 'stream',
  });

  /**
   * Looks up the metadata row for a Telegram message id so the response can
   * carry the plaintext mime type (needed by ExoPlayer) and the row id.
   * A missing row is not an error: the blob can still be streamed.
   */
  const findItemByMessageId = async (messageId, { itemId, channelId } = {}) => {
    // The client addresses each part by (item_id, channel_id, message_id):
    // Telegram ids repeat across channels, so an exact item/channel match
    // must win over a bare message-id scan. Legacy clients send neither and
    // keep the old behaviour.
    if (itemId && typeof store.getById === 'function') {
      const byId = await store.getById(itemId).catch(() => null);
      if (
        byId &&
        (Number(byId.tg_message_id) === messageId ||
          (byId.thumb_message_id != null && Number(byId.thumb_message_id) === messageId))
      ) {
        return byId;
      }
    }
    if (typeof store.getByTelegramMessageId !== 'function') return null;
    return store.getByTelegramMessageId(messageId, channelId);
  };

  async function handle(req, res) {
    const messageId = normaliseMessageId(req.params.messageId);
    const headOnly = req.method === 'HEAD';
    const itemId = typeof req.query.item_id === 'string' ? req.query.item_id : undefined;
    const channelId = typeof req.query.channel_id === 'string' ? req.query.channel_id : undefined;

    let item = null;
    try {
      item = await findItemByMessageId(messageId, { itemId, channelId });
    } catch (error) {
      log.warn('metadata lookup failed, continuing with raw message id', errorContext(error));
    }

    // Items can live in non-primary channels; asking Telegram in the wrong
    // channel used to report live files as deleted (B3) — and the row was
    // then dropped too, orphaning the pointer for good. Resolve the item's
    // own channel first.
    const channelRef =
      item && typeof gateway.channelForItem === 'function'
        ? gateway.channelForItem(item.channel_id)
        : channelId && typeof gateway.channelForItem === 'function'
          ? gateway.channelForItem(channelId)
          : undefined;

    let located;
    try {
      located = await gateway.getDocumentLocation(messageId, channelRef);
    } catch (error) {
      // The message was deleted from the Telegram channel (the Telegram app, a cleanup
      // bot...). Say so with a status the app can act on — but do NOT drop the
      // metadata row here: a lookup miss can also be a channel/config
      // hiccup, and the row is the user's only pointer to the file. The
      // reconcile route (presence-checked, all-gone-refusing) owns deletion.
      if (/Telegram message \d+ not found/i.test(error?.message ?? '')) {
        log.warn('stream: message not found in its channel', {
          messageId,
          itemId: item?.id ?? null,
          channel: channelRef?.display ?? 'primary',
        });
        throw gone('This file no longer exists in the Telegram channel', {
          code: 'MESSAGE_GONE',
          tgMessageId: messageId,
        });
      }
      throw error;
    }
    const { document, location } = located;
    const size = Number(document.size);
    if (!Number.isSafeInteger(size) || size <= 0) {
      throw new HttpError(500, `Telegram document ${messageId} reports size ${document.size}`);
    }

    // `document.id` is a BigInteger with a custom toString(); normalise it so
    // the header can never contain control characters.
    const documentIdToken = String(document.id ?? '')
      .replace(/[^0-9a-zA-Z_-]/g, '')
      .slice(0, 32) || 'doc';
    const etag = `"tg-${messageId}-${documentIdToken}-${size}"`;
    const lastModified = new Date(Number(document.date) * 1000).toUTCString();
    const mimeType = item?.mime_type || 'application/octet-stream';

    res.set('Accept-Ranges', 'bytes');
    res.set('Content-Type', mimeType);
    res.set('ETag', etag);
    res.set('Last-Modified', lastModified);
    res.set('Cache-Control', 'private, max-age=0, must-revalidate');
    res.set('X-Vault-Item-Id', item?.id ?? '');
    if (item?.encrypted_name) res.set('X-Vault-Encrypted-Name', encodeURIComponent(item.encrypted_name));
    if (item?.iv_hex) res.set('X-Vault-Iv-Hex', item.iv_hex);

    if (req.get('if-none-match') === etag) {
      res.status(304).end();
      return;
    }

    const parsed = parseRangeHeader(req.get('range'), size);
    if (parsed?.unsatisfiable) {
      res.set('Content-Range', unsatisfiedRange(size));
      res.status(416).end();
      return;
    }

    const start = parsed ? parsed.start : 0;
    const end = parsed ? parsed.end : size - 1;
    const length = end - start + 1;

    res.set('Content-Length', String(length));
    if (parsed) res.set('Content-Range', contentRange(start, end, size));
    res.status(parsed ? 206 : 200);

    if (headOnly) {
      res.end();
      return;
    }

    const abort = new AbortController();
    const onClose = () => {
      if (!res.writableEnded) abort.abort();
    };
    res.on('close', onClose);
    req.on('aborted', onClose);

    let bytesSent = 0;
    try {
      await gate.run(async () => {
        if (abort.signal.aborted) return;
        // `await` is required: in production `gateway` is the lazy proxy, whose methods
        // all return a Promise, and `for await` over a Promise throws "iterator is
        // not async iterable" (every stream, thumbnail and download was a 500).
        // Awaiting a real async generator just returns the same generator, so this
        // is also correct for a plain gateway.
        const iterator = await gateway.iterRange(
          { location, size, messageId },
          start,
          end + 1,
          { signal: abort.signal, channelRef },
        );
        try {
          for await (const chunk of iterator) {
            if (abort.signal.aborted || res.destroyed) break;
            bytesSent += chunk.length;
            if (!res.write(chunk)) {
              await new Promise((resolve) => {
                const done = () => {
                  res.off('drain', done);
                  res.off('close', done);
                  resolve();
                };
                res.once('drain', done);
                res.once('close', done);
              });
            }
          }
        } finally {
          // Closing the generator runs TelegramGateway.iterRange's own
          // `finally`, which calls `iterator.return()` on the teleproto
          // download. Without this an ExoPlayer seek would leave the previous
          // MTProto download alive, and a seek-heavy session would exhaust
          // Render's 512 MB with orphaned 1 MiB chunks.
          if (typeof iterator.return === 'function') {
            await Promise.resolve(iterator.return()).catch(() => {});
          }
        }
      });
      res.end();
      log.debug('stream complete', { messageId, start, end, bytesSent });
    } catch (error) {
      if (abort.signal.aborted || res.destroyed) {
        log.debug('stream aborted by client', { messageId, bytesSent });
        return;
      }
      if (error?.code === 'GATE_TIMEOUT') {
        throw new HttpError(429, 'Too many concurrent streams, retry shortly', {
          retryAfter: Math.ceil(config.limits.streamQueueTimeoutMs / 1000),
        });
      }
      throw error;
    } finally {
      res.off('close', onClose);
      req.off('aborted', onClose);
    }
  }

  router.get('/:messageId', (req, res, next) => {
    handle(req, res).catch(next);
  });

  router.head('/:messageId', (req, res, next) => {
    handle(req, res).catch(next);
  });

  // Handy for debugging: report how a Range would be resolved without
  // touching Telegram's download path.
  router.get('/:messageId/describe', async (req, res, next) => {
    try {
      const messageId = normaliseMessageId(req.params.messageId);
      const itemId = typeof req.query.item_id === 'string' ? req.query.item_id : undefined;
      const channelId = typeof req.query.channel_id === 'string' ? req.query.channel_id : undefined;
      const item = await findItemByMessageId(messageId, { itemId, channelId }).catch(() => null);
      const channelRef =
        item && typeof gateway.channelForItem === 'function'
          ? gateway.channelForItem(item.channel_id)
          : channelId && typeof gateway.channelForItem === 'function'
            ? gateway.channelForItem(channelId)
            : undefined;
      const { document } = await gateway.getDocumentLocation(messageId, channelRef);
      const size = Number(document.size);
      const parsed = parseRangeHeader(req.get('range'), size);
      res.json({
        messageId,
        size,
        requestedRange: req.get('range') ?? null,
        resolved: parsed
          ? parsed.unsatisfiable
            ? { status: 416, contentRange: unsatisfiedRange(size) }
            : {
                status: 206,
                start: parsed.start,
                end: parsed.end,
                length: parsed.end - parsed.start + 1,
                contentRange: contentRange(parsed.start, parsed.end, size),
              }
          : { status: 200, length: size },
      });
    } catch (error) {
      next(error);
    }
  });

  return router;
}
