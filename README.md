# K10 Pro 工作台

[打开网页版](https://guanzi008.github.io/k10pro-nor-companion/) · [Android APK](https://github.com/guanzi008/k10pro-nor-companion/releases/latest) · [Farad fork](https://github.com/guanzi008/farad/tree/k10pro-companion)

配套固件为 UV-K10 Pro 中文 8.01.53 标准版和直输版，应用协议 14。桌面浏览器走 USB 数据线，支持 Web Bluetooth 的浏览器和手机 App 走 BLE。连接后可以读取信道，或查看原厂 APRS、KISS、GPS/NMEA 上报。

## 连接真机

1. USB 用桌面 Chrome 或 Edge。在手台开机后点 **USB 连接**，授权对应串口。
2. 蓝牙先在手台打开蓝牙。工作台选择与手台一致的上报模式，再点 **蓝牙连接**。勾选 **仅接收上报** 时，工作台订阅 `FFF3`，等候手台主动上报。
3. 连接完成后可按范围读信道。写频、固件及插件安装继续通过工作台内的入口打开现有工具。切换到另一工具前先断开设备。

| 功能 | 首版状态 |
| --- | --- |
| USB 读取信道 | 标准版和直输版已用实际 ARM 固件及模拟 NOR 回放 |
| BLE 读取信道、原厂 APRS、KISS、GPS/NMEA | 传输与分帧已回放，等待物理手台验收 |
| 网页按键和 LCD | 离线回放可用，真机镜像需要固件提供接口 |
| Android | APK 已构建，可安装在 Android 8.0 以上设备 |
| iOS | iOS 16+，使用 Core Bluetooth。模拟器构建已通过，真机安装需 Xcode 签名 |

## 离线模拟

打开 **离线模拟**，选标准版或直输版并点 **开始回放**。长按 **8** 打开应用列表，点 **MENU** 进入系统与插件容量，点 **EXIT** 回到主屏。这两版的画面由实际固件的指令回放生成，回放只覆盖这条按键流程。

**Farad 整机模拟**可在浏览器加载本地 `main.raw` 或 `mainDirect.raw`。可提供 4 MiB 的配套 NOR 镜像，以带入系统资源和插件。Farad fork 已补 4 MiB NOR、ADC 初始化和 SPI/DMA，并能编译为 WASM。8.01.53 的完整冷启动在当前板模型下仍未得到可操作的主屏。网页不会上传所选映像。

```sh
rustup target add --toolchain stable wasm32-unknown-unknown
git clone --branch k10pro-companion https://github.com/guanzi008/farad.git ../farad
bash scripts/build-web.sh ../farad
python3 -m http.server 8080 --directory web
```

回放文件由 [capture-replay.py](scripts/capture-replay.py) 生成，使用同级 `firmware`、`plugins` 和本地 8.01.49 仿真夹具。模拟所需的应用映像以固件仓库的本地构建输出为准。

## 构建 App

```sh
./android/gradlew -p android assembleDebug
```

Android 复用 f0c 的蓝牙扫描、GATT 连接和通知订阅。界面和信道、上报解析由工作台共用。Android APK 使用独立应用 ID `io.github.guanzi008.k10companion`。GitHub Release 的首版 APK 用调试证书签名。

在装好 Xcode 与 XcodeGen 的 Mac 上构建 iPhone 版。真机调试时在 Xcode 指定自己的签名团队。

```sh
mkdir -p ios/Site
cp -R web/. ios/Site/
xcodegen generate --spec ios/project.yml --project ios
open ios/K10ProCompanion.xcodeproj
```

## 开发

- `web/protocol/` 有 USB、BLE 和手机桥接接口，协议见 [protocol.md](protocol.md)。
- `web/sim/` 有网页按键面板、回放数据和 Farad worker。
- `node --test tests/protocol.test.mjs` 核对信道格式、两种连接资料、APRS 和 NMEA 分段及坏帧。
- `node tests/arm-serial.mjs <仿真 Python> <8.01.49 归档目录>` 从两份本地 8.01.53 应用映像回放 USB 握手和读取信道。
- `android/LICENSE` 和 `android/NOTICE` 保留 [f0c Android 源码](https://github.com/f0c/uv-k10-pro-firmware-custom/tree/44b53225f185380c2588606f801d3cbfa36adc77/android) 的许可和归属。Farad WASM 对应源码固定在 [fork 提交](https://github.com/guanzi008/farad/tree/e9c6f9e0b274efe32be2eb2dda9ad8707a10346a)。
