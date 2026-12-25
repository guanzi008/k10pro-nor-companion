#!/usr/bin/env python3
"""Feed browser CPS requests to the local 8.01.53 USB fixture."""
import argparse
from pathlib import Path
import struct
import sys

from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_PC, UC_ARM_REG_R0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('variant', choices=('main', 'mainDirect'))
    parser.add_argument('--firmware', type=Path, default=Path(__file__).resolve().parents[2] / 'firmware')
    parser.add_argument('--companion', action='store_true')
    args = parser.parse_args()

    sys.path.insert(0, str(args.firmware.resolve()))
    import sim53

    sim53.install()
    sys.path.insert(0, str(args.archive.resolve() / 'applications'))
    import replay
    from display_panel import AppPanel
    from usb_cdc import attach_usb

    def return_to_caller(cpu, *_):
        cpu.reg_write(UC_ARM_REG_PC, cpu.reg_read(UC_ARM_REG_LR))

    def read_clocks(cpu, *_):
        cpu.mem_write(cpu.reg_read(UC_ARM_REG_R0), struct.pack('<III', *([48_000_000] * 3)))
        return_to_caller(cpu)

    class UsbPanel(AppPanel):
        def capture_reply(self, *_):
            pass

    directory = args.firmware / 'build'
    if args.companion:
        directory /= 'companion'
    panel = UsbPanel((directory / f'{args.variant}.raw').read_bytes(), replay.fixture())
    for address, callback in [(0x0801BA20, read_clocks), (0x0801A348, return_to_caller)]:
        panel.uc.hook_add(UC_HOOK_CODE, callback, begin=address, end=address)
    usb = attach_usb(args.archive, panel)

    for line in sys.stdin:
        chunk = bytes.fromhex(line)
        assert 0 < len(chunk) <= 64
        response = usb.transfer(chunk)
        print(response.hex() if response else '-', flush=True)


if __name__ == '__main__':
    main()
