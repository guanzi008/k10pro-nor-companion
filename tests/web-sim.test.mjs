// SPDX-License-Identifier: MIT
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const site = resolve(process.argv[2] ?? 'web');
const firmware = await readFile(resolve(site, 'sim/generated/farad-k10pro.bin'));
const { instance: { exports: sim } } = await WebAssembly.instantiate(await readFile(resolve(site, 'sim/farad_emu.wasm')));

assert.equal(sim.sim_reserve(firmware.byteLength, 0), 1);
new Uint8Array(sim.memory.buffer, sim.sim_firmware_ptr(), firmware.byteLength).set(firmware);
assert.equal(sim.sim_boot(), 1);

function advance(milliseconds) {
  const end = sim.sim_time_ms() + milliseconds;
  for (let i = 0; i < milliseconds && sim.sim_time_ms() < end; i++) sim.sim_step(4000);
  assert.ok(sim.sim_time_ms() >= end, 'simulated clock advances');
  assert.equal(sim.sim_status() & 4, 0, 'firmware remains out of HardFault');
}

function screen() {
  return new Uint8Array(sim.memory.buffer, sim.sim_lcd_ptr(), 1024).slice();
}

advance(800);
assert.equal(sim.sim_status() & 3, 3, 'radio powers on and enables the display');
const idle = screen();
assert.ok(idle.some(Boolean), 'firmware has drawn on the LCD');

sim.sim_key(6, true);
advance(150);
sim.sim_key(6, false);
advance(350);
assert.notDeepEqual(screen(), idle, 'physical direction key changes the live LCD');
console.log('Farad UV-K10 Pro boots and responds to a key in WebAssembly');
