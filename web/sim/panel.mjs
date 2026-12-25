// SPDX-License-Identifier: MIT
const KEYS = [
  [2, 'MENU', 'Enter'], [6, '▲', 'ArrowUp'], [10, '▼', 'ArrowDown'], [14, 'EXIT', 'Escape'],
  [3, '1'], [7, '2'], [11, '3'], [20, 'A/B'],
  [4, '4'], [8, '5'], [12, '6'], [21, 'V/M'],
  [5, '7'], [9, '8'], [13, '9'], [22, 'BAND'],
  [15, '*'], [16, '0'], [17, '#'], [0, '侧键'],
];

export function attachSimulator(el, showStatus) {
  const run = el('sim-run'), stop = el('sim-stop'), file = el('firmware'), nor = el('nor');
  const replayRun = el('replay-run'), replayImage = el('replay-image');
  const status = el('sim-status'), canvas = el('lcd'), keypad = el('keypad');
  const ctx = canvas.getContext('2d', { alpha: false });
  const pixels = ctx.createImageData(128, 64);
  const held = new Map();
  let worker, trial = 0, running = false, loadingReplay = false, replay, scene, holdTimer;
  const litColor = Uint8Array.of(29, 56, 45, 255), darkColor = Uint8Array.of(186, 210, 172, 255);

  function draw(bytes) {
    for (let y = 0; y < 64; y++) {
      for (let x = 0; x < 128; x++) {
        const lit = bytes && (bytes[(y >> 3) * 128 + x] & (1 << (y & 7)));
        pixels.data.set(lit ? litColor : darkColor, (y * 128 + x) * 4);
      }
    }
    ctx.putImageData(pixels, 0, 0);
  }
  draw();

  function send(button, key, input, down) {
    if (!running) return;
    const pressed = held.get(key) ?? new Set();
    const wasDown = pressed.size > 0;
    if (down) pressed.add(input); else pressed.delete(input);
    held.set(key, pressed);
    if (wasDown === (pressed.size > 0)) return;
    button.classList.toggle('is-held', down);
    if (replay) replayKey(key, down);
    else worker?.postMessage({ type: 'key', key, down });
  }

  function release() {
    for (const [key, inputs] of held) {
      if (inputs.size) worker?.postMessage({ type: 'key', key, down: false });
    }
    held.clear();
    for (const button of keypad.children) button.classList.remove('is-held');
    clearTimeout(holdTimer);
  }

  function controls() {
    const active = Boolean(worker || loadingReplay || replay);
    run.disabled = active || !file.files.length;
    replayRun.disabled = replayImage.disabled = active;
    stop.disabled = !active;
    file.disabled = nor.disabled = active;
    for (const button of keypad.children) {
      button.disabled = !running || Boolean(replay && ![2, 9, 14].includes(Number(button.dataset.key)));
    }
  }

  for (const [key, label, keyboard = label] of KEYS) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.dataset.key = String(key);
    button.addEventListener('pointerdown', event => {
      if (event.button !== 0) return;
      button.setPointerCapture(event.pointerId);
      send(button, key, event.pointerId, true);
    });
    for (const name of ['pointerup', 'pointercancel', 'lostpointercapture']) {
      button.addEventListener(name, event => send(button, key, event.pointerId, false));
    }
    for (const name of ['keydown', 'keyup']) {
      button.addEventListener(name, event => {
        if (![' ', 'Enter'].includes(event.key)) return;
        event.preventDefault();
        send(button, key, `focus:${event.code}`, name === 'keydown');
      });
      addEventListener(name, event => {
        if (el('sim').hidden || event.defaultPrevented || event.key !== keyboard ||
            event.target.closest?.('input, select, textarea, button, a')) return;
        event.preventDefault();
        send(button, key, event.code, name === 'keydown');
      });
    }
    keypad.append(button);
  }

  const halt = () => {
    trial++;
    release();
    worker?.terminate();
    worker = null;
    replay = null;
    loadingReplay = false;
    running = false;
    controls();
  };
  stop.addEventListener('click', () => { halt(); draw(); showStatus(status, '模拟已关闭'); });
  addEventListener('blur', release);
  document.addEventListener('visibilitychange', () => { if (document.hidden) release(); });
  el('tab-radio').addEventListener('click', release);
  file.addEventListener('change', () => {
    controls();
    showStatus(status, file.files.length ? '可以启动模拟' : '选择本地固件映像');
  });

  function showScene(name, label) {
    scene = name;
    draw(replay[name]);
    showStatus(status, label);
  }

  function replayKey(key, down) {
    if (key === 9) {
      clearTimeout(holdTimer);
      if (down && ['home', 'returned'].includes(scene)) {
        holdTimer = setTimeout(() => showScene('apps', '回放 · 应用列表'), 1200);
      }
    } else if (down && key === 2 && scene === 'apps') {
      showScene('info', '回放 · 系统与插件容量');
    } else if (down && key === 14 && ['apps', 'info'].includes(scene)) {
      showScene('returned', '回放 · 已回到主屏');
    }
  }

  replayRun.addEventListener('click', async () => {
    if (running || worker || loadingReplay) return;
    const thisTrial = ++trial;
    loadingReplay = true;
    controls();
    showStatus(status, '正在加载回放…');
    try {
      const response = await fetch(new URL('./replay.json', import.meta.url));
      if (!response.ok) throw new Error('无法加载固件回放');
      const variants = await response.json();
      if (thisTrial !== trial) return;
      replay = Object.fromEntries(Object.entries(variants[replayImage.value]).map(([name, encoded]) =>
        [name, Uint8Array.from(atob(encoded), character => character.charCodeAt(0))]));
      loadingReplay = false;
      running = true;
      controls();
      showScene('home', '回放 · 主屏');
    } catch (error) {
      if (thisTrial === trial) { halt(); showStatus(status, error.message, true); }
    }
  });

  run.addEventListener('click', async () => {
    const image = file.files[0], backing = nor.files[0];
    if (!image || worker || replay || loadingReplay) return;
    if (image.size < 8 || image.size > 122880 || (backing && backing.size !== 4194304)) {
      showStatus(status, '应用映像或 4 MiB NOR 文件大小不符。', true);
      return;
    }
    const thisTrial = ++trial;
    try {
      worker = new Worker(new URL('./worker.mjs', import.meta.url), { type: 'module' });
      controls();
      draw();
      showStatus(status, '正在加载模拟器…');
      worker.onerror = () => { halt(); showStatus(status, '模拟器加载失败', true); };
      worker.onmessage = ({ data }) => {
        if (trial !== thisTrial) return;
        if (data.type === 'running') {
          running = true;
          controls();
          showStatus(status, '固件正在启动…');
        } else if (data.type === 'frame') {
          draw(data.frame);
          if (data.status & 4) { halt(); showStatus(status, '固件在模拟器内触发异常。', true); }
          else if (data.sequence && (data.status & 1)) showStatus(status, '模拟运行中');
        } else if (data.type === 'error') {
          halt();
          showStatus(status, data.message, true);
        }
      };
      const [firmware, flash] = await Promise.all([image.arrayBuffer(), backing?.arrayBuffer()]);
      if (trial === thisTrial) worker.postMessage({ type: 'start', firmware, nor: flash }, flash ? [firmware, flash] : [firmware]);
    } catch (error) {
      if (trial === thisTrial) { halt(); showStatus(status, error.message, true); }
    }
  });
  controls();
}
