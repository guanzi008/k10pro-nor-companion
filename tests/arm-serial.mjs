// SPDX-License-Identifier: MIT
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { RadioSession } from '../web/protocol/radio.mjs';
import { ByteQueue } from '../web/protocol/transports.mjs';

const [python, archive, flag] = process.argv.slice(2);
if (!python || !archive) throw new Error('node tests/arm-serial.mjs <python-with-unicorn> <archive>');
const fixture = fileURLToPath(new URL('./arm-serial.py', import.meta.url));

for (const variant of ['main', 'mainDirect']) {
  const receive = new ByteQueue();
  const processFixture = spawn(python, [fixture, archive, variant, ...(flag ? [flag] : [])],
    { stdio: ['pipe', 'pipe', 'inherit'] });
  const lines = createInterface({ input: processFixture.stdout });
  processFixture.on('error', error => receive.close(error));
  processFixture.on('exit', () => receive.close());
  processFixture.stdin.on('error', error => receive.close(error));
  lines.on('line', line => {
    if (line === '-') return;
    const reply = Buffer.from(line, 'hex');
    for (let offset = 0; offset < reply.length; offset += 64) receive.push(reply.subarray(offset, offset + 64));
  });
  const session = new RadioSession({ kind: 'serial',
    protocolProfile: { wireMode: 'xor', responseChecksum: 'placeholder' },
    read: () => receive.read(),
    write: bytes => new Promise((resolve, reject) => processFixture.stdin.write(
      `${Buffer.from(bytes).toString('hex')}\n`, error => error ? reject(error) : resolve())),
    close: () => processFixture.stdin.end(),
  });
  try {
    assert.equal(await session.identify(), '8.01.53');
    assert.equal(session.installerVersion, flag === '--companion' ? 15 : 14);
    const channels = await session.channels(1, 16);
    assert.deepEqual(channels.map(channel => channel.number), Array.from({ length: 16 }, (_, index) => index + 1));
    assert.equal(channels[0].frequency, 435000000);
    assert.equal(channels[15].frequency, 145375000);
    const saved = await session.saveChannel(channels[0], { name:'USB中文' });
    assert.equal(saved.saved, true);
    const [updated] = await session.channels(1, 1);
    assert.equal(updated.name, 'USB中文');
    console.log(`${variant}: 8.01.53, installer protocol ${session.installerVersion}, 16 stock channels, USB write + readback`);
  } finally { session.close(); lines.close(); }
}
