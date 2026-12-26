// SPDX-License-Identifier: MIT
import { DEFAULT_K8_BLE_PROFILE, WebBluetoothTransport, WebSerialTransport } from './protocol/transports.mjs?v=fff2';
import { RadioSession } from './protocol/radio.mjs?v=panel1';
import { attachSimulator } from './sim/panel.mjs?v=panel1';
import { Handset } from './protocol/panel.mjs?v=panel1';

const el = id => document.getElementById(id);
const usb = el('usb'), ble = el('ble'), disconnect = el('disconnect'), simulation = el('tab-sim');
let active = null;

function showStatus(element, text, error = false) {
  element.textContent = text;
  element.dataset.error = String(error);
}
const panel = attachSimulator(el, showStatus);
const status = (text, error = false) => showStatus(el('sim-status'), text, error);

function select(mode) {
  for (const button of [usb, ble, simulation]) {
    button.setAttribute('aria-pressed', String(mode === button.id));
    button.disabled = button !== simulation && active !== null;
  }
  disconnect.hidden = active === null;
  el('options').hidden = mode !== simulation.id;
  panel.controls();
  el('help').textContent = mode === simulation.id
    ? '用方向键选择，Enter 确认，Esc 返回。'
    : '点按或长按机身按键。PTT 和电源请用手台操作。';
}

function stop(message, error = false) {
  const previous = active;
  active = null;
  previous?.controller.abort();
  previous?.handset?.close();
  previous?.session?.close();
  panel.halt(message, error);
  select(null);
}

async function connect(mode) {
  if (active) return;
  const wireless = mode === 'ble';
  const current = {controller: new AbortController()};
  active = current;
  panel.halt('请选择手台…');
  select(mode);
  try {
    if (wireless && !navigator.bluetooth) throw Error('当前浏览器不支持蓝牙，请使用支持 Web Bluetooth 的 Chrome 或 Edge。');
    if (!wireless && !navigator.serial) throw Error('USB 连接需要支持 Web Serial 的桌面 Chrome 或 Edge。');
    const options = { signal: current.controller.signal, timeoutMs: 12000 };
    const transport = wireless
      ? await WebBluetoothTransport.request({...DEFAULT_K8_BLE_PROFILE, writeStrategy: 'chunked',
        mtuPayload: 20, interWriteDelayMs: 15, allowWriteWithoutResponse: true, ...options})
      : await WebSerialTransport.request(options);
    if (active !== current) { await transport.close(); return; }
    const session = current.session = new RadioSession(transport, {
      onDisconnect(error) { if (active === current) stop(error.message, true); },
    });
    status('正在识别手台…');
    const firmware = await session.identify();
    if (active !== current) return;
    status('正在同步屏幕…');
    const handset = current.handset = new Handset(session, pixels => {
      if (active !== current) return;
      panel.display(pixels, handset);
      status(`已连接 · ${firmware} · ${wireless ? '蓝牙' : 'USB'}`);
    }, status);
    await handset.run();
  } catch (error) {
    if (active !== current) return;
    const cancelled = error.name === 'NotFoundError';
    stop(cancelled ? '已取消连接' : error.message, !cancelled);
  }
}

usb.onclick = () => connect('usb');
ble.onclick = () => connect('ble');
disconnect.onclick = () => stop('已断开');
simulation.onclick = () => {
  if (!active && panel.simulating()) return;
  stop('仿真手台已关机');
  select(simulation.id);
  panel.boot();
};
window.addEventListener('pagehide', () => stop('已断开'));
select(simulation.id);
panel.boot();
