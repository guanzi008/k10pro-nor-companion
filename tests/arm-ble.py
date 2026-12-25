#!/usr/bin/env python3
"""Replay browser/native BLE requests through the installed 8.01.53 ARM code."""
from pathlib import Path
import math
import struct
import sys

from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_LR, UC_ARM_REG_PC, UC_ARM_REG_R0, UC_ARM_REG_R1

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "firmware"))
from test_companion import (DMA_BUFFER, DMA_COUNT, PA6, RF_AUDIO, SI_PRESENT, SI_RX,
                            SI_TX, Radio, fixture, framed)


variant = sys.argv[2]
board = Radio(variant, fixture(assets="--legacy" not in sys.argv))
board.put(SI_PRESENT, 1)
board.loop()
board.nor[24:40] = "本地中继".encode("gb2312").ljust(16, b"\0")
board.put(0x2000241f, 1)
board.put(0x2000017c, 1)
board.uc.mem_write(0x200022f8, struct.pack("<IbbBBIIi", 125933, ord("N"), ord("E"), 3, 0,
                                          31123333, 121234567, 19))

last_si = b""
frequency = 0


def si_send(cpu, *_):
    global last_si, frequency
    address, size = (cpu.reg_read(reg) for reg in (UC_ARM_REG_R0, UC_ARM_REG_R1))
    last_si = bytes(cpu.mem_read(address, size))
    if last_si[0] == 0x40:
        frequency = int.from_bytes(last_si[2:4], "big")
    board.delay(cpu, None, None, None)


def si_receive(cpu, *_):
    address, size = (cpu.reg_read(reg) for reg in (UC_ARM_REG_R0, UC_ARM_REG_R1))
    reply = bytearray([0x81]) + bytearray(size - 1)
    if size >= 4 and last_si == b"\x42\x01":
        reply[2:4] = frequency.to_bytes(2, "big")
    cpu.mem_write(address, bytes(reply))
    board.delay(cpu, None, None, None)


for pc, hook in ((SI_TX, si_send), (SI_RX, si_receive), (0x0801D890, board.delay)):
    board.uc.hook_add(UC_HOOK_CODE, hook, begin=pc, end=pc)

def rtc_ready(cpu, *_):
    cpu.reg_write(UC_ARM_REG_R0, 0)
    cpu.reg_write(UC_ARM_REG_PC, cpu.reg_read(UC_ARM_REG_LR))


# Complete RTC peripheral handshakes while the original HELLO handler runs.
for pc in (0x0801BA50, 0x0801BA98):
    board.uc.hook_add(UC_HOOK_CODE, rtc_ready, begin=pc, end=pc)


def audio_blocks():
    board.put(RF_AUDIO, 1)
    board.gpio.registers["A"][20] |= PA6
    board.direct_tick()
    for block in range(12):
        half = block % 2
        samples = [2048 + round(700 * math.sin(2 * math.pi * (96 * block + at) / 12)) for at in range(96)]
        board.uc.mem_write(DMA_BUFFER + half * 192, struct.pack("<96H", *samples))
        board.put_u32(DMA_COUNT, 96 if not half else 192)
        board.direct_tick()
    board.put(RF_AUDIO, 0)
    board.gpio.registers["A"][20] &= ~PA6
    board.direct_tick()
    return board.replies()


for line in sys.stdin:
    item = line.strip()
    if item == "audio":
        replies = audio_blocks()
    elif item == "settle":
        board.wait(155)
        replies = board.replies()
    else:
        replies = board.inject(bytes.fromhex(item))
    print(b"".join(framed(command, payload) for command, payload in replies).hex() or "-", flush=True)
