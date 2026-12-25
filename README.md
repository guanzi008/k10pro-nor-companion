# K10 Pro 工作台

[打开网页版](https://guanzi008.github.io/k10pro-nor-companion/) · [Android APK](https://github.com/guanzi008/k10pro-nor-companion/releases/latest) · [Farad fork](https://github.com/guanzi008/farad/tree/k10pro-companion)

配套固件为 UV-K10 Pro 中文 8.01.53 标准版和直输版。USB 读信道支持公开固件的应用协议 14，也支持本地工作台固件的协议 15。桌面浏览器走 USB 数据线，支持 Web Bluetooth 的浏览器和手机 App 走 BLE。连接后可以读取信道，或查看原厂 APRS、KISS、GPS/NMEA 上报。

## 连接真机

1. USB 用桌面 Chrome 或 Edge。在手台开机后点 **USB 连接**，授权对应串口。
2. 蓝牙先在手台打开蓝牙。工作台选择与手台一致的上报模式，再点 **蓝牙连接**。勾选 **仅接收上报** 时，工作台订阅 `FFF3`，等候手台主动上报。
3. 连接完成后可按范围读信道。写频、固件及插件安装继续通过工作台内的入口打开现有工具。切换到另一工具前先断开设备。

| 功能 | 首版状态 |
| --- | --- |
| USB 读取信道 | 标准版和直输版已用实际 ARM 固件及模拟 NOR 回放 |
| BLE 读取信道、原厂 APRS、KISS、GPS/NMEA | 传输与分帧已回放，等待物理手台验收 |
| 网页按键和 LCD | 仿真运行 Farad，真机镜像需要固件提供接口 |
| Android | APK 已构建，可安装在 Android 8.0 以上设备 |
| iOS | iOS 16+，使用 Core Bluetooth。模拟器构建已通过，真机安装需 Xcode 签名 |

## 仿真模式

打开 **仿真模式**，用右上角旋钮或 **开机** 按钮启动内置 Farad 固件。网页用 WebAssembly 执行固件，按键和 LCD 布局参考 UV-K10 Pro 正面。顶部为天线、接口盖与电源，LCD 下方是 A/B、V/M、Band 和原机四列键盘，左侧有 PTT 及三个功能键。 [UV-K10 Pro 产品图](https://tiengu.com/product/quansheng-uv-k10-pro-single-radio/)

选择 **本地应用映像** 可试运行已构建的 `main.raw` 或 `mainDirect.raw`，可提供配套的 4 MiB NOR 镜像。8.01.53 完整冷启动仍在验证。网页在本地读取所选文件。

```sh
rustup target add --toolchain stable wasm32-unknown-unknown
git clone --branch k10pro-companion https://github.com/guanzi008/farad.git ../farad
bash scripts/build-web.sh ../farad
python3 -m http.server 8080 --directory web
```

构建需要稳定版 Rust 的 `wasm32-unknown-unknown` 目标和 Farad 仓库指定的 Nightly 工具链及 LLVM 工具。网页部署保存与该版本 Farad fork 对应的模拟用应用映像。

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
- `web/sim/` 有网页按键面板和 Farad worker。部署后执行 `node tests/web-sim.test.mjs web`，检查固件启动与按键响应。
- `node --test tests/protocol.test.mjs` 核对信道格式、两种连接资料、APRS 和 NMEA 分段及坏帧。
- `node tests/arm-serial.mjs <仿真 Python> <8.01.49 归档目录>` 从两份本地 8.01.53 应用映像回放 USB 握手和读取信道。
- `android/LICENSE` 和 `android/NOTICE` 保留 [f0c Android 源码](https://github.com/f0c/uv-k10-pro-firmware-custom/tree/44b53225f185380c2588606f801d3cbfa36adc77/android) 的许可和归属。Farad WASM 对应源码固定在 [fork 提交](https://github.com/guanzi008/farad/tree/e9c6f9e0b274efe32be2eb2dda9ad8707a10346a)。
