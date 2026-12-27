// SPDX-License-Identifier: MIT
import test from 'node:test';
import assert from 'node:assert/strict';
import { ByteQueue, DEFAULT_K8_BLE_PROFILE, WebSerialTransport, WebUsbTransport } from '../web/protocol/transports.mjs';
import { COMMAND, decodeFrame, encodeFrame, encodeMessage } from '../web/protocol/frame.mjs';
import { RadioSession } from '../web/protocol/radio.mjs';
import { ReportStream, stockReport } from '../web/protocol/report.mjs';
import { encodeText } from '../web/core/encoding.mjs';

test('Web Serial keeps its data streams when adapter control signals are rejected', async () => {
  let closePort;
  const closed = new Promise(resolve => { closePort = resolve; });
  const incoming = Uint8Array.of(0xab, 0xcd);
  const written = [];
  const signals = [];
  const port = {
    open: async () => {},
    async setSignals(value) {
      signals.push(value);
      throw new DOMException('Failed to set control signals.', 'NetworkError');
    },
    readable: new ReadableStream({ start(controller) { controller.enqueue(incoming); } }),
    writable: new WritableStream({ write(value) { written.push(value); } }),
    close: closePort,
  };
  const transport = await new WebSerialTransport(port).open();
  try {
    assert.deepEqual(await transport.read(), incoming);
    await transport.write(incoming);
    assert.deepEqual(written, [incoming]);
  } finally {
    await transport.close();
    await closed;
  }
  assert.deepEqual(signals, [{ requestToSend: false, dataTerminalReady: true }]);
  assert.equal(port.readable.locked, false);
  assert.equal(port.writable.locked, false);
});

test('Web Serial reports disconnection if control signals fail and the streams disappear', async () => {
  let closePort;
  const closed = new Promise(resolve => { closePort = resolve; });
  const port = {
    open: async () => {},
    setSignals: async () => { throw new DOMException('Failed to set control signals.', 'NetworkError'); },
    readable: null,
    writable: null,
    close: closePort,
  };
  const transport = new WebSerialTransport(port);
  await assert.rejects(transport.open(), { code: 'DISCONNECTED' });
  assert.equal(transport.opened, false);
  await closed;
});

function aprs(content) {
  const address = (name, last) => [...name.padEnd(6)].map(char => char.charCodeAt(0) << 1).concat(last ? 0x61 : 0x60);
  return Uint8Array.from([...address('APRS', false), ...address('N0CALL', true), 3, 0xf0, ...content]);
}

function kiss(frame) {
  return Uint8Array.from([0xc0, 0, ...[...frame].flatMap(byte =>
    byte === 0xc0 ? [0xdb, 0xdc] : byte === 0xdb ? [0xdb, 0xdd] : [byte]), 0xc0]);
}

function sentence(body) {
  const checksum = Array.from(body).reduce((sum, char) => sum ^ char.charCodeAt(0), 0);
  return new TextEncoder().encode(`$${body}*${checksum.toString(16).padStart(2, '0')}\r\n`);
}

test('reported AX.25 survives every split and accepted GGA preserves altitude', () => {
  const message = aprs(new Uint8Array([...(new TextEncoder().encode(':N1CALL   :')), 0xd6, 0xd0, 0xce, 0xc4]));
  const position = aprs(new TextEncoder().encode('!3112.34N/12112.34E>Demo/A=001000'));
  const stock = new Uint8Array(132);
  stock[0] = message.length;
  stock.set(message, 4);
  assert.equal(stockReport(stock).message, '中文');
  assert.equal(stockReport(stock.subarray(0, 20)), null);
  const stream = kiss(position);
  const gga = sentence('GNGGA,041550.00,3112.3400,N,12112.3400,E,1,09,1.0,27.8,M,0.0,M,,');
  for (const [mode, data] of [['kiss', stream], ['nmea', gga]]) {
    for (let split = 1; split < data.length; split++) {
      const reports = [];
      const parser = new ReportStream(mode, report => reports.push(report));
      parser.push(data.subarray(0, split));
      parser.push(data.subarray(split));
      assert.equal(reports.length, 1);
      assert.equal(reports[0].altitude, mode === 'kiss' ? 304.8 : 27.8);
      assert.equal(reports[0].latitude.toFixed(4), '31.2057');
    }
  }
});

test('reject corrupt KISS and NMEA and recover at the next frame', () => {
  const reports = [];
  const parser = new ReportStream('kiss', report => reports.push(report));
  parser.push(Uint8Array.of(0xc0, 0, 0xdb, 0x21, 0xc0));
  parser.push(Uint8Array.from([0xc0, 0, ...new Array(270).fill(65), 0xc0]));
  parser.push(kiss(aprs(Uint8Array.of(62, 0xc0, 0xdb))));
  assert.equal(reports.length, 1);
  const gps = new ReportStream('nmea', report => reports.push(report));
  gps.push(sentence('GPRMC,041550.00,V,3112.3400,N,12112.3400,E,,,,,A'));
  gps.push(new TextEncoder().encode('$GPRMC,041550.00,A,3112.3400,N,12112.3400,E,,,,,A*00\r\n'));
  assert.equal(reports.length, 1);
  gps.push(sentence('GPRMC,041550.00,A,3112.3400,N,12112.3400,E,,,,,A'));
  assert.equal(reports.length, 2);
});

function fixture({ kind, version = '8.01.53', locked = 0, protocol = 14 }) {
  const queue = new ByteQueue();
  const requests = [];
  const transport = {
    kind,
    protocolProfile: kind === 'ble' ? DEFAULT_K8_BLE_PROFILE : { wireMode: 'xor', responseChecksum: 'placeholder' },
    read: () => queue.read(),
    close: () => queue.close(),
    async write(data) {
      const message = decodeFrame(data, transport.protocolProfile);
      requests.push(message);
      let payload, reply;
      if (message.command === COMMAND.HELLO) {
        payload = new Uint8Array(52);
        payload.set(new TextEncoder().encode(version));
        payload[16] = locked;
        reply = COMMAND.HELLO_REPLY;
      } else if (message.command === 0x4b80) {
        payload = Uint8Array.of(255, 0, 1, 0, 0, protocol, 16, 0);
        reply = 0x4b81;
      } else {
        assert.equal(message.command, COMMAND.READ);
        const view = new DataView(message.payload.buffer);
        const address = view.getUint32(0, true), count = view.getUint16(4, true);
        payload = new Uint8Array(8 + count);
        new DataView(payload.buffer).setUint32(0, address, true);
        payload[4] = count;
        if (address === 0x11000) payload.set([0, 255, 0], 8);
        else {
          assert.ok(address === 0 || address === 128);
          new DataView(payload.buffer).setUint32(8, 14537500 + address, true);
          payload.set(encodeText(address === 0 ? '测试信道一二三' : '频道三', 16), 32);
          payload[69] = 1;
        }
        reply = COMMAND.READ_REPLY;
      }
      const frame = encodeFrame(encodeMessage(reply, payload), { ...transport.protocolProfile, direction: 'response' });
      queue.push(frame.subarray(0, 7));
      queue.push(frame.subarray(7));
    },
  };
  return { transport, queue, requests };
}

for (const kind of ['serial', 'usb', 'ble']) {
  test(`${kind}: reads a GB2312 channel list and skips deleted slots`, async () => {
    const f = fixture({ kind });
    const session = new RadioSession(f.transport);
    try {
      assert.equal(await session.identify(), '8.01.53');
      const result = await session.channels(1, 3);
      assert.deepEqual(result.map(row => [row.number, row.name, row.aprs]), [[1, '测试信道一二三', true], [3, '频道三', true]]);
      assert.equal(f.requests.filter(request => request.command === COMMAND.READ).length, 3);
    } finally { session.close(); }
  });
}

test('read is gated by the firmware and stock password flag', async () => {
  for (const options of [{ kind: 'serial', protocol: 13 }, { kind: 'ble', version: '8.01.49' }]) {
    const f = fixture(options);
    const session = new RadioSession(f.transport);
    try { await assert.rejects(session.identify(), /8\.01\.53/); }
    finally { session.close(); }
  }
  const f = fixture({ kind: 'ble', locked: 1 });
  const session = new RadioSession(f.transport);
  try {
    await session.identify();
    await assert.rejects(session.channels(1, 1), /密码/);
    assert.equal(f.requests.length, 1);
  } finally { session.close(); }
});

test('Web Serial retries the selected port without closing an unacquired handle', async () => {
  let chose = 0, opens = 0, closes = 0;
  const port = {
    async open() {
      if (++opens === 1) throw new DOMException('Failed to open serial port.', 'NetworkError');
      this.readable = new ReadableStream();
      this.writable = new WritableStream();
    },
    async setSignals() {},
    async close() {
      assert.equal(this.readable.locked || this.writable.locked, false);
      await new Promise(resolve => setTimeout(resolve, 40));
      closes++;
    },
  };
  const serial = {async requestPort() { chose++; return port; }};
  const link = await WebSerialTransport.request({serial});
  assert.deepEqual([chose, opens, closes], [1, 2, 0]);
  const pending = link.close();
  assert.equal(link.opened, false);
  await assert.rejects(new WebSerialTransport(port).open(), {code:'CONNECTION_CLOSING'});
  assert.equal(await pending, true);
  assert.equal(closes, 1);
  assert.equal(await (await new WebSerialTransport(port).open()).close(), true);
  assert.equal(closes, 2);
});

test('Web Serial cancels retry without sending, reopening or closing another owner', async () => {
  const cancel = new AbortController();
  let calls = 0;
  const port = {async open() {
    calls++;
    throw new DOMException('Failed to open serial port.', 'NetworkError');
  }, async close() { calls++; }};
  await assert.rejects(WebSerialTransport.request({
    serial:{async requestPort() { return port; }}, signal:cancel.signal, onRetry:()=>cancel.abort(),
  }), {code:'CANCELLED'});
  assert.equal(calls, 1);
});

function usbFixture() {
  let closes=0;
  const usb = new EventTarget();
  const device = {
    vendorId:0x36b7,productId:1,
    open:async()=>{}, close:async()=>{closes++;},
    configuration: {configurationValue:1,interfaces:[
      {interfaceNumber:0,alternates:[{alternateSetting:0,interfaceClass:2,interfaceSubclass:2}]},
      {interfaceNumber:1,alternates:[{alternateSetting:0,interfaceClass:10,endpoints:[
        {direction:'in',type:'bulk',packetSize:64,endpointNumber:1},
        {direction:'out',type:'bulk',packetSize:64,endpointNumber:2},
      ]}]},
    ]},
    claimInterface:async()=>{},
    controlTransferOut:async()=>({status:'stall'}),
    transferIn:()=>new Promise(()=>{}),
    transferOut:async()=>({status:'ok',bytesWritten:0}),
  };
  usb.requestDevice=async()=>device;
  return {usb,device,closes:()=>closes};
}

test('WebUSB handles removal while waiting for a packet, then reopens',async()=>{
  const {usb,device,closes}=usbFixture();
  const transport=await WebUsbTransport.request({usb});
  const read=transport.read();
  usb.dispatchEvent(Object.assign(new Event('disconnect'),{device:{}}));
  assert.ok(transport.opened);
  usb.dispatchEvent(Object.assign(new Event('disconnect'),{device}));
  await assert.rejects(read,{code:'DISCONNECTED'});
  assert.equal(await transport.close(),true);
  assert.equal(closes(),1);
  const second=await WebUsbTransport.request({usb});
  await assert.rejects(second.write(Uint8Array.of(1)),{code:'USB_TRANSFER_FAILED'});
  await second.close();
  assert.equal(closes(),2);
});

test('WebUSB rejects foreign endpoints and handles late chooser cancellation',async()=>{
  const {usb,device,closes}=usbFixture();
  device.configuration.interfaces[1].alternates[0].endpoints[0].packetSize=32;
  await assert.rejects(WebUsbTransport.request({usb}),{code:'UNKNOWN_USB_PROFILE'});
  assert.equal(closes(),1);
  const abort=new AbortController();
  const pending=WebUsbTransport.request({usb,signal:abort.signal});
  abort.abort();
  await assert.rejects(pending,{code:'CANCELLED'});
  assert.equal(closes(),1);
});

test('WebUSB recovers transient IN, clears only stalled endpoints and bounds persistent errors', async()=>{
  const {usb,device}=usbFixture();
  const cleared=[];
  let reads=0, gaps=0;
  device.clearHalt=async (...args)=>cleared.push(args);
  device.transferIn=async()=>{
    if (++reads===1) throw new DOMException('A transfer error has occurred.','NetworkError');
    if (reads===2) return {status:'stall'};
    return {status:'ok',data:new DataView(Uint8Array.of(1,2,3).buffer)};
  };
  const transport=await WebUsbTransport.request({usb});
  transport.onReadGap=()=>gaps++;
  assert.deepEqual(await transport.read(),Uint8Array.of(1,2,3));
  assert.equal(gaps,2);
  device.transferOut=async()=>({status:'stall',bytesWritten:0});
  await assert.rejects(transport.write(Uint8Array.of(1)),{code:'USB_OUT_INTERRUPTED'});
  assert.deepEqual(cleared,[['in',1],['out',2]]);
  device.transferIn=async()=>{reads++;throw new DOMException('transfer error','NetworkError')};
  await assert.rejects(transport.read(),{code:'USB_READ_FAILED'});
  assert.equal(reads,7);
  await transport.close();
});

test('WebUSB cancellation stops recovery before another IN transfer',async()=>{
  const {usb,device}=usbFixture();
  let reads=0;
  device.transferIn=async()=>{reads++;throw new DOMException('transfer error','NetworkError')};
  const transport=await WebUsbTransport.request({usb});
  const read=transport.read();
  await new Promise(resolve=>setTimeout(resolve,5));
  await transport.close();
  assert.equal(await read,null);
  assert.equal(reads,1);
});
