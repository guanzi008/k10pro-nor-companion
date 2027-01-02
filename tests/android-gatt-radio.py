#!/usr/bin/env python3
"""Connect the installed APK to the ARM fixture through Android's BLE stack."""

import argparse
import asyncio
import re
import subprocess
import sys
import time
from pathlib import Path
from threading import Event
from xml.etree import ElementTree

from bumble.att import ATT_Error, ErrorCode
from bumble.core import AdvertisingData
from bumble.device import Device
from bumble.gatt import Characteristic, CharacteristicValue, Service
from bumble.hci import Address
from bumble.transport import open_transport


PACKAGE = "io.github.guanzi008.k10companion"
ACTIVITY = f"{PACKAGE}/io.github.f0c.k10bleplus.MainActivity"
finished = Event()
AUDIO_FRAMES = 300
ROBOT = None
FRAME_MS = 40
UI_DUMP = "/data/local/tmp/k10-gatt.xml"


class Android:
    def __init__(self, adb, serial):
        self.command = [adb, "-s", serial]

    def run(self, *args):
        return subprocess.check_output([*self.command, *args], timeout=30)

    def find(self, label, timeout=20, *, prefix=False, contains=False):
        deadline = time.monotonic() + timeout
        while True:
            self.run("shell", "uiautomator", "dump", UI_DUMP)
            ui = ElementTree.fromstring(self.run("exec-out", "cat", UI_DUMP))
            labels = []
            for node in ui.iter("node"):
                text = node.get("text") or node.get("content-desc")
                if text and ((contains and label in text) or (text.startswith(label) if prefix else text == label)):
                    return node
                if text:
                    labels.append(text)
            if time.monotonic() >= deadline:
                raise AssertionError(f"Missing {label!r}: {labels}")

    def tap(self, label):
        x0, y0, x1, y1 = (int(value) for value in re.findall(r"\d+", self.find(label).get("bounds")))
        self.run("shell", "input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))


def check_display(android, saved=False, compact=False):
    if compact:
        android.find("实时频率 · 等待完整状态", timeout=20)
    elif saved:
        android.find("已保存频率 · 等待实时同步", timeout=20)
    else:
        android.find("CH-001", prefix=True)
    for frequency in ("435.00000", "145.37500"):
        android.find(frequency)
    android.run("shell", "uiautomator", "dump", UI_DUMP)
    screen = ElementTree.fromstring(android.run("exec-out", "cat", UI_DUMP))
    labels = [node.get("text") for node in screen.iter("node")]
    assert "144.64000" not in labels and "---.-----" not in labels, labels
    assert ("已保存频率 · 等待实时同步" in labels) == saved, labels
    assert ("实时频率 · 等待完整状态" in labels) == compact, labels
    assert "435.00000" in labels and "145.37500" in labels, labels
    print("A 435.00000 B 145.37500", "saved" if saved else "compact" if compact else "live", flush=True)


def check_side(android, side, frequency):
    android.tap(side)
    deadline = time.monotonic() + 14
    while True:
        android.run("shell","uiautomator","dump",UI_DUMP)
        tree = ElementTree.fromstring(android.run("exec-out","cat",UI_DUMP))
        if any(n.get("text")==frequency and n.get("class")=="android.widget.EditText" for n in tree.iter("node")):
            print("Selected", side, frequency, flush=True)
            return
        if time.monotonic() > deadline:
            raise AssertionError([(n.get('class'),n.get('text')) for n in tree.iter('node') if n.get('text')])


def check_sstv(android, start_stream):
    android.tap("镜像")
    android.tap("SSTV")
    android.find("SSTV 慢扫描电视")
    android.find("导入 WAV 解码")
    def totals():
        label = android.find("图片 ", prefix=True).get("text")
        return tuple(map(int, re.findall(r"\d+", label)))
    def toggle(on):
        node = android.find("实时接收")
        tree = ElementTree.fromstring(android.run("exec-out", "cat", UI_DUMP))
        def center_y(n):
            _, top, _, bottom = map(int, re.findall(r"\d+", n.get("bounds")))
            return (top + bottom) // 2
        switch = min((n for n in tree.iter("node") if n.get("checkable") == "true"),
                     key=lambda n: abs(center_y(n) - center_y(node)))
        if (switch.get("checked") == "true") != on:
            left, top, right, bottom = map(int, re.findall(r"\d+", switch.get("bounds")))
            assert top <= center_y(node) <= bottom
            android.run("shell", "input", "tap", str((left+right)//2), str((top+bottom)//2))
    def shot(name):
        if options.shots:
            options.shots.mkdir(exist_ok=True, parents=True)
            (options.shots/(name+".png")).write_bytes(android.run("exec-out","screencap","-p"))
    pics, recs = totals()
    toggle(True)
    android.find("等待 SSTV 图像信号", timeout=15)
    start_stream()
    android.find("Robot 36 · ", prefix=True, timeout=25)
    android.find("Live SSTV", timeout=12)
    shot("sstv-live")
    print("Dedicated SSTV view: live Robot 36 preview", flush=True)
    counter = android.find(f"接收 {AUDIO_FRAMES} 帧", timeout=100, prefix=True).get("text")
    assert "丢失 0 帧" in counter and "播放异常" not in counter, counter
    print(counter, flush=True)
    android.find(f"图片 {pics+1} · 录音 ", prefix=True)
    toggle(False)
    android.find(f"图片 {pics+1} · 录音 {recs+1}")
    android.find("SSTV_Robot36", prefix=True)
    shot("sstv-gallery")
    print("SSTV gallery and recording both incremented", flush=True)


def check_audio(android, start_stream, retune=False):
    def toggle(label, target):
        android.run("shell","uiautomator","dump",UI_DUMP)
        tree = ElementTree.fromstring(android.run("exec-out","cat",UI_DUMP))
        def center(n):
            x,y,r,b=map(int,re.findall(r"\d+",n.get("bounds")))
            return (x+r)//2, (y+b)//2
        node = next(n for n in tree.iter("node") if n.get("text")==label)
        switch = min((n for n in tree.iter('node') if n.get('checkable')=='true'),
                     key=lambda n:abs(center(n)[1]-center(node)[1]))
        x,y = center(switch)
        assert abs(y-center(node)[1]) < 105
        if (switch.get("checked")=="true") != target:
            android.run("shell","input","tap",str(x),str(y))
    for _ in range(4):
        try:
            android.find("Receive Audio", timeout=1)
            break
        except AssertionError:
            android.run("shell","input","swipe","525","1850","525","700","400")
    toggle("Receive Audio", True)
    try:
        android.find("Monitor on Phone Speaker", timeout=3)
    except AssertionError:
        android.run("shell","input","swipe","525","1910","525","1240","460")
        android.find("Monitor on Phone Speaker", timeout=12)
    toggle("Monitor on Phone Speaker", True)
    if retune:
        # Locate the step button before starting the timed carrier. On short
        # screens it may be just above the audio card or below the VFO rows.
        for attempt in range(6):
            try:
                step = android.find("+12.5 kHz",timeout=1)
                break
            except AssertionError:
                android.run("shell","input","swipe","520","840","520","1180","650")
        else:
            android.run("shell","input","swipe","520","1550","520","990","680")
            step = android.find("+12.5 kHz",timeout=3)
        x,y,r,b = map(int,re.findall(r"\d+",step.get("bounds")))
    def media_counts():
        android.run("shell","uiautomator","dump",UI_DUMP)
        tree = ElementTree.fromstring(android.run("exec-out","cat",UI_DUMP))
        text = " ".join(n.get("text","") for n in tree.iter("node"))
        def count(label):
            match = re.search(r"(\d+) " + label, text)
            return int(match.group(1)) if match else 0
        return count("recordings"), count("SSTV")
    if not retune:
        recorded, prior = media_counts()
    start_stream()
    if ROBOT is not None:
        line = android.find("SSTV · Robot 36",timeout=25,prefix=True)
        print("Live progressive decode",line.get("text"),flush=True)
    if retune:
        time.sleep(2)
        android.run("shell","input","tap",str((x+r)//2),str((y+b)//2))
        try:
            android.find("接收 ",timeout=2,prefix=True)
        except AssertionError:
            android.run("shell","input","swipe","520","1700","520","850","580")
    counter = android.find(f"接收 {AUDIO_FRAMES} 帧", timeout=175, prefix=True).get("text")
    assert "丢失 0 帧" in counter and "播放异常" not in counter and "监听" in counter, counter
    print("Audio via Android AudioTrack", counter, flush=True)
    android.find(f"监听 {AUDIO_FRAMES * FRAME_MS // 1000} 秒", timeout=6, contains=True)
    if ROBOT is not None:
        android.find(f"{prior+1} SSTV",timeout=12,contains=True)
        assert media_counts()[1] == prior+1
        print("Robot 36 saved in live SSTV gallery",flush=True)
    # The pinned title and log areas vary with density. Derive both
    # swipe endpoints from the largest vertical scroll container.
    def scroll_to(label, top):
        for _ in range(5):
            android.run("shell","uiautomator","dump",UI_DUMP)
            ui = ElementTree.fromstring(android.run("exec-out","cat",UI_DUMP))
            if any(n.get("text")==label for n in ui.iter("node")): return
            regions=[list(map(int,re.findall(r"\d+",n.get("bounds"))))
                     for n in ui.iter("node") if n.get("scrollable")=="true"]
            left,y,right,b=max(regions,key=lambda box:box[3]-box[1])
            x=str((left+right)//2)
            start,end=str(y+(b-y)//6),str(b-(b-y)//6)
            if not top: start,end=end,start
            android.run("shell","input","swipe",x,start,x,end,"450")
        android.find(label,timeout=3)
    scroll_to("7.60 V",True)
    android.find("7.60 V")
    if retune: android.find("435.01250", timeout=6)
    print("Gauge and A/B still displayed after stream", flush=True)
    scroll_to("Receive Audio",False)
    toggle("Receive Audio", False)
    android.find("Off", timeout=8)
    if not retune:
        android.find(f"{recorded+1} recordings",timeout=10,contains=True)
        print("Saved new recording", recorded+1, flush=True)


def exercise(android, apk, address, variant, mtu, write_without_response, missing_hello, saved_only, compact_only, audio, retune):
    android.run("shell", "am", "force-stop", PACKAGE)
    android.run("install", "-r", "-g", str(apk))
    android.run("shell","cmd","locale","set-app-locales",PACKAGE,"--user","0","--locales","en-US")
    android.run("shell", "am", "start", "-W", "-n", ACTIVITY)
    try:
        android.tap("实时电台")
        try:
            android.find("管理",timeout=52); android.tap("管理")
        except AssertionError:
            android.tap("连接")
        time.sleep(0.7)
        if options.shots: (options.shots/"after-manage.png").write_bytes(android.run("exec-out","screencap","-p"))
        # Scan for this variant if the app has not already reconnected to it.
        identity = f"8.01.53 · ATT MTU {mtu} · {mtu - 3} B"
        try:
            android.find(identity, timeout=8)
        except AssertionError:
            # A previous run may have left the other simulated model saved.
            try:
                android.find("Disconnect", timeout=2)
                android.tap("Disconnect")
                android.find("Not Connected")
            except AssertionError:
                pass
            android.tap("Scan")
            android.tap(address)
        android.find(identity)
        if not saved_only and not compact_only:
            android.find("工作台实时状态已同步", timeout=38, contains=True)
        if missing_hello:
            print(f"{variant}: lost FFF3 HELLO recovered without a manual reconnect", flush=True)
        mode = "write without response" if write_without_response else "write with response"
        print(f"{variant}: Android GATT handshake at MTU {mtu}, {mode}", flush=True)
        android.tap("Done & Return")
        check_display(android, saved_only, compact_only)
        if saved_only or compact_only:
            return
        android.find("7.60 V")
        if options.long_name:
            android.find("八字中文频道测试",contains=True)
            android.find("A一二三四五六七B",contains=True)
            print("Live A/B 16-byte GB2312 names OK",flush=True)
        print("Battery 7.60 V", flush=True)
        if options.cache:
            android.tap("镜像")
            android.tap("SSTV")
            def live(on):
                node=android.find("实时接收")
                tree=ElementTree.fromstring(android.run("exec-out","cat",UI_DUMP))
                def center(n):
                    a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds")))
                    return (a+c)//2,(b+d)//2
                sw=min((n for n in tree.iter("node") if n.get("checkable")=="true"),
                       key=lambda n:abs(center(n)[1]-center(node)[1]))
                assert sw.get("enabled")=="true"
                if (sw.get("checked")=="true")!=on:
                    android.run("shell","input","tap",*map(str,center(sw)))
                if on: android.find("等待 SSTV 图像信号",timeout=14)
            if options.cache56: live(True)
            android.tap("手台录制")
            android.find("手台正在录制",prefix=True)
            android.tap("停止手台任务")
            android.find("手台录制")
            if options.cache56: live(True)
            android.tap("取回并解码")
            android.find("录音已保存",prefix=True,timeout=45)
            android.tap("取回并解码")
            android.find("当前没有缓存录音",timeout=12)
            if options.shots:
                (options.shots/"cache.png").write_bytes(android.run("exec-out","screencap","-p"))
            if options.cache56:
                live(True)
                live(False)
                print("Live SSTV -> record -> live -> fetch -> live OK",flush=True)
            print("APK recorded, replayed dropped page, saved WAV and confirmed NOR cleanup",flush=True)
            return
        if options.theme:
            def capture(name):
                time.sleep(.5)
                if options.shots:
                    (options.shots/(name+".png")).write_bytes(android.run("exec-out","screencap","-p"))
            android.tap("设置")
            android.find("Light")
            for mode in ("Light","Dark"):
                android.tap(mode)
                android.find("8.01.53 · 工作台已就绪")
                capture("settings-"+mode)
                android.tap("镜像")
                android.find("RSSI 157",contains=True)
                capture("mirror-"+mode)
                android.tap("槽位")
                android.find("应用目录",contains=True,timeout=30)
                android.find("已连接 · 蓝牙")
                capture("slots-"+mode)
                android.tap("固件")
                android.find("安装主固件",contains=True,timeout=35)
                capture("firmware-"+mode)
                android.tap("设置")
            android.run("shell","am","force-stop",PACKAGE)
            android.run("shell","am","start","-W","-n",ACTIVITY)
            android.tap("设置")
            android.find("Light")
            capture("restarted")
            android.tap("System")
            try:
                for value in ("yes","no"):
                    android.run("shell","cmd","uimode","night",value)
                    android.find("Light")
                    capture("system-"+value)
            finally:
                android.run("shell","cmd","uimode","night","auto")
            print("Theme switch with BLE, restart and system night mode OK",flush=True)
            return
        if options.settings and not options.tnc:
            android.tap("设置")
            android.find("8.01.53 · 工作台已就绪")
            android.tap("进入固件页")
            android.find("安装主固件",contains=True,timeout=35)
            android.tap("设置")
            android.tap("Read Radio")
            android.find("设置已读取",timeout=18)
            if options.shots:(options.shots/"settings.png").write_bytes(android.run("exec-out","screencap","-p"))
            android.tap("检查资源")
            android.find("应用目录",contains=True,timeout=30)
            if options.shots:(options.shots/"slots.png").write_bytes(android.run("exec-out","screencap","-p"))
            android.find("已连接 · 蓝牙")
            android.tap("镜像")
            android.find("RSSI 157",contains=True)
            print("Settings → firmware → settings read → slots → mirror, BLE retained",flush=True)
            return
        if options.tnc:
            android.tap("地图")
            android.tap("TNC")
            android.find("N0TEST-7",contains=True)
            def toggleAt(label):
                node=android.find(label)
                y0,y1=map(int,re.findall(r"\d+",node.get("bounds"))[1::2])
                tree=ElementTree.fromstring(android.run("exec-out","cat",UI_DUMP))
                def location(n):
                    x,y,r,b=map(int,re.findall(r"\d+",n.get("bounds")))
                    return (x+r)//2,(y+b)//2
                x,y=min((location(n) for n in tree.iter("node") if n.get("checkable")=="true"),
                    key=lambda xy:abs(xy[1]-(y0+y1)//2))
                assert abs(y-(y0+y1)//2)<92
                android.run("shell","input","tap",str(x),str(y))
            toggleAt("K10 Pro 全功能")
            android.tap("确认开启")
            android.find("全功能已开启",contains=True)
            if options.relay:
                android.tap("镜像")
                android.find("RSSI 157",contains=True)
                android.find("-81.5 dBm",contains=True)
                if options.shots:(options.shots/"meter.png").write_bytes(android.run("exec-out","screencap","-p"))
                audio()
                assert finished.wait(22),"missing relay transmissions"
                android.tap("地图")
                android.tap("TNC")
                android.find("中继 2",contains=True)
                android.find("回执 1",contains=True)
                android.find("重复 1",contains=True)
                if options.shots:(options.shots/"relay.png").write_bytes(android.run("exec-out","screencap","-p"))
                print("Idle mirror: live RSSI, burst, ACK priority, duplicate and busy recovery OK",flush=True)
                if options.relay_edges:
                    audio("relay-stale")
                    android.find("信道已切换",timeout=10,contains=True)
                    audio("relay-check-stale")
                    # Let a full 07B1 poll observe the return to the original VFO.
                    time.sleep(3.3)
                    audio("relay-other-vfo")
                    android.find("无法确认同频收发",timeout=12,contains=True)
                    audio("relay-check-other-vfo")
                    print("A selected, B receiving elsewhere: no cross-channel relay",flush=True)
                    time.sleep(3.3)
                    audio("relay-lost")
                    android.find("发射未确认",timeout=18,contains=True)
                    audio("relay-check-lost")
                    time.sleep(1)
                    print("Queued channel switch skipped; no resend after a lost TX confirmation",flush=True)
                toggleAt("K10 Pro 全功能")
                if options.settings:
                    android.tap("过境")
                    android.find("中国空间站",contains=True)
                    android.tap("中国空间站")
                    if options.shots:(options.shots/"pass.png").write_bytes(android.run("exec-out","screencap","-p"))
                    android.tap("更新")
                    android.find("检查更新",contains=True,timeout=30)
                    android.tap("设置")
                    android.find("8.01.53 · 工作台已就绪")
                    android.tap("进入固件页")
                    android.find("安装主固件",contains=True,timeout=30)
                    android.tap("设置")
                    android.tap("Read Radio")
                    android.find("设置已读取")
                    toggleAt("Dual Watch (TDR)")
                    time.sleep(4)
                    android.find("Unsaved changes")
                    android.tap("Read Radio")
                    android.find("重新读取手台设置？")
                    android.tap("取消")
                    android.find("Unsaved changes")
                    if options.shots:(options.shots/"settings.png").write_bytes(android.run("exec-out","screencap","-p"))
                    android.tap("检查资源")
                    android.find("应用目录",contains=True,timeout=30)
                    if options.shots:(options.shots/"slots.png").write_bytes(android.run("exec-out","screencap","-p"))
                    android.find("已连接 · 蓝牙")
                    print("Pass, updates, firmware, settings draft across polling and slots OK",flush=True)
                return
            toggleAt("后台接收与转发")
            time.sleep(1)
            services=android.run("shell","dumpsys","activity","services",PACKAGE).decode()
            assert "AprsBackground" in services and "isForeground=true" in services
            if options.shots:(options.shots/"tnc.png").write_bytes(android.run("exec-out","screencap","-p"))
            android.run("shell","input","keyevent","KEYCODE_HOME")
            time.sleep(2)
            android.run("shell","am","start","-W","-n",ACTIVITY)
            android.find("已连接 · 蓝牙")
            android.tap("TNC")
            toggleAt("后台接收与转发")
            if options.persist:
                # A fresh process must re-identify the same radio before restore.
                android.run("shell","am","force-stop",PACKAGE)
                time.sleep(1)
                android.run("shell","am","start","-W","-n",ACTIVITY)
                android.tap("地图")
                android.tap("TNC")
                android.find("全功能已恢复",timeout=58,contains=True)
                print("Re-read matching radio and restored confirmed APRS features",flush=True)
            toggleAt("K10 Pro 全功能")
            android.tap("Messages")
            android.find("发送短信")
            if options.shots:(options.shots/"sms.png").write_bytes(android.run("exec-out","screencap","-p"))
            print("TNC config, full mode, foreground service, Home and SMS form OK",flush=True)
            return
        if options.shortwave:
            android.tap("短波")
            android.find("已就绪",contains=True)
            android.tap("调谐")
            android.find("7.100000 MHz",contains=True)
            android.tap("14.270 USB")
            android.tap("调谐")
            android.find("14.270000 MHz",contains=True)
            android.tap("退出")
            check_display(android)
            print("Si4732: status, AM, USB, close, A/B readback OK",flush=True)
            return
        if options.sstv:
            check_sstv(android, audio)
            return
        if options.usb_absent:
            android.tap("槽位")
            android.find("应用与资源", contains=True)
            android.tap("有线 USB")
            android.tap("切换")
            time.sleep(1)
            if options.shots:
                options.shots.mkdir(exist_ok=True, parents=True)
                (options.shots/"usb-absent.png").write_bytes(android.run("exec-out","screencap","-p"))
            android.find("未找到", timeout=5, contains=True)
            android.find("已连接 · 蓝牙", timeout=4)
            print("No USB radio: installer retained BLE connection", flush=True)
            if not options.mirror:
                return
        if options.mirror:
            android.tap("镜像")
            android.find("帧/秒",contains=True)
            android.find("MENU")
            android.find("PTT")
            if options.shots:
                options.shots.mkdir(exist_ok=True,parents=True)
                (options.shots/"mirror.png").write_bytes(android.run("exec-out","screencap","-p"))
            android.run("shell","input","swipe","520","2030","520","780","400")
            node = android.find("手机收听")
            y0,y1 = map(int,re.findall(r"\d+",node.get("bounds"))[1::2])
            width = int(android.run("shell","wm","size").decode().splitlines()[-1].split(": ")[1].split("x")[0])
            assert "手机麦克风" not in android.run("exec-out","cat",UI_DUMP).decode()
            android.run("shell","input","tap",str(width-113),str((y0+y1)//2))
            android.find("手机收听 · 手台静音")
            audio()
            assert finished.wait(35), "missing audio frames"
            if options.mirror_reconnect:
                audio()
                # The label can change twice during a UIAutomator dump.
                time.sleep(4)
                android.find("手机收听 · 手台静音",timeout=42)
                print("Mirror resumed on the same radio",flush=True)
            node=android.find("手机收听")
            y0,y1=map(int,re.findall(r"\d+",node.get("bounds"))[1::2])
            if options.shots: (options.shots/"listen.png").write_bytes(android.run("exec-out","screencap","-p"))
            android.run("shell","input","tap",str(width-113),str((y0+y1)//2))
            android.find("已恢复手台播放")
            android.run("shell","input","swipe","520","800","520","2030","400")
            android.tap("实时电台")
            check_display(android)
            print("Android mirror and speaker switch OK",flush=True)
            return
        check_side(android,"B","145.37500")
        check_side(android,"A","435.00000")
        if audio:
            check_audio(android, audio, retune)
            return
        android.tap("信道")
        android.tap("64")
        android.tap("Read Radio")
        android.find("已读到 ", prefix=True)
        original = "八字中文频道测试" if options.long_name else "本地中继"
        android.tap(original)
        android.tap(original)
        android.run("shell", "input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * len(original))
        name = "K10-ABCDEFGHIJKLMNOP"[:16] if options.long_name else ("GATT53" if variant == "main" else "DIRECT53")
        android.run("shell", "input", "text", name)
        android.run("shell", "input", "keyevent", "KEYCODE_BACK")
        android.tap("Save")
        android.tap("Write Radio")
        android.find("已写入并核对 1 个信道")
        android.tap("Read Radio")
        android.find("已读到 ", prefix=True)
        android.find(name)
        print(f"{variant}: Chinese channel received, edit saved and read back", flush=True)
        android.tap("镜像")
        android.tap("实时电台")
        try:
            android.find("管理",timeout=52); android.tap("管理")
        except AssertionError:
            android.tap("连接")
        android.tap("Disconnect")
        android.find("Not Connected")
        android.tap("Reconnect")
        android.find(identity)
        android.find("工作台实时状态已同步", timeout=38, contains=True)
        android.tap("Done & Return")
        check_display(android)
        android.tap("信道")
        android.tap("Read Radio")
        android.find("已读到 ", prefix=True)
        android.find(name)
        print(f"{variant}: manual reconnect and channel readback passed", flush=True)
    finally:
        android.run("shell", "am", "force-stop", PACKAGE)


async def serve(radio, board, incoming, notify, payload, missing_hello, missing_status, saved_only, audio, outage, retune, drop_long, drop_audio_ack):
    count = 0
    tuned = False
    old_status = None
    dropped_reads = 0
    echoed = 0
    until = None
    recovering = False
    drop_stop = options.drop_stop_ack
    drop_page = options.cache
    drop_ops = {1,2} if options.cache and options.drop_task_ack else set()
    tx=0
    while True:
        request, link = await incoming.get()
        if options.relay and request.startswith("abcd8800dd02") and tx==0:
            # Emulate an explicit busy rejection before CPS submission.
            body=bytes.fromhex("de02040001000000")
            crc=65535
            for b in body:
                crc^=b
                for _ in range(8):
                    crc=(crc>>1) ^ (0x8408 if crc&1 else 0)
            await radio.notify_subscriber(link,notify,b"\xab\xcd\x08\x00"+body+(crc^65535).to_bytes(2,"little")+b"\xdc\xba")
            tx=1
            print("Simulated busy response before RF entry",flush=True)
            continue
        if request == "audio-next" and ROBOT is not None:
            size = 177 if drop_long else 241
            reply = ROBOT[count*size:(count+1)*size].hex().encode()
        else:
            board.stdin.write((request + "\n").encode())
            await board.stdin.drain()
            reply = (await board.stdout.readline()).strip()
        if not reply:
            raise RuntimeError("ARM fixture stopped during BLE communication")
        if options.cache and reply.startswith(b"abcd1c00d507") and reply[16:18]==b"01":
            board.stdin.write(b"cache-samples\n")
            await board.stdin.drain()
            assert (await board.stdout.readline()).strip()==b"-"
        if reply.startswith(b"abcd1c00d507") and int(reply[16:18],16) in drop_ops:
            op=int(reply[16:18],16)
            drop_ops.remove(op)
            print("Dropped task ACK",op,flush=True)
            continue
        if options.cache56 and reply[8:12]==b"bd07" and len(reply)>112:
            print("Truncated 07BD",len(reply)//2,"to final 56 B",flush=True)
            await radio.notify_subscriber(link,notify,bytes.fromhex(reply.decode())[-56:])
            continue
        if drop_page and reply[8:12]==b"bd07" and reply[16:18]==b"02" and reply[32:40]==b"03000000":
            drop_page=False
            print("Dropped NOR page 3 notification",flush=True)
            continue
        if options.tune_loss and not tuned and reply.startswith(b"abcd6400b107"):
            old_status = bytes.fromhex(reply.decode())[:108]
        if retune and reply.startswith(b"abcd0600d107"):
            assert 0 < count < AUDIO_FRAMES and reply[16:18] == b"00", (count,reply)
            # The newly selected carrier opens squelch again. Preserve the
            # complete wire stream, including close/open indications.
            for op in (b"ticks 5", b"audio-open"):
                board.stdin.write(op + b"\n")
                await board.stdin.drain()
                follow = (await board.stdout.readline()).strip()
                if follow != b"-":
                    reply += follow
            tuned = True
            print("ARM acknowledged tune during audio at frame",count,flush=True)
            if options.tune_loss:
                # Lose the Tune ACK only. Preserve close/open audio events.
                assert old_status is not None
                reply = reply[28:] or b"-"
                print("Lost Tune ACK, keeping following carrier events",flush=True)
        if tuned and reply.startswith(b"abcd6400b107"):
            assert int.from_bytes(bytes.fromhex(reply[80:88].decode()),"little")==43501250
            if options.tune_loss:
                current = bytes.fromhex(reply.decode())[:108]
                assert current[27] & 128 and current[27] != old_status[27]
                if dropped_reads < 2:
                    dropped_reads += 1
                    for start in range(0,len(old_status),payload):
                        await radio.notify_subscriber(link,notify,old_status[start:start+payload])
                    print("Replaced tagged read with delayed pre-tune status",dropped_reads,flush=True)
                    continue
                echoed += 1
            print("Confirmed 435.01250 MHz from live ARM status",flush=True)
        if reply.startswith(b"abcd1800d907") and (not options.mirror or request[28:30]!="ff"):
            board.stdin.write(b"wait-side\n")
            await board.stdin.drain()
            assert (await board.stdout.readline()).strip() == b"-"
        if reply.startswith(b"abcd3800bd02") and missing_hello:
            print("Dropping first HELLO response", flush=True)
            missing_hello = False
            continue
        if drop_stop and request.startswith("abcd0600e007020000"):
            assert reply.startswith(b"abcd1000e1070c000000")
            print("Dropped first 07E1 stop ACK",flush=True)
            drop_stop=False
            continue
        if drop_audio_ack and request.startswith("abcd0600e007020001"):
            assert reply.startswith(b"abcd1000e1070c000001")
            print("Dropped 07E1 start reply",flush=True)
            drop_audio_ack = False
            continue
        if outage and reply[8:12] in (b"b107",b"db07",b"d002",b"d202"):
            if until is None:
                until = time.monotonic() + 17
            if time.monotonic() < until:
                print("Simulated empty FFF3", reply[8:12].decode(), flush=True)
                continue
        if reply.startswith(b"abcd6400b107") and missing_status:
            print("Dropping real-time status response", flush=True)
            missing_status -= 1
            continue
        if reply.startswith(b"abcd0c00db07"):
            assert len(reply) == 40  # 20 B on the wire
            print("Single notification for both VFOs", flush=True)
            if saved_only:
                continue
        if options.relay_edges and request.startswith("abcd8800dd02") and tx>=4:
            assert tx==4 and bytes.fromhex(reply.decode())[8]==0
            tx+=1
            print("Dropping 02DE after accepted TX",flush=True)
            continue
        if reply != b"-" and link is not None:
            data = bytes.fromhex(reply.decode())
            offset = 0
            while offset < len(data):
                length = 8 + int.from_bytes(data[offset+2:offset+4],"little")
                frame = data[offset:offset+length]
                for start in range(0,len(frame),payload):
                    await radio.notify_subscriber(link, notify, frame[start:start + payload])
                offset += length
            if options.relay and request.startswith("abcd8800dd02"):
                print("APRS result",data[8],flush=True)
                assert data[8]==0
                tx+=1
                if tx==4:
                    board.stdin.write(b"relay-check\n")
                    await board.stdin.drain()
                    assert (await board.stdout.readline()).strip()==b"-"
                    finished.set()
            if request == "audio-open" and drop_long:
                # Lose every long notification but leave control traffic and
                # squelch events intact. Advance the ARM counters, not a mock.
                for n in range(8):
                    board.stdin.write(b"audio-next\n")
                    await board.stdin.drain()
                    lost = bytes.fromhex((await board.stdout.readline()).decode())
                    assert len(lost)==241 and lost[4:6]==b"\xe6\x07"
                    if n in (1,3,7):
                        await radio.notify_subscriber(link,notify,lost[:32])
                print("Lost 8 x 241 B including 3 truncated notifications, carrier still open", flush=True)
                recovering = True
            elif recovering and request.startswith(("abcd0600e00702000180", "abcd0600e007020001a0")):
                assert data[8:11] == bytes((0,1,1))
                print("Android selected 177 B without interrupting capture",flush=True)
                recovering = False
                stream_start = asyncio.get_running_loop().time()
                incoming.put_nowait(("audio-next",link))
            elif request == "audio-open":
                if options.mirror:
                    board.stdin.write(b"phone-muted\n")
                    await board.stdin.drain()
                    assert (await board.stdout.readline()).strip()==b"-"
                if ROBOT is not None:
                    board.stdin.write(b"audio-compact\n")
                    await board.stdin.drain()
                    assert (await board.stdout.readline()).strip()==b"-"
                stream_start = asyncio.get_running_loop().time()
                incoming.put_nowait(("audio-next", link))
            elif request == "audio-next":
                count += 1
                # Keep serving control reads between frames. A full-frame
                # delay every fourth notification models BLE jitter.
                assert len(data) == (241 if FRAME_MS == 70 else 177), len(data)
                jitter = 0.006 if ROBOT is not None or FRAME_MS == 70 else 0.035
                when = stream_start + FRAME_MS / 1000 * count + (jitter if count % 4 == 1 else 0)
                op = "audio-close" if count == AUDIO_FRAMES else "audio-next"
                asyncio.get_running_loop().call_at(when, incoming.put_nowait, (op, link))
            elif request == "audio-close":
                assert not retune or tuned
                if options.tune_loss: assert dropped_reads==2 and echoed>=2
                print("Delivered",count,"ARM frames over GATT",flush=True)
                finished.set()


async def run(args):
    address = "C0:12:34:56:78:53" if args.variant == "main" else "C0:12:34:56:78:54"
    name = "UV-K10Pro-SIM"
    android = Android(args.adb, args.serial)
    payload = args.mtu - 3
    fixture = Path(__file__).with_name("arm-ble.py")
    board = await asyncio.create_subprocess_exec(
        sys.executable, fixture, args.archive.resolve(), args.variant, "--turnaround", *(["--panel"] if args.mirror or args.relay or args.settings or args.theme else []), *(["--long-name"] if args.long_name else []), *([] if args.preinstalled else ["--install"]),
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE)
    try:
        async with await open_transport(f"tcp-client:127.0.0.1:{args.hci_port}") as hci:
            radio = Device.with_hci(name, Address(address), hci.source, hci.sink)
            radio.gatt_server.max_mtu = args.mtu
            incoming = asyncio.Queue()

            active = []
            loop = asyncio.get_running_loop()

            resumed = asyncio.Event()

            def start_stream(command="relay-rx"):
                if args.relay:
                    loop.call_soon_threadsafe(incoming.put_nowait,(command,active[-1]))
                    return
                if args.mirror_reconnect and finished.is_set():
                    asyncio.run_coroutine_threadsafe(active[-1].disconnect(),loop).result(timeout=7)
                    return
                if args.stall_audio_poll:
                    asyncio.run_coroutine_threadsafe(resumed.wait(), loop).result(timeout=24)
                loop.call_soon_threadsafe(incoming.put_nowait, ("audio-open",active[-1]))

            def connected(link):
                active.append(link)
                link.on(link.EVENT_DISCONNECTION, lambda _: incoming.put_nowait(("disconnect", None)))
                incoming.put_nowait(("reconnect", None))

            stalled = False
            audio_started = False
            async def write(link, data):
                nonlocal stalled, audio_started
                if len(data) > payload:
                    raise ATT_Error(ErrorCode.INVALID_ATTRIBUTE_LENGTH)
                incoming.put_nowait((data.hex(), link))
                # The firmware can answer on FFF3 even though Android still
                # has no ATT response for the write. Hold that response beyond
                # the app's deadline and require a fresh GATT session.
                if data.startswith(bytes.fromhex("abcd0600e007020001")):
                    audio_started = True
                    if stalled and len(active) >= 2:
                        resumed.set()
                should_stall = args.stall_write or (args.stall_audio_poll and audio_started)
                if should_stall and not stalled and data.startswith(bytes.fromhex("abcd0400b007")):
                    stalled = True
                    print("Stalling FFF2 status write response", flush=True)
                    await asyncio.sleep(3.2)

            notify = Characteristic("FFF3", Characteristic.Properties.NOTIFY,
                                    Characteristic.Permissions.READABLE)
            properties = (Characteristic.Properties.WRITE_WITHOUT_RESPONSE
                          if args.without_response else Characteristic.Properties.WRITE)
            transmit = Characteristic("FFF2", properties,
                                      Characteristic.Permissions.WRITEABLE, CharacteristicValue(write=write))
            radio.add_service(Service("FF12", [transmit, notify]))
            radio.on(radio.EVENT_CONNECTION, connected)
            await radio.power_on()
            if not args.preinstalled:
                assert (await asyncio.wait_for(board.stdout.readline(), 90)).strip() == b"# ready"
            await radio.start_advertising(auto_restart=True, advertising_data=bytes(AdvertisingData([
                (AdvertisingData.FLAGS, b"\x06"),
                (AdvertisingData.COMPLETE_LIST_OF_16_BIT_SERVICE_CLASS_UUIDS, b"\x12\xff"),
                (AdvertisingData.COMPLETE_LOCAL_NAME, name.encode()),
            ])))
            bridge = asyncio.create_task(serve(radio, board, incoming, notify, payload, args.drop_first_hello,
                                               100 if args.saved_only or args.compact_only else args.drop_status,
                                               args.saved_only, args.audio, args.outage, args.retune, args.drop_long,
                                               args.drop_audio_ack))
            test = asyncio.create_task(asyncio.to_thread(
                exercise, android, args.apk, address, args.variant, args.mtu,
                args.without_response, args.drop_first_hello, args.saved_only, args.compact_only, start_stream if args.audio else None, args.retune))
            try:
                done, _ = await asyncio.wait((bridge, test), return_when=asyncio.FIRST_COMPLETED)
                for task in done:
                    task.result()
                if args.mirror_reconnect:
                    assert len(active)==2
                if args.usb_absent:
                    assert len(active) == 1, "USB failure reconnected BLE"
                if args.drop_stop_ack:
                    assert len(active)==1, "STOP timeout closed the GATT connection"
                if args.outage:
                    assert len(active) == 1, "unexpected reconnect during telemetry outage"
                    print("Telemetry restored on original GATT link",flush=True)
                if args.stall_write or args.stall_audio_poll:
                    assert stalled and len(active) >= 2, "No fresh link after stalled write"
                    print("Recovered stalled FFF2 on a new GATT connection", flush=True)
            finally:
                bridge.cancel()
                await asyncio.gather(bridge, return_exceptions=True)
    finally:
        board.stdin.close()
        await board.wait()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("archive", type=Path)
    parser.add_argument("variant", choices=["main", "mainDirect"])
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--hci-port", type=int, default=22378)
    parser.add_argument("--mtu", type=int, choices=(23, 247), default=247)
    parser.add_argument("--without-response", action="store_true")
    parser.add_argument("--stall-write", action="store_true")
    parser.add_argument("--stall-audio-poll", action="store_true")
    parser.add_argument("--drop-long", action="store_true")
    parser.add_argument("--drop-audio-ack", action="store_true")
    parser.add_argument("--drop-stop-ack", action="store_true")
    parser.add_argument("--sstv",action="store_true",help="test the dedicated SSTV screen with --robot36")
    parser.add_argument("--usb-absent",action="store_true")
    parser.add_argument("--persist",action="store_true")
    parser.add_argument("--cache56",action="store_true",help="Deliver only the last 56 bytes of long NOR replies, start with live audio")
    parser.add_argument("--drop-task-ack", action="store_true",help="Drop the first recording start and stop notifications")
    parser.add_argument("--cache",action="store_true",help="Record SSTV on NOR, drop a page notification, download and verify erasure")
    parser.add_argument("--theme",action="store_true")
    parser.add_argument("--settings",action="store_true")
    parser.add_argument("--relay-edges",action="store_true")
    parser.add_argument("--relay",action="store_true")
    parser.add_argument("--tnc",action="store_true")
    parser.add_argument("--shortwave",action="store_true")
    parser.add_argument("--mirror-reconnect",action="store_true")
    parser.add_argument("--mirror",action="store_true")
    parser.add_argument("--shots",type=Path)
    parser.add_argument("--preinstalled", action="store_true")
    parser.add_argument("--retune", action="store_true")
    parser.add_argument("--tune-loss", action="store_true", help="lose tune ACK and substitute two stale status replies during --retune")
    parser.add_argument("--outage", action="store_true")
    parser.add_argument("--drop-first-hello", action="store_true")
    parser.add_argument("--drop-first-status", dest="drop_status", action="store_const", const=1, default=0)
    parser.add_argument("--drop-status", type=int, choices=range(4), default=0)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--saved-only", action="store_true")
    mode.add_argument("--compact-only", action="store_true")
    mode.add_argument("--audio", action="store_true")
    parser.add_argument("--long-name",action="store_true",help="exercise 16-byte GB2312 names on both live sides")
    parser.add_argument("--robot36",type=Path,help="ARM Robot 36 wire capture, 177 B for --drop-long, otherwise 241 B")
    options = parser.parse_args()
    if options.relay_edges:options.relay=True
    if options.relay:
        options.audio=options.tnc=True
    if options.sstv:
        if not options.robot36 or options.mirror or options.saved_only or options.compact_only:
            parser.error("--sstv requires --robot36 and a live radio")
        options.audio = True
    if options.drop_long and (not options.audio or options.mtu != 247 or options.retune):
        parser.error("--drop-long requires --audio at MTU 247 and a fixed carrier")
    FRAME_MS = 70 if options.mtu == 247 and not options.drop_long else 40
    if options.mirror:
        options.audio=True
        AUDIO_FRAMES=32
    if options.robot36:
        if not options.audio or options.retune or options.mtu != 247:
            parser.error("--robot36 requires --audio, MTU 247 and a fixed carrier")
        ROBOT = options.robot36.read_bytes()
        AUDIO_FRAMES = 930 if options.drop_long else 532
        assert len(ROBOT)==AUDIO_FRAMES*(177 if options.drop_long else 241)
    if options.tune_loss and not options.retune:
        parser.error("--tune-loss requires --retune")
    if options.retune and not options.audio:
        parser.error("--retune requires --audio")
    if options.stall_audio_poll and not options.audio:
        parser.error("--stall-audio-poll requires --audio")
    if (options.stall_audio_poll or options.stall_write) and options.without_response:
        parser.error("Stalling an ATT response requires write with response")
    if not re.fullmatch(r"emulator-\d+", options.serial):
        parser.error("--serial must identify the Android test emulator")
    asyncio.run(run(options))
