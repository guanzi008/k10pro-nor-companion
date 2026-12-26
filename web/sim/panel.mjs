// SPDX-License-Identifier: MIT
// The rows follow the UV-K10 Pro face. IDs are the Farad keypad bit indices.
const QUICK_KEYS = [
  [20, 'A/B', 'F2'], [21, 'V/M', 'F3'], [22, 'Band', 'F4'],
];
const FRONT_KEYS = [
  [2, 'MENU', 'Enter'], [6, '‹', 'ArrowLeft'], [10, '›', 'ArrowRight'], [14, 'EXIT', 'Escape'],
  [3, '1', '1', 'Sql', '.,?'], [7, '2', '2', 'Msg', 'abc'], [11, '3', '3', 'Mod', 'def'], [15, '*', '*', 'selc', 'scan'],
  [4, '4', '4', 'FC', 'ghi'], [8, '5', '5', 'Ser', 'jkl'], [12, '6', '6', 'Vox', 'mno'], [16, '0', '0'],
  [5, '7', '7', 'H/L', 'pqrs'], [9, '8', '8', 'Spec', 'tuv'], [13, '9', '9', 'Call', 'wxyz'], [17, '#', '#', 'Dial', 'lock'],
];
const SIDE_KEYS = [
  [18, 'PTT'], [0, '侧键 1', 'F6'], [1, '侧键 2', 'F7'], [19, '侧键 3', 'F8'],
];
const LCD_DARK = Uint8Array.of(48, 59, 52, 255);
const LCD_LIT = Uint8Array.of(25, 30, 24, 255);
const LCD_BACKLIGHT = Uint8Array.of(234, 204, 126, 255);
const BUTTON_TEXT = new Map([[6, '左方向键'], [10, '右方向键'], [22, 'Band 波段键'], [16, '0']]);
const FIRMWARE_LIMIT = 122880;
const NOR_SIZE = 4 * 1024 * 1024;

export function attachSimulator(el, showStatus) {
  const run = el('sim-run'), stop = el('sim-stop'), power = el('sim-power');
  const choice = el('sim-image'), file = el('firmware'), nor = el('nor');
  const status = el('sim-status'), handset = el('handset'), canvas = el('lcd');
  const ctx = canvas.getContext('2d', { alpha: false });
  const pixels = ctx.createImageData(128, 64);
  const keys = new Map();
  const keyboard = new Map();
  const held = new Map();
  let worker = null;
  let remote = null;
  const starts = new Map();
  let running = false;

  function draw(bytes, displayOn = false) {
    const background = displayOn ? LCD_BACKLIGHT : LCD_DARK;
    handset.dataset.display = displayOn ? 'on' : 'off';
    for (let y = 0; y < 64; y++) {
      for (let x = 0; x < 128; x++) {
        const lit = displayOn && bytes && (bytes[(y >> 3) * 128 + x] & (1 << (y & 7)));
        pixels.data.set(lit ? LCD_LIT : background, (y * 128 + x) * 4);
      }
    }
    ctx.putImageData(pixels, 0, 0);
  }

  function updatePtt() {
    const ptt = keys.get(18);
    const transmitting = Boolean(remote?.talking && remote.held);
    handset.dataset.transmitting = String(transmitting);
    ptt.setAttribute('aria-pressed', String(transmitting));
    const label = ptt.querySelector('.ptt-action');
    label.hidden = !remote?.canTalk;
    label.textContent = transmitting ? '发射' : remote?.pendingUp ? '松开' : remote?.held ? '等待' : '按住';
    ptt.title = remote?.canTalk ? '按住 PTT 讲话，松开结束' : 'PTT';
  }

  function send(key, input, down, cancelled = false) {
    if (!running || (remote && key === 18 && !remote.canTalk)) return;
    const pressed = held.get(key) ?? new Set();
    const wasDown = pressed.size > 0;
    if (down) pressed.add(input);
    else pressed.delete(input);
    if (pressed.size) held.set(key, pressed);
    else held.delete(key);
    const isDown = pressed.size > 0;
    if (wasDown === isDown) return;
    keys.get(key).classList.toggle('is-held', isDown);
    if (remote) {
      if (key === 18) {
        remote.ptt(isDown);
        updatePtt();
        return;
      }
      if (isDown) starts.set(key, performance.now());
      else {
        if (!cancelled) remote.press(key, performance.now() - starts.get(key) >= 900);
        starts.delete(key);
      }
    } else worker?.postMessage({ type: 'key', key, down: isDown });
  }

  function release() {
    for (const [key, inputs] of held) {
      for (const source of inputs) send(key, source, false, true);
    }
  }

  function controls() {
    const active = worker !== null || remote !== null;
    el('sim').dataset.ready = String(running);
    const local = choice.value === 'local';
    el('sim-files').hidden = !local;
    run.disabled = active || (local && !file.files.length);
    stop.disabled = !active;
    power.disabled = Boolean(remote) || (!active && run.disabled) || el('options').hidden;
    power.setAttribute('aria-pressed', String(active));
    choice.disabled = file.disabled = nor.disabled = active;
    for (const [key, button] of keys) button.disabled = !running || Boolean(remote && key === 18 && !remote.canTalk);
    updatePtt();
  }

  function addKeys(container, definitions) {
    for (const [key, label, shortcut, secondary, letters] of definitions) {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'radio-key';
      button.dataset.key = String(key);
      button.setAttribute('aria-label', BUTTON_TEXT.get(key) ?? label);
      button.title = button.getAttribute('aria-label');
      if (key === 18) button.addEventListener('contextmenu', event => event.preventDefault());
      const legend = document.createElement('span');
      legend.className = 'key-legend';
      legend.textContent = label;
      if (/^[0-9*#]$/.test(label)) legend.classList.add('is-digit');
      if (key === 6 || key === 10) legend.classList.add('is-arrow');
      if (key === 20) legend.classList.add('channel-mark');
      if (key === 16) legend.classList.add('has-lock');
      button.append(legend);
      if (key === 18) {
        const action = document.createElement('span');
        action.className = 'ptt-action';
        action.setAttribute('aria-hidden', 'true');
        button.append(action);
      }
      if (secondary) {
        const caption = document.createElement('span');
        caption.className = 'key-caption';
        caption.setAttribute('aria-hidden', 'true');
        for (const text of [secondary, letters].filter(Boolean)) {
          const line = document.createElement('span');
          line.textContent = text;
          caption.append(line);
        }
        button.append(caption);
      }
      button.addEventListener('pointerdown', event => {
        if (event.button !== 0 || (key === 18 && !event.isPrimary)) return;
        button.setPointerCapture(event.pointerId);
        send(key, event.pointerId, true);
      });
      for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) {
        button.addEventListener(type, event => send(key, event.pointerId, false, type !== 'pointerup'));
      }
      for (const type of ['keydown', 'keyup']) {
        button.addEventListener(type, event => {
          if (event.key !== ' ' && event.key !== 'Enter') return;
          event.preventDefault();
          if (key === 18 && event.repeat) return;
          send(key, `focus:${event.code}`, type === 'keydown');
        });
      }
      button.addEventListener('blur', () => {
        for (const input of held.get(key) ?? []) {
          if (typeof input === 'string' && input.startsWith('focus:')) send(key, input, false);
        }
      });
      keys.set(key, button);
      if (shortcut) keyboard.set(shortcut, key);
      container.append(button);
    }
  }

  addKeys(el('quick-keys'), QUICK_KEYS);
  addKeys(el('keypad'), FRONT_KEYS);
  addKeys(el('side-keys'), SIDE_KEYS);
  keyboard.set('ArrowUp', 6);
  keyboard.set('ArrowDown', 10);
  for (const type of ['keydown', 'keyup']) {
    addEventListener(type, event => {
      if (!running || el('sim').hidden || event.defaultPrevented) return;
      const input = `keyboard:${event.code}`;
      if (type === 'keyup') {
        for (const [key, inputs] of held) {
          if (inputs.has(input)) send(key, input, false);
        }
        return;
      }
      const key = keyboard.get(event.key);
      if (key === undefined || event.metaKey || event.ctrlKey || event.altKey ||
          event.target.closest?.('input, select, textarea, a, [role="tab"]') ||
          (event.key === 'Enter' && event.target.closest?.('button'))) return;
      event.preventDefault();
      send(key, input, true);
    });
  }

  function halt(message, error = false) {
    release();
    handset.dataset.transmitting = 'false';
    worker?.terminate();
    worker = null;
    remote = null;
    running = false;
    draw();
    controls();
    showStatus(status, message, error);
  }

  async function boot() {
    if (worker || remote || run.disabled || el('options').hidden) return;
    const local = choice.value === 'local';
    const image = file.files[0], backing = nor.files[0];
    if (local && (!image || image.size < 8 || image.size > FIRMWARE_LIMIT || (backing && backing.size !== NOR_SIZE))) {
      showStatus(status, '应用映像或 4 MiB NOR 文件大小不符。', true);
      return;
    }
    let instance;
    try {
      instance = new Worker(new URL('./worker.mjs', import.meta.url), { type: 'module' });
      worker = instance;
      controls();
      showStatus(status, '正在开机…');
      instance.onerror = () => {
        if (worker === instance) halt('仿真器加载失败', true);
      };
      instance.onmessage = ({ data }) => {
        if (worker !== instance) return;
        if (data.type === 'error') halt(data.message, true);
        else if (data.type === 'frame') {
          const displayOn = Boolean(data.status & 1);
          draw(data.frame, displayOn);
          if (!running && data.sequence && displayOn) {
            running = true;
            controls();
            showStatus(status, local ? '本地映像运行中' : 'Farad · 仿真运行中');
          }
        }
      };
      if (!local) instance.postMessage({ type: 'start', builtIn: true });
      else {
        const [firmware, storage] = await Promise.all([image.arrayBuffer(), backing?.arrayBuffer()]);
        if (worker === instance) {
          instance.postMessage({ type: 'start', firmware, nor: storage }, storage ? [firmware, storage] : [firmware]);
        }
      }
    } catch (error) {
      if (worker === instance || !instance) halt(error.message, true);
    }
  }

  run.addEventListener('click', boot);
  stop.addEventListener('click', () => halt('仿真手台已关机'));
  power.addEventListener('click', () => worker ? halt('仿真手台已关机') : boot());
  choice.addEventListener('change', () => {
    controls();
    showStatus(status, choice.value === 'local' ? '选择本地应用映像' : '仿真手台已关机');
  });
  file.addEventListener('change', () => {
    controls();
    showStatus(status, file.files.length ? '可以开机' : '选择本地应用映像');
  });
  addEventListener('blur', release);
  document.addEventListener('visibilitychange', () => { if (document.hidden) release(); });
  draw();
  controls();
  function display(frame, handset) {
    if (!remote) {
      remote = handset;
      running = true;
      controls();
    }
    updatePtt();
    draw(frame, true);
  }
  return { release, display, halt, boot, controls, simulating: () => Boolean(worker) };
}
