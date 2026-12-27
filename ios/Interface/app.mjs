// SPDX-License-Identifier: MIT
import { bindHandset } from './handset.mjs';
import { bindStations } from './stations.mjs';
import { bindSettings } from './settings.mjs';
import { RadioSession } from './protocol/radio.mjs';
import { MobileBluetooth } from './protocol/mobile.mjs';
import { bindLivePanel } from './radio-panel.mjs';
import { bindChannels } from './channels-panel.mjs';
import { bindSatellitePanel } from './satellite-panel.mjs';

const el = id => document.getElementById(id);
const mode = el('report-mode');
const passive = el('passive');
const usb = el('usb'), ble = el('ble'), disconnect = el('disconnect');
const radioStatus = el('radio-status'), reportStatus = el('report-status'), reports = el('reports');
let active, opening, disconnecting = false;
let reconnectTask, attempts=0, resumeAudio=false;
const reconnect=el('reconnect');
function cancelReconnect() {
  clearTimeout(reconnectTask);
  reconnectTask=null;
  attempts=0;
  resumeAudio=false;
}
function retryLink(){
  if(!reconnect.checked || disconnecting || attempts>=4) {
    cancelReconnect();
    updateConnection();
    return;
  }
  attempts++;
  showStatus(radioStatus,'蓝牙已断开，正在重连 '+attempts+' / 4');
  reconnectTask=setTimeout(()=>{reconnectTask=null;void connect('ble',true)},Math.min(8000,attempts*1800));
  updateConnection();
}
reconnect.onchange=()=>{ if(!reconnect.checked){cancelReconnect();updateConnection()} };

const logs=[];
function log(text) {
  logs.unshift(new Date().toLocaleTimeString('zh-CN',{hour12:false})+' '+text);
  if(logs.length>60) logs.length=60;
  el('diagnostics').textContent=logs.join('\n');
}
el('log-clear').onclick=()=>{logs.length=0;el('diagnostics').textContent=''};
function showStatus(element, value, isError = false) {
  if(value && (element===radioStatus || isError || element.id==='live-note')) log(value);
  element.textContent = value;
  element.dataset.error = String(isError);
}

const livePanel = bindLivePanel(el, showStatus);
const handset=bindHandset(el,showStatus,livePanel);
const channelsPanel = bindChannels(el, showStatus, livePanel.safeToEdit);
const satellitePanel = bindSatellitePanel(el, showStatus, livePanel);

const stations=bindStations(el,livePanel,displayReport,showStatus);
const settingsPanel=bindSettings(el,showStatus,livePanel,displayReport);
function updateConnection() {
  ble.disabled = Boolean(active || opening || !MobileBluetooth.available);
  el('ble-settings').hidden = active?.transport.kind === 'serial';
  document.querySelector('.connect-actions').hidden=Boolean(active || opening);
  usb.disabled = ble.disabled;
  usb.hidden = ble.hidden = Boolean(active || opening);
  disconnect.textContent = opening ? '取消连接' : '断开连接';
  document.body.dataset.link = active && !opening ? 'on' : opening ? 'pending' : 'off';
  disconnect.hidden = !active && !opening && !reconnectTask;
  if(reconnectTask)disconnect.textContent='取消重连';
  disconnect.disabled = disconnecting;
  mode.disabled = Boolean(active || opening);
  passive.disabled = mode.disabled;
}

function bindConnection(session) {
  handset.bind(session);
  livePanel.bind(session);
  channelsPanel.bind(session);
  satellitePanel.bind(session);
  settingsPanel.bind(session);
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
  stations.remember(report);
  const entry = document.createElement('li');
  const title = document.createElement('strong');
  const receivedAt = report.at ? new Date(report.at).toLocaleString('zh-CN',{hour12:false}) : new Date().toLocaleTimeString('zh-CN',{hour12:false});
  title.textContent = `${report.origin || ''} ${receivedAt} · ${report.type === 'gps' ? '手台定位' : report.source}`;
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
  reportStatus.textContent = report.origin ? '最新记录 · '+report.origin : '正在接收手台上报';
}

async function connect(transportKind,retrying=false) {
  if(!retrying) cancelReconnect();
  const wired = transportKind === 'serial';
  if (active || opening || disconnecting) return;
  const operation = new AbortController();
  opening = operation;
  updateConnection();
  showStatus(radioStatus, wired?'正在打开 USB…':'选择手台并连接…');
  try {
    const options = { transport: transportKind, reconnect:retrying, signal: operation.signal, timeoutMs: 12000 };
    const transport = await MobileBluetooth.request(options);
    log(wired ? "USB 已打开，正在握手" : "FFF3 已订阅，正在连接手台");
    if (opening !== operation) { await transport.close(); return; }
    const session = new RadioSession(transport, {
      mode: wired ? 'stock' : mode.value,
      onReport: report => { if (active === session) displayReport(report); },
      onAudio: (command, data) => { if (active === session) livePanel.onAudio(command, data); },
      onDisconnect: error => {
        if (active !== session) return;
        const retry = !wired && !disconnecting && (retrying || opening !== operation);
        if(retry)resumeAudio=resumeAudio || session.audioActive;
        if (opening === operation && session.identity) opening = null;
        else if (opening === operation) {
          clearConnection();
          showStatus(radioStatus, error.message || '连接已断开', true);
          if(retry)retryLink();
          return;
        }
        clearConnection();
        showStatus(radioStatus, error.message || '连接已断开', true);
        reportStatus.textContent = '连接后接收手台上报。';
        if(retry)retryLink();
      },
    });
    active = session;
    if (!wired && passive.checked) {
      showStatus(radioStatus, '已连接蓝牙 · 仅接收上报');
    } else {
      const firmware = await session.identify();
      if (active !== session) return;
      showStatus(radioStatus, `已连接 · ${firmware} · ${wired ? 'USB' : '蓝牙'}`);
    }
    bindConnection(session);
    if (session.identity) livePanel.startPolling(retrying && resumeAudio);
    cancelReconnect();
    reportStatus.textContent = wired ? '等待手台 APRS 数据' : `等待 ${mode.selectedOptions[0].textContent} 数据`;
  } catch (error) {
    if (opening === operation) {
      clearConnection();
      const message = error.name === 'NotFoundError' ? '已取消连接'
        : error.message;
      showStatus(radioStatus, message, error.name !== 'NotFoundError');
      if(retrying)retryLink();
    }
  } finally {
    if (opening === operation) opening = null;
    updateConnection();
  }
}

ble.addEventListener('click', () => connect('ble'));
usb.addEventListener('click', () => connect('serial'));
disconnect.addEventListener('click', async () => {
  if (disconnecting) return;
  cancelReconnect();
  disconnecting = true;
  updateConnection();
  try {
    if (!opening) {
      await handset.shutdown();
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
globalThis.addEventListener('pagehide', ()=>{ cancelReconnect();clearConnection(); });

const pages=[...document.querySelectorAll('[data-page]')];
function navigate(name) {
  for (const button of pages) button.setAttribute('aria-pressed',String(button.dataset.page===name));
  for (const section of document.querySelectorAll('[data-view]'))
    section.classList.toggle('elsewhere',section.dataset.view!==name);
  document.body.dataset.page=name;
  window.scrollTo(0,0);
  window.dispatchEvent(new CustomEvent('k10-page',{detail:name}));
}
for (const button of pages) button.onclick=()=>navigate(button.dataset.page);
el('show-media').onclick=()=>navigate('media');
navigate('radio');
updateConnection();
