// SPDX-License-Identifier: MIT
import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { pcmBytes, waveFile } from '../web/core/audio.mjs';

// Native Android builds use the system document picker. Keep the CDP route
// for older WebView builds, and generate the same WAV for native UI tests.
if (process.argv[2] === '--wav') {
  assert(process.argv[3], 'Provide an output path for the Robot 36 sample');
  await writeFile(process.argv[3], Buffer.from(await robot36().arrayBuffer()));
  process.exit(0);
}

const { chromium } = process.env.K10_PLAYWRIGHT
  ? await import(pathToFileURL(process.env.K10_PLAYWRIGHT))
  : await import('playwright');
const cdp = process.argv[2] ?? 'http://127.0.0.1:9227';
const browser = await chromium.connectOverCDP(cdp, { isLocal: true, noDefaults: true });
const page = browser.contexts().flatMap(context => context.pages()).find(p => p.url().startsWith('https://appassets.androidplatform.net/'));
assert.ok(page, 'Open the debug APK and forward the workbench WebView CDP socket');
const errors = [];
page.on('pageerror', error => errors.push(error.message));

function robot36() {
  const samples = [];
  let phase = 0;
  // Synthetic data signal with a VIS header followed by grey luminance bands.
  function tone(hz, ms) {
    for (let i = 0; i < Math.round(ms * 8); i++) {
      samples.push(Math.round(18000 * Math.sin(phase)));
      phase = (phase + 2 * Math.PI * hz / 8000) % (2 * Math.PI);
    }
  }
  tone(1900, 300);
  tone(1200, 10);
  tone(1900, 300);
  tone(1200, 30);
  for (let i = 0; i < 7; i++) tone(8 >> i & 1 ? 1100 : 1300, 30);
  tone(1100, 30);
  tone(1200, 30);
  for (let line = 0; line < 240; line++) {
    tone(1200, 9);
    tone(1500, 3);
    for (const hz of [1560, 1800, 2060, 2240]) tone(hz, 22);
    tone(line & 1 ? 2300 : 1500, 4.5);
    tone(1900, 1.5);
    tone(1900, 44);
  }
  tone(1900, 180);
  return waveFile([pcmBytes(Int16Array.from(samples))], samples.length);
}

try {
  await page.reload();
  await page.locator('#sstv-import').waitFor();
  const wave = await robot36().arrayBuffer();
  await page.locator('#sstv-import').setInputFiles({
    name: 'robot36-test.wav', mimeType: 'audio/wav', buffer: Buffer.from(wave),
  });
  await page.waitForFunction(() => {
    const image = document.querySelector('#sstv-image');
    return !image.hidden && image.complete && image.naturalWidth === 320 && image.naturalHeight === 240;
  }, null, {timeout:30000});
  assert.match(await page.locator('#sstv-note').innerText(), /Robot 36/);
  assert.deepEqual(errors, []);
  console.log('Android APK: imported 8 kHz Robot 36 WAV, native SSTV decoded 320 × 240 PNG');
} finally {
  await browser.close();
}
