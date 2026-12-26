// SPDX-License-Identifier: MIT
import { DEFAULT_K8_BLE_PROFILE, WebBluetoothTransport, WebSerialTransport } from './protocol/transports.mjs?v=fff2';
import { RadioSession } from './protocol/radio.mjs?v=ble-stream1';
import { attachSimulator } from './sim/panel.mjs';
import { MobileBluetooth } from './protocol/mobile.mjs';
import { bindLivePanel } from './radio-panel.mjs';
import { bindChannels } from './channels-panel.mjs';
import { bindSatellitePanel } from './satellite-panel.mjs';

const el = id => document.getElementById(id);
const mode = el('report-mode');
const passive = el('passive');
const usb = el('usb'), ble = el('ble'), disconnect = el('disconnect');
const radioStatus = el('radio-status'), reportStatus = el('report-status'), reports = el('reports');
const mobile = MobileBluetooth.available;
let active, opening, disconnecting = false;

function showStatus(element, value, isError = false) {
  element.textContent = value;
  element.dataset.error = String(isError);
}

const livePanel = bindLivePanel(el, showStatus);
const channelsPanel = bindChannels(el, showStatus, livePanel.safeToEdit);
const satellitePanel = bindSatellitePanel(el, showStatus, livePanel);

function updateConnection() {
  usb.disabled = Boolean(active || opening || !navigator.serial);
  usb.hidden = mobile;
  ble.disabled = Boolean(active || opening || !(mobile || navigator.bluetooth));
  disconnect.hidden = !active && !opening;
  disconnect.disabled = disconnecting;
  mode.disabled = Boolean(active || opening);
  passive.disabled = mode.disabled;
}

function bindConnection(session) {
  livePanel.bind(session);
  channelsPanel.bind(session);
  satellitePanel.bind(session);
}

function clearConnection() {
  opening?.abort();
  opening = null;
  const old = active;
  active = null;
  old?.close();
  bindConnection(null);
  updateConnection();
}

function filterReport(entry) {
  const filter = el('report-filter').value;
  entry.hidden = filter !== 'all' && entry.dataset[filter] !== 'true';
}

function displayReport(report) {
  const entry = document.createElement('li');
  const title = document.createElement('strong');
  const receivedAt = new Date().toLocaleTimeString('zh-CN', { hour12: false });
  title.textContent = `${receivedAt} · ${report.type === 'gps' ? '手台定位' : report.source}`;
  entry.append(title);
  entry.dataset.message = String(Boolean(report.message));
  entry.dataset.position = String(Number.isFinite(report.latitude) && Number.isFinite(report.longitude));
  filterReport(entry);
  if (report.message || report.info) {
    const line = document.createElement('span');
    line.textContent = report.message || report.info;
    entry.append(line);
  }
  if (Number.isFinite(report.latitude) && Number.isFinite(report.longitude)) {
    const { latitude, longitude } = report;
    const lat = latitude.toFixed(6), lon = longitude.toFixed(6);
    const link = document.createElement('a');
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    link.href = `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lon}#map=15/${lat}/${lon}`;
    link.textContent = `${lat}, ${lon} · 地图 ↗`;
    entry.append(link);
  }
  if (Number.isFinite(report.altitude)) {
    const altitude = document.createElement('span');
    altitude.textContent = `海拔 ${report.altitude.toFixed(1)} m`;
    entry.append(altitude);
  }
  reports.prepend(entry);
  if (reports.children.length > 100) reports.lastElementChild.remove();
  el('clear').disabled = false;
  reportStatus.textContent = '正在接收手台上报';
}

async function connect(kind) {
  if (active || opening || disconnecting) return;
  const operation = new AbortController();
  opening = operation;
  updateConnection();
  showStatus(radioStatus, '选择手台并连接…');
  try {
    const options = { signal: operation.signal, timeoutMs: 12000 };
    const transport = kind === 'usb' ? await WebSerialTransport.request(options) : mobile
      ? await MobileBluetooth.request(options)
      : await WebBluetoothTransport.request({
        ...DEFAULT_K8_BLE_PROFILE, writeStrategy: 'chunked', mtuPayload: 20, allowWriteWithoutResponse: true, ...options,
      });
    if (opening !== operation) { await transport.close(); return; }
    const session = new RadioSession(transport, {
      mode: kind === 'ble' ? mode.value : 'stock',
      onReport: report => { if (active === session) displayReport(report); },
      onAudio: (command, data) => { if (active === session) livePanel.onAudio(command, data); },
      onDisconnect: error => {
        if (active !== session) return;
        if (opening === operation && session.identity) opening = null;
        else if (opening === operation) {
          clearConnection();
          showStatus(radioStatus, error.message || '连接已断开', true);
          return;
        }
        clearConnection();
        showStatus(radioStatus, error.message || '连接已断开', true);
        reportStatus.textContent = '蓝牙连接后接收手台上报。';
      },
    });
    active = session;
    if (kind === 'ble' && passive.checked) {
      showStatus(radioStatus, '已连接蓝牙 · 仅接收上报');
    } else {
      const firmware = await session.identify();
      if (active !== session) return;
      showStatus(radioStatus, `已连接 · ${firmware} · ${kind === 'usb' ? 'USB' : '蓝牙'}`);
    }
    bindConnection(session);
    if (session.identity && kind === 'ble') livePanel.startPolling();
    reportStatus.textContent = kind === 'ble' ? `等待 ${mode.selectedOptions[0].textContent} 数据` : '接收手台上报请连接蓝牙。';
  } catch (error) {
    if (opening === operation) {
      clearConnection();
      const message = error.name === 'NotFoundError' ? '已取消连接'
        : kind === 'usb' && error.code === 'DISCONNECTED' ? '串口已断开，请重新连接手台 USB。' : error.message;
      showStatus(radioStatus, message, error.name !== 'NotFoundError');
    }
  } finally {
    if (opening === operation) opening = null;
    updateConnection();
  }
}

usb.addEventListener('click', () => connect('usb'));
ble.addEventListener('click', () => connect('ble'));
disconnect.addEventListener('click', async () => {
  if (disconnecting) return;
  disconnecting = true;
  updateConnection();
  try {
    if (!opening) {
      const wasTracking = satellitePanel.shutdown();
      await livePanel.shutdown(wasTracking);
    }
  } catch { /* The radio also restores its state on link loss. */ }
  finally {
    disconnecting = false;
    clearConnection();
    showStatus(radioStatus, '已断开');
    reportStatus.textContent = '蓝牙连接后接收手台上报。';
  }
});
el('clear').addEventListener('click', () => {
  reports.replaceChildren();
  el('clear').disabled = true;
});

el('report-filter').addEventListener('change', () => [...reports.children].forEach(filterReport));
globalThis.addEventListener('pagehide', clearConnection);

const tabs = [el('tab-radio'), el('tab-sim')];
const simulator = mobile ? null : attachSimulator(el, showStatus);
function selectTab(index) {
  if (index === 0) simulator?.release();
  else if (active && !disconnecting) {
    const tracking = satellitePanel.shutdown();
    if (tracking) void livePanel.stopTuning().catch(() => {});
  }
  tabs.forEach((tab, position) => {
    const selected = position === index;
    tab.setAttribute('aria-selected', String(selected));
    tab.tabIndex = selected ? 0 : -1;
    el(tab.getAttribute('aria-controls')).hidden = !selected;
  });
}
tabs.forEach((tab, index) => {
  tab.addEventListener('click', () => selectTab(index));
  tab.addEventListener('keydown', event => {
    if (mobile || !['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    const target = event.key === 'Home' ? 0 : event.key === 'End' ? 1 : 1 - index;
    selectTab(target);
    tabs[target].focus();
  });
});

if (mobile) {
  el('platform').textContent = '在手台开启蓝牙，选择附近的 K10 Pro。';
  el('app-download').hidden = true;
  el('tab-sim').hidden = true;
} else if (!navigator.bluetooth) {
  el('platform').textContent = navigator.serial ? '本浏览器可以用 USB 数据线连接。蓝牙上报可用手机 App。' : '此浏览器不支持直接连接。可以使用仿真模式或手机 App。';
}
updateConnection();
