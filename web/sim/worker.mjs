// SPDX-License-Identifier: MIT
let machine, timer, lastSeq, lastStatus, lastTime, debt, firstFrame;

function stop() {
  clearInterval(timer);
  machine = null;
}

function loop() {
  const now = performance.now();
  debt = Math.min(60000, debt + (now - lastTime) * 1000);
  lastTime = now;
  let sequence = lastSeq;
  while (debt >= 4000) {
    sequence = machine.sim_step(4000);
    debt -= 4000;
  }
  const status = machine.sim_status();
  if (sequence > 0 && status & 1) firstFrame = true;
  if (!firstFrame && machine.sim_time_ms() > 6000) {
    stop();
    postMessage({ type: 'error', message: '本次启动未得到液晶画面。可关闭后使用固件回放。' });
    return;
  }
  if (sequence !== lastSeq || status !== lastStatus) {
    const pointer = machine.sim_lcd_ptr();
    const frame = new Uint8Array(machine.memory.buffer, pointer, 1024).slice();
    postMessage({ type: 'frame', frame, sequence, status, time: machine.sim_time_ms() }, [frame.buffer]);
    lastSeq = sequence;
    lastStatus = status;
  }
}

onmessage = async ({ data }) => {
  try {
    if (data.type === 'start') {
      stop();
      const response = await fetch(new URL('./farad_emu.wasm', import.meta.url));
      if (!response.ok) throw new Error('模拟器文件未找到，请从工作台发布页打开。');
      const { instance } = await WebAssembly.instantiate(await response.arrayBuffer());
      const sim = instance.exports;
      const { firmware, nor } = data;
      if (!sim.sim_reserve(firmware.byteLength, nor?.byteLength ?? 0)) throw new Error('应用映像或 NOR 文件大小不符。');
      new Uint8Array(sim.memory.buffer, sim.sim_firmware_ptr(), firmware.byteLength).set(new Uint8Array(firmware));
      if (nor) new Uint8Array(sim.memory.buffer, sim.sim_nor_ptr(), nor.byteLength).set(new Uint8Array(nor));
      if (!sim.sim_boot()) throw new Error('请选择 8.01.53 已构建的应用映像 main.raw 或 mainDirect.raw。');
      machine = sim;
      lastTime = performance.now();
      debt = 0;
      firstFrame = false;
      lastSeq = lastStatus = -1;
      postMessage({ type: 'running' });
      timer = setInterval(() => {
        try { loop(); }
        catch (error) { stop(); postMessage({ type: 'error', message: error.message }); }
      }, 12);
    } else if (data.type === 'key') {
      machine?.sim_key(data.key, data.down);
    }
  } catch (error) {
    stop();
    postMessage({ type: 'error', message: error.message });
  }
};
