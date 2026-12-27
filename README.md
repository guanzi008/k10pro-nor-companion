# K10 Pro 工作台

[打开网页版](https://guanzi008.github.io/k10pro-nor-companion/) · [Android APK](https://github.com/guanzi008/k10pro-nor-companion/releases/latest) · [Farad fork](https://github.com/guanzi008/farad/tree/k10pro-companion)

网页只有一台 UV-K10 Pro。打开时自动进入仿真，选择 **USB 真机** 或 **蓝牙真机** 后，屏幕显示手台返回的 128 × 64 点阵，键盘操作交给手台处理。

Android 版沿用 K10 BLE Plus v1.3.6 的原生界面。底栏从左到右是地图、卫星、电台、频道和设置。使用电台页的 **连接** 选择蓝牙或 USB。支持读写已存信道、实时 A/B、临时调频、Si4732、接收音频和原厂 APRS、KISS、GPS/NMEA 上报。 [f0c 上游版本](https://github.com/f0c/uv-k10-pro-firmware-custom/releases/tag/v1.3.6)

安装配套固件时，在插件中心选择「8.01.53 工作台标准版」或「8.01.53 工作台数字直输版」。刷好后正常开机，点「连接手台」补装 NOR 资源。 [配套固件安装页](https://k10.mm.md/?edition=workbench#firmware)

## 连接真机

1. 升级时请覆盖安装新版工作台固件，再正常开机补装资源。插件中心显示资源就绪后，点 **断开并打开工作台**，网页会先释放串口。
2. 用桌面 Chrome 或 Edge 打开工作台。点 **USB 真机** 选择串口，或打开机身蓝牙，点 **蓝牙真机** 选择设备。使用蓝牙时，先断开占用手台的其他应用。
3. 收到首屏后可点按、长按机身按键，也可用电脑键盘。长按 8 后松开可打开应用列表，按 MENU 启动，EXIT 返回。回到主屏，按住网页左侧 **PTT**，看到「发射中」后对着手台麦克风讲话，松开结束。页面失焦会松键，断线后手台会自动释放远程 PTT。电源键只能在机身操作。点 **断开** 结束连接，点 **仿真** 重新运行本地模拟器。
4. Android 0.3.8 在电台页显示手台电量和电压。点 A 或 B 的频率行切换主侧，手台确认后高亮。需要查看完整设置时，在设置页手动读取。App 会在没有收到有效回复时重复握手，最多尝试三次。首次读取实时状态最多尝试两次。信道写入不会自动重发。
5. 如果没有收到完整状态，电台页会单独读取两侧实时频率。若仅能读到上次保存的信道或 VFO，会标注 **已保存频率**。点刷新可重新请求实时数据，收到完整状态后自动恢复调频。

### Android 通过 USB 连接

手机需支持 USB 主机模式。手台正常开机回到主屏，用 OTG 数据线连接手机。在 **电台 → 连接 → USB 连接** 中允许应用访问手台。已经连上蓝牙时可在 **管理** 中点 **切换到 USB**。返回蓝牙时先断开 USB，再点 **重新连接** 或扫描手台。

USB 和蓝牙使用同一个电台页。新版工作台固件和配套 NOR 资源支持 A/B 选择、实时调频、接收音频、短波控制、电量与电压、信号、GPS、原厂 APRS 收发、同步时钟、读写信道与设置。长时间没有实时状态时请核对主固件和资源是否一起更新。手台切换频点后会重新判断静噪，打开后继续收音。

USB 断开后会结束收音并恢复原先信道。临时调频和短波同一时间由一个连接控制。USB 接收的是原厂 APRS 报文，KISS 和 NMEA 直通仍由蓝牙上报插件设置。

开启自动重连后，如果蓝牙写入长时间没有回调，App 会关闭旧连接、重新握手并恢复监听。已提交的写频指令不会自动重发。写频过程中断开时请重新读取手台核对。

## 音频和卫星

- 使用蓝牙收音时，在手台选择原厂蓝牙上报模式。使用 USB 收音时可保持原来的蓝牙设置。在电台页打开 **接收音频** 和 **用手机喇叭监听**。有信号打开静噪后开始播放，可查看帧数和丢帧数。使用网页 PTT 前先关闭接收音频。
- 接收音频支持实时播放、随静噪录音和 WAV 导出。Android 的 **接收音频** 详情页可在关闭手机扬声器时解码 SSTV，也可选择 **导入 WAV 解码**。支持 8–48 kHz、16 位单声道 PCM WAV，最大 10 MB。
- 卫星页可以用手台 GPS 或手填坐标作为观测点，下载或导入轨道数据并计算 24 小时内的过境。开启跟踪后按多普勒补偿接收频率，到地平线以下恢复机身设置。轨道来源为 CelesTrak，计算使用 satellite.js。 [CelesTrak GP 数据格式](https://celestrak.org/NORAD/documentation/gp-data-formats.php)
- 带 Si4732 的手台支持 AM、LSB、USB 调谐、滤波、AGC、音量和 BFO。短波声音由手台扬声器播放。
- Android 的 APRS-IS 在地图页连接。留空口令可以订阅台站，要把收到的报文转发到 APRS-IS 时请填写自己的登录口令。

## 仿真模式

网页打开后自动启动内置 Farad 固件。点右上角旋钮可以开关机。网页用 WebAssembly 执行固件，按键和 LCD 布局参考 UV-K10 Pro 正面。顶部为天线、接口盖与电源，LCD 下方是 A/B、V/M、Band 和原机四列键盘，左侧有 PTT 及三个功能键。 [UV-K10 Pro 产品图](https://tiengu.com/product/quansheng-uv-k10-pro-single-radio/)

关机后展开 **仿真设置**，选择 **本地应用映像** 可试运行已构建的 `main.raw` 或 `mainDirect.raw`，可提供配套的 4 MiB NOR 镜像。8.01.53 完整冷启动仍在验证。网页在本地读取所选文件。

```sh
rustup target add --toolchain stable wasm32-unknown-unknown
git clone --branch k10pro-companion https://github.com/guanzi008/farad.git ../farad
bash scripts/build-web.sh ../farad
python3 -m http.server 8080 --directory web
```

构建需要稳定版 Rust 的 `wasm32-unknown-unknown` 目标和 Farad 仓库指定的 Nightly 工具链及 LLVM 工具。网页部署保存与该版本 Farad fork 对应的模拟用应用映像。

## 构建 App

```sh
./android/gradlew -p android assembleDebug testDebugUnitTest
```

Android 8.0 及以上支持安装，包名为 `io.github.guanzi008.k10companion`。GitHub Release 的 APK 沿用本项目已有签名，可覆盖更新工作台 App。自行构建的调试 APK 使用本机签名。

在装好 Xcode 与 XcodeGen 的 Mac 上构建 iPhone 版。最低 iOS 16。真机安装时在 Xcode 指定签名团队。

```sh
bash scripts/build-ios-site.sh
xcodegen generate --spec ios/project.yml --project ios
open ios/K10ProCompanion.xcodeproj
```

## 开发

- `web/protocol/` 有 USB、BLE 和手机桥接接口，协议见 [protocol.md](protocol.md)。
- `web/sim/` 有网页按键面板和 Farad worker。部署后执行 `node tests/web-sim.test.mjs web`，检查固件启动与按键响应。
- `node --test tests/protocol.test.mjs tests/audio-orbit.test.mjs` 核对信道格式、APRS/NMEA、ADPCM、WAV 和过境计算。
- `node tests/arm-serial.mjs <仿真 Python> <8.01.49 归档目录>` 从两份本地 8.01.53 应用映像回放 USB 握手和读取信道。
- `node tests/arm-ble.mjs <仿真 Python> <8.01.49 归档目录>` 把客户端帧送入工作台固件的 BLE 串口接收环，核对调频恢复、写频回读、短波和 WAV。
- `tests/browser-radio.mjs` 用 Playwright 将移动宽度下的页面连接到同一 ARM 仿真。可用 `K10_PLAYWRIGHT` 指定 Playwright 模块、`K10_CHROMIUM` 指定浏览器。
- 设置 `K10_ARM_PY` 为包含 Unicorn 的 Python 路径、`K10_ARM_ARCHIVE` 为 8.01.49 仿真归档目录后运行 `testDebugUnitTest`。加上 `K10_ARM_INSTALL=1` 时，先回放两版 CPS 刷写、普通 USB 枚举与配套资源补装，再用同一块模拟板接收 Kotlin 客户端以 20 B 分段发送的真实帧。回复来自手台 UART，覆盖握手、断开重连、中文信道、GPS、调频、短波和 ADPCM。
- `node tests/arm-ble.mjs <仿真 Python> <8.01.49 归档目录> --install` 运行相同的固件安装联测，用网页协议读写。 `node tests/browser-radio.mjs <仿真 Python> <归档目录> mainDirect --install` 进一步使用 Chromium 界面和模拟的 GATT 设备。加 `--serial` 改用模拟 USB 端点，检查接收中按下 PTT、原厂禁发和松开。蓝牙模式加 `--impaired` 可延后连接事件，丢弃两次屏幕摘要、截断整页回包并丢弃一次 PTT 回执。测试覆盖控制层和固件指令，实际蓝牙模块与手机射频链路需要真机验证。
- Android 整机仿真使用英文界面的 Android Emulator。启动时加 `-netsim-args "--hci-port=22378 --no-test-beacons"`，开启模拟器蓝牙，再用包含 Bumble 和 Unicorn 的 Python 运行 `tests/android-gatt-radio.py <APK> <归档目录> main --serial emulator-5568`。默认 ATT MTU 247，`--mtu 23` 覆盖低容量链路，`--without-response` 模拟只支持无响应写入的 FFF2。数字直输版使用 `mainDirect`。加 `--audio` 可检查电压、切换主侧和 12 秒音频播放。用 `--drop-first-hello --drop-status 2` 先后丢掉首次握手和两次状态回复，核对电台页 A/B 频率、信道读写和手动重连。`--compact-only` 持续丢弃完整状态回复，`--saved-only` 还会丢弃频率短回复。
- `android/LICENSE` 和 `android/NOTICE` 保留 [f0c Android 源码](https://github.com/f0c/uv-k10-pro-firmware-custom/tree/44b53225f185380c2588606f801d3cbfa36adc77/android) 的许可和归属。Farad WASM 对应源码固定在 [fork 提交](https://github.com/guanzi008/farad/tree/e9c6f9e0b274efe32be2eb2dda9ad8707a10346a)。

使用 `--audio --outage --retune` 可在握手成功后丢弃 17 秒实时查询回复，保留原厂读信道回复，然后在原连接上接收音频并核对调频回读。

在 Android 模拟器测试中，`--stall-write` 延迟第一次实时状态写入回执，`--audio --stall-audio-poll` 延迟开启音频后的状态回执。两项都要求开启自动重连，使用有响应写入。USB 测试 `RadioTransportTest` 使用相同的本地 ARM 环境变量，覆盖两种键盘版、分包、地址核对和短写中止。
