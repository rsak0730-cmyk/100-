/**
 * In-memory stand-in for the teleproto client.
 *
 * Documents are stored as Buffers keyed by message id, which lets the tests
 * exercise the real range-splitting logic in TelegramGateway.iterRange without
 * speaking MTProto.
 */
import { EventEmitter } from 'node:events';
import { TelegramGateway } from '../../src/telegram/TelegramGateway.js';

export class FakeTelegramClient extends EventEmitter {
  constructor() {
    super();
    this.connected = false;
    this.documents = new Map();
    this.deleted = [];
    this.nextId = 1000;
    this.uploadCalls = [];
    this.failUpload = null;
  }

  async connect() {
    this.connected = true;
  }

  async disconnect() {
    this.connected = false;
  }

  async checkAuthorization() {
    return true;
  }

  async getMe() {
    return { id: 1, username: 'tester' };
  }

  /** Stores a buffer and returns a Telegram-like message id. */
  putDocument(buffer, { mimeType = 'application/octet-stream', caption = '' } = {}) {
    const id = this.nextId;
    this.nextId += 1;
    // Telegram document ids are 64-bit; keep a stable 8-byte marker per id.
    const docId = Buffer.alloc(8);
    docId.writeBigUInt64BE(BigInt(id));
    this.documents.set(id, { buffer, mimeType, docId, caption });
    return id;
  }

  async getMessages(entity, { ids, limit } = {}) {
    if (!ids) {
      // History scan (newest first), used by the backup index look-up.
      const all = [...this.documents.entries()].sort((a, b) => b[0] - a[0]);
      return all.slice(0, limit ?? 100).map(([id, doc]) => ({
        id,
        message: doc.caption ?? '',
        document: {
          id: doc.docId,
          accessHash: 1n,
          fileReference: Buffer.from('ref'),
          size: doc.buffer.length,
          dcId: 2,
        },
      }));
    }
    return ids.map((id) => {
      const doc = this.documents.get(id);
      if (!doc) return null;
      return {
        id,
        media: {},
        document: {
          id: doc.docId,
          accessHash: 1n,
          fileReference: Buffer.from('ref'),
          size: doc.buffer.length,
          dcId: 2,
          date: Math.floor(Date.now() / 1000),
          mimeType: doc.mimeType,
        },
      };
    });
  }

  async sendFile(entity, params) {
    if (this.failUpload) throw this.failUpload;
    const fs = await import('node:fs/promises');
    const buffer = await fs.readFile(params.file.path);
    this.uploadCalls.push({
      entity,
      size: buffer.length,
      forceDocument: params.forceDocument,
      caption: params.caption,
      fileName: params.file.name,
    });
    if (params.forceDocument !== true) throw new Error('tests expect forceDocument: true');
    const id = this.putDocument(buffer, { caption: params.caption ?? '' });
    return { id, document: { size: buffer.length } };
  }

  async deleteMessages(entity, ids) {
    this.deleted.push(...ids);
    for (const id of ids) this.documents.delete(id);
    return [{ pts: 1, ptsCount: 1 }];
  }

  async *iterDownload(location, { offset = 0, limit, requestSize = 524288 }) {
    const doc = [...this.documents.values()].find((entry) =>
      Buffer.compare(entry.docId, Buffer.from(location.id)) === 0,
    );
    if (!doc) throw new Error('document not found');
    const total = doc.buffer.length;
    const end = limit === undefined ? total : Math.min(offset + limit, total);
    let cursor = offset;
    while (cursor < end) {
      const next = Math.min(cursor + requestSize, end);
      yield doc.buffer.subarray(cursor, next);
      cursor = next;
    }
  }
}

export function createFakeGateway() {
  const client = new FakeTelegramClient();
  const gateway = new TelegramGateway({
    client,
    channel: { kind: 'id', value: -1001234567890, display: '-1001234567890' },
    // Small chunk size so multi-chunk paths are exercised by tiny fixtures.
    chunkSize: 4096,
  });
  return { client, gateway };
}
