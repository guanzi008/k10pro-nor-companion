#!/usr/bin/env python3
"""Capture main, app list, plugin and stock return through the project's CPU replay."""

import argparse
import base64
import json
from pathlib import Path
import struct
import sys


def capture(root, archive, firmware_name):
    sys.path.insert(0, str(root / 'firmware'))
    import sim53

    sim53.install()
    sys.path.insert(0, str(archive / 'applications'))
    import replay
    from display_panel import AppPanel
    from panel_checks import exit_to_stock
    from unicorn.arm_const import UC_ARM_REG_R0

    build = root / 'firmware/build'
    nor = replay.fixture()
    system = (build / 'system.bin').read_bytes()
    nor[0x304000:0x304000 + len(system)] = system
    plugin = (root / 'plugins/host/examples/sysinfo.k10app').read_bytes()
    size, _, fixups = struct.unpack_from('<HHH', plugin, 6)
    base_size = 32 + size + 2 * fixups
    assert plugin[base_size:base_size + 4] == b'KX01'
    panel = AppPanel((build / firmware_name).read_bytes(), nor)
    assert panel.send(255) == (0, b'')
    assert panel.send(2, 0, bytes(4) + plugin[:base_size]) == (0, b'')
    image = plugin[base_size + 12:]
    for position in range(0, len(image), 256):
        assert panel.send(4 + position // 256, 0, plugin[12:16] + image[position:position + 256]) == (0, b'')

    def frame():
        assert len(panel.frames[-1]) == 1024 and any(panel.frames[-1])
        return base64.b64encode(panel.frames[-1]).decode('ascii')

    panel.run(0x08015890, registers=((UC_ARM_REG_R0, 0),), max_instructions=550000)
    panel.run(0x0801734c, max_instructions=550000)
    frames = {'home': frame()}
    panel.press_8(140)
    assert replay.byte(panel, replay.STATE_VIEW) == 1
    assert any('SystemInfo' in line for line in panel.text)
    frames['apps'] = frame()
    panel.key(17)
    assert replay.byte(panel, replay.STATE_VIEW) == 2
    assert any('8.01.53' in line for line in panel.text)
    frames['info'] = frame()
    exit_to_stock(panel)
    frames['returned'] = frame()
    assert frames['home'] != frames['apps'] and frames['apps'] != frames['info']
    assert frames['returned'] != frames['info']
    return frames


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--archive', type=Path, required=True)
    parser.add_argument('--output', type=Path, default=Path(__file__).resolve().parents[1] / 'web/sim/replay.json')
    args = parser.parse_args()
    result = {name: capture(args.root, args.archive, image) for name, image in (
        ('standard', 'main.raw'), ('direct', 'mainDirect.raw'),
    )}
    args.output.write_text(json.dumps(result, separators=(',', ':')) + '\n')
    print('8.01.53 standard and direct: main, long 8, MENU/SystemInfo, EXIT without reset')


if __name__ == '__main__':
    main()
