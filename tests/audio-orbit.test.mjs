// SPDX-License-Identifier: MIT
import test from 'node:test';
import assert from 'node:assert/strict';
import { decodeAudio, RadioAudio } from '../web/core/audio.mjs';
import { canTrackEpoch, lookAngle, parseOrbit, predictPasses } from '../web/core/orbit.mjs';
import { buildTune, parseLiveStatus } from '../web/protocol/live.mjs';
import { channelCsv } from '../web/channels-panel.mjs';
import { editChannel,channelSettings } from '../web/protocol/radio.mjs';

test('ADPCM uses low nibble first and keeps frames independent', () => {
  const payload = new Uint8Array(165);
  payload[5] = 0x87;
  const frame = decodeAudio(payload);
  assert.deepEqual([...frame.samples.slice(0, 3)], [11, 9, 10]);
  payload[4] = 89;
  assert.equal(decodeAudio(payload), null);
  assert.equal(decodeAudio(payload.subarray(0, 164)), null);
});

test('squelch-split WAV and sequence wrap remain exact', async () => {
  const saved = [];
  const engine = new RadioAudio({ sink: { push() {}, clear() {} }, onRecording: clip => saved.push(clip) });
  engine.autoRecord = true;
  engine.start();
  const status = new Uint8Array(12), data = new Uint8Array(165);
  status[0] = 1;
  engine.feed(0x07e2, status);
  for (const seq of [255, 0, 0, 2]) {
    data[0] = seq;
    engine.feed(0x07e6, data);
  }
  assert.equal(engine.lost, 1);
  assert.equal(engine.received, 3);
  status[0] = 0;
  engine.feed(0x07e2, status);
  assert.equal(saved.length, 1);
  const dataWav = await saved[0].blob.arrayBuffer();
  const header = new DataView(dataWav);
  assert.equal(header.getUint32(24, true), 8000);
  assert.equal(header.getUint32(40, true), 2560);
  assert.equal(saved[0].seconds, .16);
  engine.stop();
  assert.equal(saved.length, 1);
});

test('channel edits preserve bytes outside user fields', () => {
  const raw = Uint8Array.from({ length:64 }, (_, i) => i);
  const next = editChannel(raw, { name: '中文信道', aprs: 1 });
  assert.deepEqual(next.slice(0, 24), raw.slice(0, 24));
  assert.deepEqual(next.slice(40, 61), raw.slice(40, 61));
  assert.deepEqual(next.slice(62), raw.slice(62));
  assert.throws(() => editChannel(raw, { name: '无法编码🙂' }), /GB2312/);
  assert.throws(() => editChannel(raw, { frequency:145500003 }), /10 Hz/);
  assert.throws(() => editChannel(raw, { reserved: 4 }), /设置无效/);
  assert.match(channelCsv([{ number:1, name:'=SUM(1,2)', frequency:145500000, aprs:true }]), /"'=SUM\(1,2\)"/);
});

test('status reverses RX and TX on the reverse bit, and validates GPS', () => {
  const raw = new Uint8Array(96), fields = new DataView(raw.buffer);
  raw[0] = 1;
  raw[3] = 15;
  raw[16] = 83;
  raw[17] = 87;
  fields.setUint32(20, 31120000, true);
  fields.setUint32(24, 121300000, true);
  fields.setInt32(28, -13, true);
  fields.setUint32(32, 14550000, true);
  fields.setUint32(36, 14570000, true);
  raw[47] = 2;
  const status = parseLiveStatus(raw);
  assert.deepEqual(status.gps.position, { latitude: -31.2, longitude: -121.5, altitude: -13 });
  assert.equal(status.sides[0].rx, 145700000);
  assert.equal(status.sides[0].tx, 145500000);
  raw[3] = 12;
  assert.equal(parseLiveStatus(raw).gps.position, null);
  assert.equal(buildTune({ hz: 145500000, side: 1 })[14], 255);
  assert.throws(() => buildTune({ hz: 145500001, side: 1 }), /10 Hz/);
});

// Fixed OMM values used only to exercise the calculator.
const elements = {
  NORAD_CAT_ID: 25544, EPOCH: '2026-12-26T00:00:00.000', MEAN_MOTION: 15.49,
  ECCENTRICITY: .00052, INCLINATION: 51.64, RA_OF_ASC_NODE: 40,
  ARG_OF_PERICENTER: 14, MEAN_ANOMALY: 190, BSTAR: .0002, MEAN_MOTION_DOT: .000009, MEAN_MOTION_DDOT: 0,
};
test('SGP4 uses UTC epoch, detects horizons and yields 10 Hz Doppler', () => {
  const orbit = parseOrbit(JSON.stringify([elements]), 25544);
  const start = Date.parse(elements.EPOCH + 'Z'), observer = { lat:31.2, lon:121.5, alt:12 };
  assert.equal(canTrackEpoch(orbit.epoch, start + 2 * 86400000), true);
  assert.equal(canTrackEpoch(orbit.epoch, start + 8 * 86400000), false);
  const nominal = 437800000;
  const look = lookAngle(orbit, observer, start, nominal);
  assert.ok(look.azimuth >= 0 && look.azimuth < 360);
  assert.ok(look.elevation >= -90 && look.elevation <= 90);
  assert.equal(look.frequency % 10, 0);
  assert.ok(Math.abs(look.frequency - nominal) < 15000);
  const passes = predictPasses(orbit, observer, start, nominal);
  assert.ok(passes.length >= 3 && passes.length <= 5);
  for (const pass of passes) {
    assert.ok(pass.rise < pass.set);
    assert.ok(Math.abs(lookAngle(orbit, observer, pass.rise, nominal).elevation) < .25);
    assert.ok(Math.abs(lookAngle(orbit, observer, pass.set, nominal).elevation) < .25);
  }
  assert.throws(() => parseOrbit(JSON.stringify(elements), 26000), /轨道/);
  assert.throws(() => parseOrbit('1 25544U 98067A\n2 25544', 25544), /校验/);
});

test('GB2312 channel field is exactly 16 bytes with no bleed into tone data',()=>{
  const base=new Uint8Array(64).fill(85);
  for(const name of ['八字中文频道测试','A一二三四五六七B','ABCDEFGHIJKLMNOP']) {
    const full=editChannel(base,{name});
    assert.equal(channelSettings(full).name,name);
    assert.deepEqual(full.slice(40),base.slice(40));
    assert.ok(editChannel(full,{name:'短'}).slice(26,40).every(x=>x===0));
    assert.throws(()=>editChannel(full,{name:name+'1'}),/16 字节/);
    const status=new Uint8Array(96).fill(65);
    status[0]=1;status[1]=0;status[10]=0;
    status.set(full.slice(24,34),48);
    status.set(full.slice(24,34),80);
    for(const side of parseLiveStatus(status).sides) assert.ok(name.startsWith(side.name));
  }
});
