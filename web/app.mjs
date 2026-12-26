// SPDX-License-Identifier: MIT
import { DEFAULT_K8_BLE_PROFILE, WebBluetoothTransport, WebSerialTransport } from './protocol/transports.mjs?v=serial2';
import { RadioSession } from './protocol/radio.mjs?v=ptt2';
import { attachSimulator } from './sim/panel.mjs?v=ptt2';
import { Handset } from './protocol/panel.mjs?v=ptt2';

const el = id => document.getElementById(id);
const usb = el('usb'), ble = el('ble'), disconnect = el('disconnect'), simulation = el('tab-sim');
let active = null;
let releasing = null;

function showStatus(element, text, error = false) {
  element.textContent = text;
  element.dataset.error = String(error);
}
const panel = attachSimulator(el, showStatus);
const status = (text, error = false) => showStatus(el('sim-status'), text, error);

function select(mode) {
  for (const button of [usb, ble, simulation]) {
    button.setAttribute('aria-pressed', String(mode === button.id));
    button.disabled = (button !== simulation && active !== null) || (button === usb && releasing !== null);
  }
  disconnect.hidden = active === null;
  el('options').hidden = mode !== simulation.id;
  panel.controls();
  el('help').textContent = mode === simulation.id
    ? '用方向键选择，Enter 确认，Esc 返回。'
    : '点按或长按机身按键。电源请在手台上操作。';
}

function stop(message, error = false) {
  const previous = active;
  active = null;
  previous?.controller.abort();
  previous?.handset?.close();
  previous?.session?.close();
  if (previous?.serial) {
    const finalMessage = message;
    const closing = releasing = previous.serial.close();
    closing.then(released => {
      if (releasing !== closing) return;
      releasing = null;
      usb.disabled = active !== null;
      if (!active && !panel.simulating() && !error) {
        status(released ? finalMessage : '串口仍在释放，请关闭占用串口的页面或重新插拔 USB。', !released);
      }
    });
    if (!error) message = '正在释放 USB 串口…';
  }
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
      : await WebSerialTransport.request({...options, onRetry: () => {
        if (active === current) status('暂时无法打开串口，正在重试…');
      }});
    if (active !== current) { await transport.close(); return; }
    if (!wireless) current.serial = transport;
    const session = current.session = new RadioSession(transport, {
      onDisconnect(error) { if (active === current) stop(error.message, true); },
    });
    status('正在识别手台…');
    const firmware = await session.identify();
    if (active !== current) return;
    status(wireless ? '蓝牙已握手，正在读取屏幕…' : '正在同步屏幕…');
    const handset = current.handset = new Handset(session, pixels => {
      if (active !== current) return;
      panel.display(pixels, handset);
      el('help').textContent = handset.canTalk
        ? '在主屏按住 PTT，用手台麦克风讲话，松开结束。请仅在获准的信道发射。'
        : '网页 PTT 需要新版工作台固件和配套资源。';
      if (!handset.canTalk) status('已连接 · 当前固件不支持网页 PTT，请更新工作台固件和资源。', true);
      else if (handset.notice) status(handset.notice, true);
      else if (handset.pendingUp) status('正在松开 PTT…');
      else if (handset.held) status(handset.talking ? '发射中 · 请对手台麦克风讲话' : 'PTT 已按下，等待手台确认…');
      else status(`已连接 · ${firmware} · ${wireless ? '蓝牙' : 'USB'}${handset.shortPages ? ' · 分段读屏' : ''}`);
    }, status);
    await handset.run();
  } catch (error) {
    if (active !== current) return;
    const cancelled = error.name === 'NotFoundError';
    let message = error.message;
    if (!wireless && !current.serial && !cancelled) {
      if (['NetworkError', 'InvalidStateError'].includes(error.name) ||
          ['CONNECTION_CLOSING', 'CONNECTION_BUSY', 'CONNECTION_TIMEOUT'].includes(error.code)) {
        message = '无法打开 USB 串口。请先断开插件中心、写频工具或其他工作台页面的连接，再点「USB 真机」。';
      } else if (error.name === 'SecurityError' || error.name === 'NotAllowedError') {
        message = '浏览器未授权访问串口，请允许本站连接 USB 设备。';
      }
    }
    stop(cancelled ? '已取消连接' : message, !cancelled);
  }
}

el('installer').onclick = () => {
  if (active?.serial || (active && usb.getAttribute('aria-pressed') === 'true')) stop('已断开');
};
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
