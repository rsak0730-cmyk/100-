/**
 * Every real upload died inside teleproto with
 * "Cannot cast undefined to any kind of undefined". Even getEntity(-100585...)
 * threw it: the channel id is too large for the library's plain-number handling
 * and a session restored from TG_SESSION_STRING has no entity cache. The gateway
 * now finds the channel in the account's dialogs (full entities), falls back to a
 * BigInt lookup, and passes the entity itself to every Telegram call.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { TelegramGateway } from '../src/telegram/TelegramGateway.js';

const CHANNEL = Object.freeze({ kind: 'id', value: -1005851023136, display: '-1005851023136' });
const ENTITY = Object.freeze({ className: 'Channel', id: 5851023136n, accessHash: 1n });
const OTHER = Object.freeze({ className: 'Channel', id: 42n, accessHash: 2n });

/**
 * A client shaped like the real failure: getEntity rejects plain numbers (as
 * teleproto does for large ids) and only the dialog list knows the channel.
 */
function makeClient({ dialogs = [{ entity: OTHER }, { entity: ENTITY }], acceptBigInt = false } = {}) {
  const calls = { getEntity: [], getDialogs: 0, deleteMessages: [], getMessages: [] };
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
      if (acceptBigInt && typeof ref === 'bigint') return ENTITY;
      throw new Error('Cannot cast undefined to any kind of undefined');
    },
    async getDialogs() {
      calls.getDialogs += 1;
      return dialogs;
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
  test('the channel is found in the dialog list without ever passing the bare number', async () => {
    const client = makeClient();
    const gateway = gatewayFor(client);

    const first = await gateway.resolveEntity(CHANNEL);
    const second = await gateway.resolveEntity(CHANNEL);

    assert.equal(first, ENTITY);
    assert.equal(second, ENTITY);
    assert.equal(client.calls.getDialogs, 1, 'dialogs are loaded once, then cached');
    assert.equal(client.calls.getEntity.length, 0, 'getEntity is never needed when the dialog list has it');
  });

  test('falls back to a BigInt lookup when the dialog list does not contain the channel', async () => {
    const client = makeClient({ dialogs: [{ entity: OTHER }], acceptBigInt: true });
    const gateway = gatewayFor(client);

    const entity = await gateway.resolveEntity(CHANNEL);

    assert.equal(entity, ENTITY);
    assert.equal(typeof client.calls.getEntity[0], 'bigint');
    assert.equal(client.calls.getEntity[0], -1005851023136n);
  });

  test('deleteMessages and getMessages receive the entity, never the bare number', async () => {
    const client = makeClient();
    const gateway = gatewayFor(client);

    await gateway.deleteMessages([10, 11]);
    await gateway.getMessagesByIds([10]);

    assert.equal(client.calls.deleteMessages[0].peer, ENTITY);
    assert.equal(client.calls.getMessages[0].peer, ENTITY);
  });

  test('a channel the account cannot see fails with an actionable probe error', async () => {
    const client = makeClient({ dialogs: [{ entity: OTHER }] });
    const gateway = gatewayFor(client);

    await assert.rejects(() => gateway.probe(), /CHANNEL_INVALID/);
  });

  test('a healthy probe reports the channel', async () => {
    const gateway = gatewayFor(makeClient());

    const result = await gateway.probe();
    assert.equal(result.channel, '-1005851023136');
  });

  test('a client with no entity lookup keeps the old behaviour', async () => {
    const gateway = gatewayFor({ connected: true, async connect() {}, async checkAuthorization() { return true; } });

    assert.equal(await gateway.resolveEntity(CHANNEL), CHANNEL.value);
  });
});
