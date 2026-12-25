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
  // Let pending key-up and power events run on slow devices.
  while (debt >= 4000 && performance.now() - now < 8) {
    sequence = machine.sim_step(4000);
    debt -= 4000;
  }
  const status = machine.sim_status();
  if (status & 4) throw new Error('固件在仿真器内触发异常。');
  if (sequence > 0 && (status & 1)) firstFrame = true;
  if (!firstFrame && machine.sim_time_ms() > 6000) {
    throw new Error('未收到液晶画面。请核对应用映像及配套 NOR，或选择内置 Farad 固件。');
  }
  if (sequence !== lastSeq || status !== lastStatus) {
    const pointer = machine.sim_lcd_ptr();
    const frame = new Uint8Array(machine.memory.buffer, pointer, 1024).slice();
    postMessage({ type: 'frame', frame, sequence, status, time: machine.sim_time_ms() }, [frame.buffer]);
    lastSeq = sequence;
    lastStatus = status;
  }
}

async function asset(name, errorMessage) {
  const response = await fetch(new URL(name, import.meta.url));
  if (!response.ok) throw new Error(errorMessage);
  return response.arrayBuffer();
}

onmessage = async ({ data }) => {
  try {
    if (data.type === 'start') {
      stop();
      const [wasm, firmware] = await Promise.all([
        asset('./farad_emu.wasm', '仿真器文件未找到，请从工作台发布页打开。'),
        data.builtIn ? asset('./generated/farad-k10pro.bin', '内置 Farad 固件未找到，请从工作台发布页打开。') : data.firmware,
      ]);
      const { instance } = await WebAssembly.instantiate(wasm);
      const sim = instance.exports;
      const { nor } = data;
      if (!sim.sim_reserve(firmware.byteLength, nor?.byteLength ?? 0)) throw new Error('应用映像或 NOR 文件大小不符。');
      new Uint8Array(sim.memory.buffer, sim.sim_firmware_ptr(), firmware.byteLength).set(new Uint8Array(firmware));
      if (nor) new Uint8Array(sim.memory.buffer, sim.sim_nor_ptr(), nor.byteLength).set(new Uint8Array(nor));
      if (!sim.sim_boot()) throw new Error('无法启动，请选择 UV-K10 Pro 已构建的原始应用映像。');
      machine = sim;
      lastTime = performance.now();
      debt = 0;
      firstFrame = false;
      lastSeq = lastStatus = -1;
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
