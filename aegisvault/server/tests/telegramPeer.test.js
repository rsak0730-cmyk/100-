/**
 * The first real upload died inside teleproto with
 * "Cannot cast undefined to any kind of undefined" because the gateway handed it
 * a bare -100... number and a session restored from TG_SESSION_STRING has no
 * entity cache to look it up in. The gateway now resolves the channel to a real
 * entity first (loading the dialog list if needed) and passes that.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { TelegramGateway } from '../src/telegram/TelegramGateway.js';

const CHANNEL = Object.freeze({ kind: 'id', value: -1005851023136, display: '-1005851023136' });
const ENTITY = Object.freeze({ className: 'Channel', id: 5851023136, accessHash: 'abc' });

/** A client whose entity cache is empty until the dialog list has been loaded. */
function makeClient({ knowsChannel = true } = {}) {
  const calls = { getEntity: [], getDialogs: 0, deleteMessages: [], getMessages: [] };
  let cacheWarm = false;
  return {
    calls,
    connected: true,
    async connect() {},
    async checkAuthorization() {
      return true;
    },
    async getMe() {
      return { id: 1 };
    },
    async getEntity(ref) {
      calls.getEntity.push(ref);
      if (!cacheWarm) throw new Error('Could not find the input entity for -1005851023136');
      if (!knowsChannel) throw Object.assign(new Error('x'), { errorMessage: 'CHANNEL_INVALID' });
      return ENTITY;
    },
    async getDialogs() {
      calls.getDialogs += 1;
      cacheWarm = true;
      return [];
    },
    async deleteMessages(peer, ids) {
      calls.deleteMessages.push({ peer, ids });
      return [{ ptsCount: ids.length }];
    },
    async getMessages(peer, opts) {
      calls.getMessages.push({ peer, opts });
      return opts.ids.map((id) => ({ id }));
    },
  };
}

function gatewayFor(client) {
  return new TelegramGateway({ client, channel: CHANNEL, writeGapMs: 0 });
}

describe('channel entity resolution', () => {
  test('an empty entity cache is filled from the dialog list, once', async () => {
    const client = makeClient();
    const gateway = gatewayFor(client);

    const first = await gateway.resolveEntity(CHANNEL);
    const second = await gateway.resolveEntity(CHANNEL);

    assert.equal(first, ENTITY);
    assert.equal(second, ENTITY);
    assert.equal(client.calls.getDialogs, 1, 'dialogs are loaded once, then cached');
    assert.equal(client.calls.getEntity.length, 2, 'one failed lookup, one retry; later calls hit the cache');
  });

  test('deleteMessages and getMessages receive the entity, never the bare number', async () => {
    const client = makeClient();
    const gateway = gatewayFor(client);

    await gateway.deleteMessages([10, 11]);
    await gateway.getMessagesByIds([10]);

    assert.equal(client.calls.deleteMessages[0].peer, ENTITY);
    assert.equal(client.calls.getMessages[0].peer, ENTITY);
    assert.notEqual(typeof client.calls.deleteMessages[0].peer, 'number');
  });

  test('a channel the account cannot see fails with an actionable probe error', async () => {
    const client = makeClient({ knowsChannel: false });
    const gateway = gatewayFor(client);

    await assert.rejects(() => gateway.probe(), /CHANNEL_INVALID/);
  });

  test('a healthy probe reports the channel', async () => {
    const client = makeClient();
    const gateway = gatewayFor(client);

    const result = await gateway.probe();
    assert.equal(result.channel, '-1005851023136');
  });
});
