#!/usr/bin/env node
/**
 * Resolves a channel into the marked -100... id used by TG_CHANNEL_ID.
 *
 *   npm run resolve-channel -- @my_private_channel
 *   npm run resolve-channel -- https://t.me/+AbCdEfGhIjK
 *   npm run resolve-channel --            # lists channels the account joined
 *
 * Requires TG_API_ID, TG_API_HASH and TG_SESSION_STRING.
 */
import 'dotenv/config';

async function main() {
  const { TelegramClient } = await import('teleproto');
  const { StringSession } = await import('teleproto/sessions');

  const apiId = Number.parseInt(process.env.TG_API_ID ?? '', 10);
  const apiHash = process.env.TG_API_HASH;
  const session = process.env.TG_SESSION_STRING;

  if (!apiId || !apiHash || !session) {
    throw new Error('TG_API_ID, TG_API_HASH and TG_SESSION_STRING must be set (see .env.example)');
  }

  const target = process.argv.slice(2).join(' ').trim();
  const client = new TelegramClient(new StringSession(session), apiId, apiHash, {
    connectionRetries: 3,
  });
  await client.connect();

  if (!target) {
    console.log('No target given - listing channels this account has joined:\n');
    const dialogs = await client.getDialogs({ limit: 200 });
    for (const dialog of dialogs) {
      if (!dialog.isChannel) continue;
      const marked = dialog.entity?.id ? `-100${dialog.entity.id}` : 'n/a';
      console.log(`${marked.padEnd(20)} ${dialog.title ?? dialog.name ?? '(untitled)'}`);
    }
    await client.disconnect();
    return;
  }

  if (!(await client.checkAuthorization())) {
    throw new Error('Session is not authorised; regenerate TG_SESSION_STRING first');
  }

  // Invite links and usernames both resolve through getEntity.
  const entity = await client.getEntity(target);
  if (!entity || typeof entity.id === 'undefined') {
    throw new Error(`Could not resolve "${target}"`);
  }
  const className = entity.className ?? 'unknown';
  const marked = `-100${entity.id}`;
  console.log('Resolved entity');
  console.log('  type      :', className);
  console.log('  title     :', entity.title ?? entity.username ?? '(untitled)');
  console.log('  TG_CHANNEL_ID =', marked);
  if (className !== 'Channel') {
    console.warn(
      '\nWARNING: this entity is not a Channel. Only channels (private, -100...) are supported.',
    );
  }
  await client.disconnect();
}

main().catch((error) => {
  console.error('Failed:', error.message);
  process.exit(1);
});
