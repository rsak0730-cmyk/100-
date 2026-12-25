#!/usr/bin/env node
/**
 * Generates TG_SESSION_STRING (a StringSession) for the MTProto user account
 * that will own the private channel.
 *
 *   npm run generate-session
 *
 * The script asks for TG_API_ID / TG_API_HASH (or reads them from .env),
 * the phone number, the login code Telegram sends, and the 2FA password if
 * the account has one. Nothing is written to disk: the resulting string is
 * printed once so it can be pasted into Render's environment variables.
 */
import 'dotenv/config';
import readline from 'node:readline/promises';
import { stdin as input, stdout as output } from 'node:process';

const rl = readline.createInterface({ input, output });

async function ask(question, { fallback } = {}) {
  const answer = (await rl.question(question)).trim();
  return answer || fallback || '';
}

async function askSecret(question) {
  // Fall back to a normal prompt when the terminal cannot hide input.
  const { stdin } = process;
  if (!stdin.isTTY) return ask(question);

  output.write(question);
  stdin.setRawMode(true);
  stdin.resume();
  stdin.setEncoding('utf8');

  return new Promise((resolve) => {
    let value = '';
    const onData = (char) => {
      if (char === '\r' || char === '\n') {
        stdin.setRawMode(false);
        stdin.pause();
        stdin.removeListener('data', onData);
        output.write('\n');
        resolve(value);
        return;
      }
      if (char === '\u0003') {
        // Ctrl+C
        stdin.setRawMode(false);
        stdin.pause();
        output.write('\n');
        process.exit(1);
      }
      if (char === '\u007f') {
        value = value.slice(0, -1);
        return;
      }
      value += char;
    };
    stdin.on('data', onData);
  });
}

async function main() {
  const { TelegramClient } = await import('teleproto');
  const { StringSession } = await import('teleproto/sessions');

  const apiIdRaw = await ask('TG_API_ID (from my.telegram.org): ', {
    fallback: process.env.TG_API_ID,
  });
  const apiHash = await ask('TG_API_HASH: ', { fallback: process.env.TG_API_HASH });
  const apiId = Number.parseInt(apiIdRaw, 10);

  if (!Number.isInteger(apiId) || apiId <= 0) throw new Error('TG_API_ID must be a number');
  if (!apiHash || apiHash.length < 16) throw new Error('TG_API_HASH is invalid');

  const client = new TelegramClient(new StringSession(''), apiId, apiHash, {
    connectionRetries: 3,
  });

  console.log('\nConnecting to Telegram...');
  await client.connect();
  console.log('Connected.');

  await client.start({
    phoneNumber: async () => ask('Phone number (international format, e.g. +919812345678): '),
    password: async () => askSecret('2FA password (leave empty if none): '),
    phoneCode: async () => ask('Login code Telegram just sent you: '),
    onError: async (error) => {
      console.error('Login error:', error.message);
      return false; // stop the sign-in loop; the user can re-run the script
    },
  });

  const me = await client.getMe();
  const sessionString = client.session.save();

  console.log('\n==============================================================');
  console.log(' Logged in as:', [me.firstName, me.lastName].filter(Boolean).join(' ') || me.username);
  console.log(' User id     :', me.id?.toString?.() ?? me.id);
  console.log('==============================================================');
  console.log('\nTG_SESSION_STRING (store it as a Render secret, never commit it):\n');
  console.log(sessionString);
  console.log('\nThen run `npm run resolve-channel -- <channel>` to obtain TG_CHANNEL_ID.\n');

  await client.disconnect();
  rl.close();
}

main()
  .catch((error) => {
    console.error('\nSession generation failed:', error.message);
    rl.close();
    process.exit(1);
  });
