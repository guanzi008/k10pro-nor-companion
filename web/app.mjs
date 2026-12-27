// SPDX-License-Identifier: MIT
import { DEFAULT_K8_BLE_PROFILE, WebBluetoothTransport, WebSerialTransport, WebUsbTransport } from './protocol/transports.mjs';
import { RadioSession } from './protocol/radio.mjs';
import { attachSimulator } from './sim/panel.mjs';
import { bindWiredMic } from './protocol/wired-mic.mjs';
import { bindMirrorAudio } from './protocol/mirror-audio.mjs';
import { Handset } from './protocol/panel.mjs';

const el = id => document.getElementById(id);
const android = /Android/i.test(navigator.userAgent) || navigator.userAgentData?.platform === 'Android';
const webUsb = typeof navigator.usb?.requestDevice === 'function';
const serial = typeof navigator.serial?.requestPort === 'function';
const direct = webUsb && (android || !serial);
const usb = el('usb'), ble = el('ble'), disconnect = el('disconnect'), simulation = el('tab-sim');
let active = null;
let releasing = null;

function showStatus(element, text, error = false) {
  element.textContent = text;
  element.dataset.error = String(error);
}
// Pages can load the latest module from a cached, pre-mirror index.html.
// Add just the missing controls without a reload or an extra permission prompt.
for (const [id, inputId, caption, noteId] of [
  ['listen', 'phone-audio', '手机收听', 'audio-note'],
  ['wired', 'wired-mic', '手机麦克风', 'wired-note'],
]) {
  if (el(inputId)) continue;
  const label = document.createElement('label'), input = document.createElement('input');
  const note = document.createElement('span');
  label.id = id;
  label.className = 'listen';
  label.hidden = input.disabled = true;
  input.type = 'checkbox';
  input.id = inputId;
  note.id = noteId;
  note.setAttribute('role', 'status');
  label.append(input, caption, note);
  document.querySelector('.radio-panel').before(label);
}
const monitor = bindMirrorAudio(el('phone-audio'),el('audio-note'));
const panel = attachSimulator(el, showStatus);
const status = (text, error = false) => showStatus(el('sim-status'), text, error);

function select(mode) {
  for (const button of [usb, ble, simulation]) {
    button.setAttribute('aria-pressed', String(mode === button.id));
    button.disabled = button !== simulation && (active !== null || releasing !== null);
  }
  disconnect.hidden = active === null;
  el('options').hidden = mode !== simulation.id;
  panel.controls();
  el('help').textContent = mode === simulation.id
    ? android ? '手台正常开机，用 OTG 数据线接入手机，再点「USB 真机」。' : '用方向键选择，Enter 确认，Esc 返回。'
    : '连接后按住网页左侧 PTT 讲话，松开结束。';
}

function stop(message, error = false) {
  const previous = active;
  active = null;
  el('wired').hidden = el('listen').hidden = true;
  if (previous) {
    const finalMessage = message;
    const closing = releasing = (async()=>{
      if (previous.handset) {
        await previous.handset.shutdown();
        await monitor.stop();
      }
      previous.controller.abort();
      previous.session?.close();
      return previous.serial ? previous.serial.close() : true;
    })();
    closing.then(released => {
      if (releasing !== closing) return;
      releasing = null;
      usb.disabled = ble.disabled = active !== null;
      if (!active && !panel.simulating() && !error) {
        status(released ? finalMessage : '串口仍在释放，请关闭占用串口的页面或重新插拔 USB。', !released);
      }
    });
    if (!error) message = previous.serial ? '正在释放 USB 串口…' : '正在断开…';
  }
  panel.halt(message, error);
  select(null);
}

async function connect(mode) {
  if (active || releasing) return;
  const wireless = mode === 'ble';
  if (!wireless && !serial && !webUsb) {
    status(/iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)
      ? '此浏览器无法用 USB 连接手台，请在 iOS 工作台打开「镜像」。'
      : '当前浏览器不支持 USB 直连，请用安卓 Chrome 或电脑 Chrome、Edge。', true);
    return;
  }
  const current = {controller: new AbortController()};
  active = current;
  panel.halt('请选择手台…');
  select(mode);
  try {
    if (wireless && !navigator.bluetooth) throw Error('当前浏览器不支持蓝牙，请使用支持 Web Bluetooth 的 Chrome 或 Edge。');
    if (!wireless && direct) status('选择 K10 Pro，再允许浏览器访问 USB 设备。');
    const options = { signal: current.controller.signal, timeoutMs: 12000 };
    const transport = wireless
      ? await WebBluetoothTransport.request({...DEFAULT_K8_BLE_PROFILE, writeStrategy: 'chunked',
        mtuPayload: 20, interWriteDelayMs: 15, allowWriteWithoutResponse: true, ...options})
      : direct ? await WebUsbTransport.request({...options,timeoutMs:30000})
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
      if (handset.ready && el('listen').hidden) {
        el('listen').hidden = false;
        monitor.bind(session);
        el('wired').hidden = false;
        bindWiredMic(el('wired-mic'),el('wired-note'),el('phone-audio'),handset);
      }
      el('help').textContent = handset.canTalk
        ? '按住左侧 PTT 讲话，松开结束。默认使用手台麦克风。'
        : '安装新版工作台固件后，正常开机并连接安装页更新资源。';
      if (!handset.canTalk) status('已连接 · 未检测到 PTT 接口', true);
      else if (handset.notice) status(handset.notice, true);
      else if (handset.pendingUp) status('正在松开 PTT…');
      else if (handset.held) status(handset.talking ? (handset.mic?.enabled?'发射中 · 请对手机麦克风讲话':'发射中 · 请对手台麦克风讲话') : 'PTT 已按下，等待手台确认…');
      else status(`已连接 · ${firmware} · ${wireless ? '蓝牙' : 'USB'}${handset.shortPages ? ' · 分段读屏' : ''} · PTT 就绪`);
    }, status);
    await handset.run();
  } catch (error) {
    if (active !== current) return;
    const cancelled = error.name === 'NotFoundError';
    let message = error.message;
    if (!wireless && !current.serial && !cancelled) {
      if (direct && !['UNKNOWN_USB_PROFILE','DISCONNECTED'].includes(error.code)) {
        message = ['SecurityError','NotAllowedError'].includes(error.name)
          ? '请允许浏览器访问手台，若已被其他应用接管，请先关闭该应用。'
          : '无法打开手台 USB 接口，请检查 OTG 数据线并断开占用手台的应用。';
      } else if (['NetworkError', 'InvalidStateError'].includes(error.name) ||
          ['CONNECTION_CLOSING', 'CONNECTION_BUSY', 'CONNECTION_TIMEOUT'].includes(error.code)) {
        message = '无法打开 USB 串口。请先断开插件中心、写频工具或其他工作台页面的连接，再点「USB 真机」。';
      } else if (error.name === 'SecurityError' || error.name === 'NotAllowedError') {
        message = '浏览器未授权访问串口，请允许本站连接 USB 设备。';
      }
    }
    stop(cancelled ? (!wireless && direct ? '未选择手台。请检查 OTG 数据线和手机 USB 主机模式。' : '已取消连接') : message, !cancelled);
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
