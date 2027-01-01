# K10 Pro 工作台

[打开网页版](https://guanzi008.github.io/k10pro-nor-companion/) · [Android APK](https://github.com/guanzi008/k10pro-nor-companion/releases/latest) · [iOS IPA（需自签）](https://github.com/guanzi008/k10pro-nor-companion/releases/tag/ios-v0.6.0) · [Farad fork](https://github.com/guanzi008/farad/tree/k10pro-companion)

网页只有一台 UV-K10 Pro。打开时自动进入仿真，选择 **USB 真机** 或 **蓝牙真机** 后，屏幕显示手台返回的 128 × 64 点阵，键盘操作交给手台处理。

Android 0.7.14 使用顶部九个标签。底部日志可以展开、复制或清空。镜像、收音、信道和电台设置沿用本项目的工作台协议。安装器自动读取 [k10.mm.md](https://k10.mm.md/) 的固件和应用目录。原生电台功能基于 [K10 BLE Plus](https://github.com/f0c/uv-k10-pro-firmware-custom/releases/tag/v1.3.6)。

| 页面 | 操作 |
| --- | --- |
| 槽位 | 手台正常开机后，用 USB 读取 16 个应用槽，检查 NOR 运行库，预览、搜索、下载、导入、安装、覆盖或删除插件。切换到镜像、信道或实时电台时继续使用当前工作台 USB 连接。 |
| 信道 | 读写 16 字节名称、搜索、编辑、查看频率分布和导出 CSV。 |
| 镜像 | 左侧为 PTT 和三个侧键。主键区按 K10 Pro 排列。可反色、暂停、抓帧、保存 PNG 和调节刷新率。屏幕下方显示接收侧、估算 dBm、RSSI、噪声、干扰与电压。点「实时电台」调频，点「收音」管理音频和录音，点「SSTV」直接收图或导入 WAV。 |
| 地图 | APRS 台站、监听、消息、TNC 和卫星地面轨迹。蓝线显示前 15 分钟到后 75 分钟的轨迹，橙线对应所选过境。 |
| ACARS | 蓝牙接收、最近 100 条记录、粘贴 RAW、本地中文译读和可选 AI 解析。 |
| 过境 | 查看轨道、手机指向和无线电目标。常用观测目标包括天宫、ISS、哈勃及 Landsat 8/9。没有收听频点的观测目标仅用于过境和指向。 |
| 固件 | 用 USB 安装 8.01.53 工作台两种键盘版、常规两种键盘版或 8.01.49。可导入清单内的本地 CPS 文件恢复原厂。 |
| 设置 | 连接、语言、读写原厂设置、备份与日志。 |
| 更新 | 检查工作台发布版本，打开下载页，查看安装指南、在线写频、奥维助手和支持入口。 |

**手机刷机**　先备份手台。打开「固件」，选择版本，手台关机后按住 PTT 开机进入升级模式，接入 OTG 数据线，核对机型后写入。完成后正常开机，进入槽位页，从顶部连接有线 USB 安装资源。操作过程中不要切换应用、拔线或锁屏。清空上半区会删除两版插件、资源以及该区域内的其他数据，需单独确认。

槽位和刷固件通过 USB，蓝牙用于工作台实时控制。进入「固件」「槽位」或「更新」时，安装器会检查 k10.mm.md 的资源包。需要手动检查时，先断开安装器的 USB 连接，再点「同步资源」。同一轮刷写和资源检查使用同一套文件。49、53 按手台返回的协议选择应用，工作台还会核对运行库指纹。断网或更新失败时使用上次校验通过的缓存，首次离线可使用内置包。更新目录不会自动刷机。

安装配套固件时，在插件中心选择「8.01.53 工作台标准版」或「8.01.53 工作台数字直输版」。刷好后正常开机，点「连接手台」补装 NOR 资源。 [配套固件安装页](https://k10.mm.md/?edition=workbench#firmware)

频道名称按 16 字节 GB2312 读取，可用 8 个汉字、16 个英文字符或等长混排。频道列表、编辑器和 CSV 使用完整记录。A/B 实时状态仅带 10 字节名称前缀，空闲时会补读并缓存完整名称，收音期间不会为此暂停采集。

## 连接真机

1. 升级时请覆盖安装新版工作台固件，再正常开机补装资源。插件中心显示资源就绪后，点 **断开并打开工作台**，网页会先释放串口。
2. 用安卓 Chrome 或电脑 Chrome、Edge 打开工作台。点 **USB 真机** 选择手台或串口，或打开机身蓝牙，点 **蓝牙真机** 选择设备。使用蓝牙时，先断开占用手台的其他应用。
3. 收到首屏后可点按、长按机身按键，也可用电脑键盘。长按 8 后松开可打开应用列表，按 MENU 启动，EXIT 返回。回到主屏，按住网页左侧 **PTT**，看到「发射中」后对着手台麦克风讲话，松开结束。页面失焦会松键，断线后手台会自动释放远程 PTT。电源键只能在机身操作。点 **断开** 结束连接，点 **仿真** 重新运行本地模拟器。
4. Android 在实时电台页显示手台电量和电压。点 A 或 B 的频率行切换主侧，手台确认后高亮。需要查看完整设置时，在设置页手动读取。App 会在没有收到有效回复时重复握手，最多尝试三次。首次读取实时状态最多尝试两次。信道写入不会自动重发。
5. 如果没有收到完整状态，电台页会单独读取两侧实时频率。若仅能读到上次保存的信道或 VFO，会标注 **已保存频率**。点刷新可重新请求实时数据，收到完整状态后自动恢复调频。

### 手机镜像

安卓手机用支持 OTG 的数据线直连手台，先关闭占用手台的串口应用。用 Chrome 打开网页版，点 **USB 真机**，选择 K10 Pro，并允许浏览器访问 USB。安卓优先用 WebUSB，电脑优先用 Web Serial。若系统不开放设备，请使用 Android App。iPhone 和 iPad 的 Safari 无法从网页连接 USB 手台，请使用 iOS App。

在 Android App 点击 **镜像**。在 iOS App 点击顶部的 **镜像**。镜像沿用当前 USB 或蓝牙连接。等待手台返回屏幕后，点按或长按相应的键。请先结束电台页的收音、临时调频和短波。

- **手机收听** 需要升级到配套的 8.01.53 工作台主固件和 NOR 控制资源。打开后，接收语音由手机播放。关闭开关、退出镜像或连接失效时恢复机身接收音。手机收听与电台页的录音设置分开。
- **按住 PTT** 默认使用手台麦克风。松开或离开页面结束通话。手机不需要麦克风权限就能操作机身 PTT。

#### USB 发射中断

网页和 Android 0.6.1 起在按下 PTT 后等手台确认发射，再用单包的 32 字节分段读屏。续按约每 150 ms 一次。USB 传输中断时停止续按，按下、续按、信道写入都不自动重发。握手最多尝试 3 次。若发射中断，请松开 PTT，确认连接恢复后再按。Android 日志中的 EP02 是发往手台，EP81 是从手台接收。

## Android 通过 USB 连接

手机需支持 USB 主机模式。手台正常开机回到主屏，用 OTG 数据线连接手机。在顶部点 **有线 USB → 连接** 并允许应用访问手台。已连接时，在顶部选择另一种连接方式，点 **切换**。蓝牙管理只显示蓝牙设备和相关选项。槽位和电台共用当前工作台 USB 连接。刷主固件时须另行进入手台升级模式。

USB 和蓝牙使用同一个电台页。新版工作台固件和配套 NOR 资源支持 A/B 选择、实时调频、接收音频、短波控制、电量与电压、信号、GPS、原厂 APRS 收发、同步时钟、读写信道与设置。长时间没有实时状态时请核对主固件和资源是否一起更新。手台切换频点后会重新判断静噪，打开后继续收音。

USB 断开后会结束收音并恢复原先信道。临时调频和短波同一时间由一个连接控制。USB 接收的是原厂 APRS 报文，KISS 和 NMEA 直通仍由蓝牙上报插件设置。

开启自动重连后，如果蓝牙写入长时间没有回调，App 会关闭旧连接、重新握手并恢复监听。已提交的写频指令不会自动重发。写频过程中断开时请重新读取手台核对。

### 实时调频和多普勒跟踪

Android 0.7.12 配合资源包 12 的工作台固件使用。刷入主固件并正常开机后，再连接 USB 核对工作台运行库。临时调频只改变接收频率，双守听期间会暂停另一侧，恢复信道时回到原设置。收音中也可调频。连续点步进键会累加到最新目标，调频成功以手台回读为准。

在「过境」选择卫星并打开多普勒跟踪。返回「镜像」会直接进入实时电台，可以查看当前接收频率或停止跟踪。手台按键或 PTT 会结束临时调频。信号暂时不变时仍保持接收，掉线或超过 5 秒没有续期时手台恢复原信道。手动调频不会写入信道表。

## 音频和卫星

- 蓝牙收音期间会暂停 KISS 或 GPS 上报，停止收音或断开后自动恢复。旧版工作台需先选原厂上报模式。USB 收音可同时使用蓝牙上报。在电台页打开 **接收音频** 和 **用手机喇叭监听**。有信号打开静噪后开始播放，可查看帧数和丢帧数。使用网页 PTT 前先关闭接收音频。
- 接收音频支持实时播放、随静噪录音和 WAV 导出。Android 的 **接收音频** 详情页可在关闭手机扬声器时解码 SSTV，也可选择 **导入 WAV 解码**。支持 8–48 kHz、16 位单声道 PCM WAV，最大 10 MB。
- 带 Si4732 的手台支持 AM、LSB、USB 调谐、滤波、AGC、音量和 BFO。短波声音由手台扬声器播放。
- Android 的 APRS-IS 在地图页连接。留空口令可以订阅台站，要把收到的报文转发到 APRS-IS 时请填写自己的登录口令。

### 连续收音和 SSTV

在 Android 上使用 **镜像 → SSTV**。已有工作台固件和对应 NOR 运行库的手台只需更新 APK。首次安装请选用同一键盘布局的 [工作台主固件](https://k10.mm.md/?edition=workbench#firmware)，正常开机后到槽位页连接并安装资源。

1. **实时接收**。先在「实时电台」调好频率，连接 USB 或蓝牙后进「SSTV」打开「实时接收」。若已开启普通收音，退出 SSTV 解码后仍保留收音。仅由 SSTV 开启的收音会随开关一起停止。手机扬声器可静音。识别信号后显示模式和扫描进度，解码结果自动存入应用图库。
2. **离线解码**。无需连接手台。点「导入 WAV 解码」选择本地文件，或在录音下方点「解码」。自动录音、扬声器监听和蓝牙加速仍可在「收音」调整。
3. **导出图片**。点开缩略图，选「保存 PNG」并指定文件夹，也可以分享图片。回到镜像后若要继续操作手台，请先结束收音。

USB 保留 8 kHz。蓝牙在有效载荷至少 241 B 时自动使用每帧 70 ms 的 6.4 kHz 模式，App 转换为 8 kHz 供监听、录音和解码。手台已开始采集但手机持续收不到完整的 241 字节音频时，本次连接会自动改用 177 字节、8 kHz。此前缺失的音频无法补录。若有断续，观察电台页的「丢失」和「采样缺失」。前者是完整音频帧的序号缺口，后者是手台采样队列溢出的时间下限。

[查看 SSTV 仿真记录和灰阶测试图](docs/audio/README.md)

### 用手机瞄准卫星

Android 打开 **过境**，选择一条过境记录。首次使用需联网更新轨道数据。即使没有连接手台，也能用手机定位和指南针找星。

1. 默认用屏幕上边缘瞄准。想把手机举到眼前时，点 **切换到后摄**，让后摄镜头朝向目标。这里只使用方向传感器，不打开相机。
2. 黄点代表目标，蓝色准星代表手机指向。按照「左转」「右转」「抬高」「压低」移动手机。两者空间夹角不超过 5° 且指南针精度正常时，准星变绿。轻点 **跟随手机** 可切换到正北朝上。
3. 卫星还没升起时，黄点指示这次过境的升起点。升起后开始跟随卫星。外圈是地平线，圆心是头顶，轨迹箭头表示移动方向。下滑可切换通信模式并设置多普勒跟踪和自动录制。

<p><img src="docs/pointing/guide.png" width="300" alt="卫星过境时的左转和压低提示"> <img src="docs/pointing/aligned.png" width="300" alt="对准卫星后准星变绿"></p>

以上为安卓模拟器截图。优先使用手台 GPS，其次使用手机定位。取不到定位时请按页面提示授权。实际指向会受磁场影响，尽量远离手台扬声器、磁吸手机壳及金属支架。方向精度低时可拿手机在空中画 8 字。没有方向传感器的设备可以查看目标角度和轨迹。

轨道计算采用近地 SGP4，使用 [CelesTrak](https://celestrak.org/NORAD/documentation/gp-data-formats.php) 和 [SatNOGS](https://db.satnogs.org/api/tle/) 的轨道数据。自动刷新间隔为一天，超过七天的轨道数据不用于指向。角度以真北为基准，手机磁偏角通过 [Android GeomagneticField](https://developer.android.com/reference/android/hardware/GeomagneticField) 校正。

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

## Android 0.7.14

要让手台断开手机后继续跟频，请先在[安装向导](https://k10.mm.md/?edition=workbench&v=114#firmware)刷入 8.01.53 工作台标准版或数字直输版。正常开机后接 USB，在「槽位」核对并安装资源包 14。此前安装的应用槽可以保留。

1. 在「过境」选择卫星和 FM 频道，核对上行、下行、亚音以及卫星的实际工作安排。点「同步计划并启动」。手台保存一个过境计划，手机可断开，关机后需要重新同步。
2. 在手台长按 8 打开 Sat Pass 查看倒计时。过境前仍使用原信道。开始跟频后按机身 PTT 使用补偿后的上行，松开回下行，按 0 停止任务。原厂发射检查照常执行。手机实时跟踪仍可选，FM 值守不向手机传音频。
3. SSTV 页可以使用实时接收或「手台录制」。缓存一次最多 168 秒，过境预约选取最高点附近的时段。录制期间留在手台主屏，结束后通过蓝牙或 USB 点「取回并解码」。手机保存并核对 WAV 后才请求清理缓存。中途断开请在原手机继续取回，录制或清理时不要关机。

已有本地 0.7.14 测试包的用户也需要更新 APK、工作台固件和运行库。正式包的 Android 版本代码为 35。

## Android 0.7.13

实时调频会识别延迟回包。收到手台忙回执后先核对状态，再决定是否重试。若仅升级 ACARS RX 11，可沿用 RX 10 的主固件。要启用带序号的调频续期，请刷入资源包 13 的工作台版，正常开机后连接 USB 更新控制资源。

ACARS 本地译读支持连续空格、制表符、换行、方向字母分隔和 LAT、LON、LONG 标签。单个无效字段不会让整条位置报告消失。坐标没有方向时只列数值，不用于核对航迹。AI 解读支持分组阅读、复制译文和查看原文，未确认单位单独列出。内置资源包 13 和 ACARS RX 11。

## Android 0.7.12

实时电台在蓝牙和 USB 上独立续期，按手台回读确认频率。连续步进保留最后的目标，切换页面后多普勒跟踪继续运行。使用双守听时请同步更新工作台版主固件和控制资源，见上方「实时调频和多普勒跟踪」。

## Android 0.7.11

### 飞机资料与航迹

在 ACARS 页面接收一条报文或粘贴 RAW，点「联网查询飞机资料」。也可单独输入机号或航班号试查。查询会固定当前报文，收到新报文后仍可继续阅读。点「返回最新」恢复跟随。使用 ACARS RX 10 的用户只需升级 APK。

- [ADSBDB](https://github.com/mrjackwills/adsbdb) 提供登记机号、制造商、机型、ICAO 24 位地址、登记所有人和呼号对应的参考机场。呼号资料不能证明实际起降机场或当天执飞机型。
- [adsb.lol](https://www.adsb.lol/docs/open-data/api) 提供 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 许可的 ADS-B 数据。先查快照，必要时按机号对应的 ICAO 地址回查近期航迹。数据字段参考 [readsb JSON](https://github.com/wiedehopf/readsb/blob/dev/README-json.md)。地面站覆盖、限流和网络状况会影响结果。缺少数据时本地译读仍可使用。
- 只有点击查询才联网。各请求使用机号、航班号或它们对应的查询标识，不上传报文正文、录音、手机位置或 AI 密钥。查询结果仅缓存在内存中。AI 单独确认发送，确认页列出可附加的资料。未匹配的快照不进入 AI 请求。

### 单位核对

使用 UTC 报告时间。带日期的历史报文按报文日期处理。手台实收报文缺日期时取最接近接收时刻的 UTC 日期，跨午夜也会核对日号。无报告时刻时明确标注按手机收报时间比对。手动粘贴的无日期报文只作资料查询。

本版的匹配条件为机号相符、没有呼号或机型等冲突、时差不超过 120 秒，且距离不超过 5 千米加每秒 0.36 千米，最大 35 千米。这些是应用的筛选条件。缺少位置、仅航班号相同、续块、地面状态、位置过期或身份冲突时不使用观测值推断单位。气压高度和几何高度分开，地速、真空速和指示空速分别核对。若明示单位与观测冲突，保留原值并显示差异。

公开航迹不提供实际余油。仅当登记机型匹配时，用下列构型数据排查明显偏大的油量候选。油箱选装、实际油品和密度可能不同。超过参考值 8% 才提示偏大，不能据此直接认定另一种单位正确。两种候选都合理时保留两者。关闭「单位推测」可停用附加换算。

| 机型 | 参考构型和出处 |
| --- | --- |
| C919 | [中国商飞机场规划手册](https://www.comac.cc/fujian/c919acap_cn.pdf#page=111)航程计算示例，19.560 吨 |
| B738 | [波音 737-800 机场规划手册](https://www.boeing.com/content/dam/boeing/v2/airports/acaps/737_RevA.pdf#page=43)，20.894 吨 |
| A320 | [空客 A320ceo CFM 构型](https://www.airbus.com/sites/default/files/2023-05/Airbus-techdata-AC-A320_0523.pdf#page=38)，24,209 升，按手册参考密度 0.785 千克/升约 19.004 吨 |
| A20N、A21N | [A320neo](https://www.aircraft.airbus.com/en/aircraft/a320-family/a320neo) 和 [A321neo](https://www.aircraft.airbus.com/en/aircraft/a320-family/a321neo) 标称容量分别为 26,730 升和 32,940 升，按同一参考密度约 20.983 和 25.858 吨 |

## Android 0.7.10

### 选用 AI 服务和模型

从「设置 → ACARS 报文解析 → AI 服务与模型」进入，或在「ACARS → AI 设置」打开同一个界面。

1. 选择服务商。输入 API Key 或使用 OpenRouter 浏览器授权。已有密钥时，留空继续使用。选择兼容接口时请填 HTTPS 根地址，包含服务商要求的版本路径，例如 `https://example.com/v1`，无需追加 `/models`、`/responses` 或 `/chat/completions`。
2. 点「获取模型」。获取只提交该接口所需的身份凭据，不会上传报文或试发推理请求。可以先用未保存的密钥获取。列表支持按名称和 ID 搜索。关闭「文本候选」可查看其他模型。模型出现在列表里不代表它支持当前请求格式，具体权限和费用以服务商为准。
3. 点选模型，再点「保存」。接口不支持列举或密钥无权读取列表时，可手填模型 ID。服务商和已保存的模型重启后保留。换自定义地址需重新输入密钥。
4. 在 ACARS 页面选一条接收记录或粘贴原文。本地译读和单位推测无需联网。点「AI 解析这条报文」并确认，才会把已选原文和这条报文的本地分析发给所选模型。

| 服务 | 获取模型 | 报文解析 |
| --- | --- | --- |
| [OpenAI](https://developers.openai.com/api/reference/resources/models/methods/list) | `GET /v1/models`，支持按游标翻页 | Responses |
| [DeepSeek](https://api-docs.deepseek.com/api/list-models/) | `GET /models` | Chat Completions |
| [OpenRouter](https://openrouter.ai/docs/api_reference/models) | `GET /api/v1/models/user`，按账号权限筛选 | Chat Completions |
| 兼容接口 | 根地址追加 `/models` | 可选 Chat Completions 或 Responses |

### 单位推测

内置 ACARS 规则先区分报文布局，再检查单位和数量级。参考 [Airframes 的 11 号位置报](https://github.com/airframesio/acars-decoder-typescript/blob/master/lib/plugins/Label_11_POS.ts)和[川航 14 号位置报](https://github.com/airframesio/acars-decoder-typescript/blob/master/lib/plugins/Label_14_PPR.ts)。两者的 ALT 分别表示英尺和高度层。无法确认倍率时会单列「单位推测」，保留原文。示例中的 FOB 015839 若为千克，等于 15.839 吨，若为磅，约为 7.184 吨。

- 同报总重与无燃油重量明确且均为单值时，尝试用两者之差核对余油。起飞重量不能替代当前总重。
- 同报有马赫数和静温时，可以用估算的真空速比较可能的速度单位。地速、真空速与指示空速保持分开。
- 没有密度就保留体积，续块不做额外单位推测。常识推测不能替代航司的字段说明。
- 在「设置」中可以关闭「单位推测」。关闭后不附加单位候选，AI 也会收到禁用推测的要求。

## Android 0.7.9

升级中文 8.01.53 主固件到协议 20 或 21，正常开机后通过 USB 连接槽位页补齐运行库，安装 ACARS RX 10。结束收音并断开 USB，进入 ACARS 打开接收，然后用顶部蓝牙连接手台。手台长按 8 打开应用，选择 ACARS RX，按 MENU 进入和开始，按 7 看见 BT。返回镜像前先在手台按 EXIT。接收模式复用顶部连接，跳过控制握手和轮询。断开重连会丢弃残留的半帧。

### 本地译读和 AI

本地译读直接加载安装包中的 `acars.mjs` 和 `airports.mjs`，无网络权限的独立网页环境，不接入 USB 桥。切换记录或粘贴原文时可离线译读。记录保存在内存中。手台原始报文可能含航班、位置和机组信息。

选择「AI 设置」配置 [OpenAI](https://developers.openai.com/api/docs/quickstart)、[DeepSeek](https://api-docs.deepseek.com/) 或 HTTPS 兼容接口。OpenAI 使用 Responses，DeepSeek 和 OpenRouter 使用 Chat Completions。兼容接口可切换两种格式。兼容接口填写包含版本号的根地址，切换主机必须重新输入密钥。密钥由 Android Keystore 加密保存。模型可编辑。每次确认仅发送选中的报文和它的本地译读、单位候选，服务商可能计费。AI 结果需与本地译读和原始内容核对。

账号模式选择 [OpenRouter 登录授权](https://openrouter.ai/docs/guides/overview/auth/oauth)。浏览器登录后复制一次性授权码回 App，点「完成授权」。授权使用 PKCE S256，10 分钟内完成。应用不读取网页密码或 Cookie。「移除本机密钥」只删除本机副本，需要撤销授权时在服务商后台操作。

### BLE 数据格式

FFF3 通知按字节流拼接。所有整数使用小端序。起始两字节 FF AC，版本 01，原始块长度 13 至 240，序号 2 字节，BK4829 RSSI 原值 2 字节，频率 3 字节（10 Hz），纠错位数 1 字节，随后是去奇校验的 ACARS 原始块（含 ETX 或 ETB）。末尾为 CRC-16/CCITT-FALSE，初值 FFFF，多项式 1021，覆盖版本至原始块末尾。只在有效新块到达时发送，最大 254 字节。手机支持任意分片和连续多帧，丢弃校验失败的块，显示跳号数。跳号不能表示射频漏收总量。

## Android 0.7.8

安装器同步 ACARS RX 9。高度用米，燃油质量用吨，地速和风速用千米每小时，升降率用米每秒。仅换算单位明确的字段，原始报文保留。已装第 8 版的 8.01.53 手台可直接覆盖原槽，无需重刷主固件和运行库。

## Android 0.7.7

适配工作台协议 19，保留协议 15 和 17。内置第 9 版资源包，支持 ACARS RX 8 和相应的旧版插件。使用 USB 连接槽位页安装资源。通播请求、通播回复和位置报告可在 ACARS 预览中查阅。

## Android 0.7.6

支持 8.01.53 工作台固件协议 15 和 17 的 USB 握手、镜像以及槽位切换。内置资源包 8，包含航班位置报告解析器和机场表。请先升级 App，再刷对应的工作台主固件，正常开机连接槽位页安装资源，最后覆盖安装 ACARS RX。旧固件自动选择兼容插件。

## Android 0.7.5

设置 → 应用偏好 → 主题，选择跟随系统、浅色或深色，重启后保留。默认跟随系统。手台镜像仍可单独反色。切换主题不重新连接设备，也不会重新加载安装页面。

槽位 → ACARS 航空报文 → 预览与用法，输入机场代码、缩写或连续的报文原文，可查看中文解释和单位。该工具在本地运行，需要手动输入。手台安装相应版本的 ACARS RX 后可直接查看中文摘要，按 6 切换正文和原始块。

## Android 0.7.4

- **设置** 显示手台返回的版本和工作台响应状态。「进入固件页」和「检查资源」分别打开应用内的固件页和槽位页。先读设置再编辑，写入前检查机身数据，开机文字每行按 GB2312 计算 16 字节。
- **镜像** 直接显示当前接收侧。RSSI 是手台接收芯片的原始值，估算 dBm 沿用工作台换算方式。暂停、发射和蓝牙连续来话期间显示上次读数。关闭信号采集不影响镜像操作。
- **地图 → TNC** 的射频统计区分中继、回执、去重、跳过和失败。已启用全功能时，停留在空闲镜像页也能中继。队列上限 6 条，普通中继最多占 5 条，回执优先。等待 650 毫秒后核对信道，已确认的自动发送至少间隔 2 秒。自动中继和自动回执需要接收侧与主侧同频，且主侧收发同频。排队超过 12 秒或信道已切换时丢弃。只对明确拒绝且未送入发射端的状态 1 最多重试两次。回执丢失不重发，待重新连接后恢复转发。确认后 30 秒内忽略相同内容的重复包。
- **APRS-IS** 按服务器登录回执显示验证状态。网络上传与射频中继分别排队，切换连接后不会重放旧队列。修改订阅半径会重连并应用新范围。
- **过境** 预约后保持原来的收音设置，进入过境前 30 秒才开始录音。预约可在断线时取消。清空全部录音或图片前会要求确认。

### 收音与镜像

连接蓝牙并开启手机收听后，支持的手台优先发送 241 字节音频帧。手台采集计数增长而手机收不到完整帧时，切换到 177 字节。停止时先结束本机播放，丢失回执会回读状态，再按需重发关闭命令。蓝牙来话期间暂停自动读屏，音频结束后恢复。按键和松开 PTT 仍优先处理。意外掉线后会按设置重连。镜像页仍在前台、连回同一设备且未超过一分钟时，尝试以 177 字节恢复收听。离开页面或手动断开不会自动开启收听。发射使用手台麦克风。

## 地图和 TNC

- 地图可在高德和 OpenStreetMap 之间切换。位置与轨迹按底图转换显示，信标和 APRS-IS 范围使用原坐标。
- **地图 → 消息** 读取手台呼号、路径及前导，填写对方呼号和短信。中文按 UTF-8 字节计数，正文上限 67 字节，连同路径和 FCS 的整帧不超过 128 字节。发送前核对手台频率和发射权限。未收到回执不会自动重复发送。
- **地图 → TNC** 可确认开启 **K10 Pro 全功能**。应用对发给本台的编号短信回执，机身已开启自动回复时不重复回执。数字中继只处理首个未用路径为本台呼号或 WIDE1-1 的新报文。切换手台、呼号或连接类型后要重新确认。蓝牙按设备和呼号匹配，USB 按呼号匹配。只在手台空闲且配置核对成功后生效，不写入机身设置，不开启定时信标。
- 登录口令由 Android Keystore 加密保存在本机，清空输入框可删除。修改服务器后需重新输入。APRS-IS 使用 TCP 14580，请选择可信服务器。只有验证通过、打开转发开关才上传射频报文，历史记录和网络报文不参与自动射频转发。
- 后台接收与转发会显示常驻通知并增加耗电。点通知中的停止按钮或关闭开关即可结束后台保活。系统强制终止后需要重新打开应用。

### 本地联测

使用文末的 Android Emulator 环境，给 `tests/android-gatt-radio.py` 传入 `--relay-edges`，会在镜像页注入连续报文、重复包、忙回执、换台和丢失发射回执。用 `--settings` 验证固件页、设置读取、槽位和返回镜像的顺序。只使用模拟蓝牙设备，测试固件在进入物理发射函数前截获数据。APRS-IS 单元测试只连接本机回环服务器。

## 构建 App

```sh
./android/gradlew -p android assembleDebug testDebugUnitTest
```

Android 8.0 及以上支持安装，包名为 `io.github.guanzi008.k10companion`。GitHub Release 的 APK 沿用本项目已有签名，可覆盖更新工作台 App。自行构建的调试 APK 使用本机签名。

### iPhone 和 iPad

[下载 iOS 0.6.0 未签名 IPA](https://github.com/guanzi008/k10pro-nor-companion/releases/download/ios-v0.6.0/K10Pro-Companion-0.6.0-unsigned.ipa)。适用于 iOS / iPadOS 16 及以上的 ARM64 设备，安装前须签名。可用 [AltStore Classic](https://faq.altstore.io/altstore-classic/your-altstore) 导入，也可在 Xcode 中选择[自己的签名团队](https://developer.apple.com/help/account/basics/about-your-developer-account)安装。

1. 蓝牙连接时，在「电台」页选择手台上报模式，点「蓝牙」，允许访问后选择对应的 UV-K10Pro。使用调频或录音时保持「仅接收上报」关闭。应用在意外断开时会尝试重连上次选择的手台，手动断开后停止重连。
2. USB 连接时用数据线直连手台，点「USB」。程序按 VID `36B7`、PID `0001` 查找串口或 IOKit 接口，核对 CDC 端点和固件握手。无需电脑或网络中转。普通 iPhone 未必能提供这些接口，单独重新签名无法保证 USB 可用。参见 [Apple 对 iPhone 和 iPad 驱动支持的说明](https://developer.apple.com/forums/thread/778069)。
3. 点 A 或 B 行切换主侧。调频和按键面板分开使用，先恢复机身设置或关闭收音，再打开「镜像」。按住 PTT 后，看到发射提示再对手台麦克风讲话。
4. 开启收音后让应用保持前台。蓝牙按链路能力选择 241 或 177 字节，USB 使用 177 字节。录音保存为 8 kHz PCM WAV。在「电台」勾选 SSTV 接收，到「录音」看进度、从 WAV 解码和导出 PNG。「文件」里的工作台目录保存录音和 SSTV 图像，移除界面上的最近记录不会删除文件。
5. 信道页支持扫描 1–999 槽、筛选、新建、逐条写入回读和 CSV 导出。「设置」可调整双守听、按键音、尾音消除、GPS 和两行开机文字，也可备份校准数据、同步时间和位置、导入机身 APRS 历史。
6. 「报文」显示 APRS 和 GPS 记录，支持台站地图。APRS-IS 只在手动订阅时发送呼号和中心坐标，不上传手台报文。「卫星」可使用手机位置、手台 GPS 或手填位置计算过境。点「手机指向」，选择屏幕上沿或手机背面，并按提示调整方向。

在装好 Xcode、XcodeGen、JDK 17 和 Node.js 的 Mac 上运行 `bash scripts/build-ipa.sh` 可生成并验证真机包，输出到 `ios/.build/dist/`。使用 Xcode 直接安装可执行以下命令。

```sh
bash scripts/build-ios-site.sh
xcodegen generate --spec ios/project.yml --project ios
open ios/K10ProCompanion.xcodeproj
```

## 开发

- 使用 `node scripts/sync-android-installer.mjs ../web/docs` 更新 Android 安装器。脚本核对固件、资源和插件摘要，复制两个版本目录及本机界面适配。请从已审查的本项目网页仓库生成，安装器会调用原生 USB 接口。常规 Android 构建直接使用已提交的快照。
- `node tests/android-installer.mjs <仿真 Python> <8.01.49 归档目录>` 验证内置资源、五种固件逐块输出、ARM USB 端点及槽位安装、覆盖与删除。测试用浏览器替代 WebView 并模拟 USB 桥，另有 Kotlin 传输分包和轨道测试。

- `web/protocol/` 有 USB、BLE 和手机桥接接口，协议见 [protocol.md](protocol.md)。
- `bash scripts/build-ios-site.sh` 编译与 Android 共用的 SSTV 解码器和 iOS 客户端。使用 `node tests/ios-sstv.mjs` 回放 Android 测试生成的 6 组固件样本，用 `node tests/ios-delivery.mjs <仿真 Python> <归档目录>` 检查短帧切换和实时图像。另可运行 `cc -Wall -Werror tests/ios-usb.c -o /tmp/check-usb && /tmp/check-usb` 测试 USB 端点模型。
- `K10_LAYOUT=1 node tests/ios-radio.mjs <仿真 Python> <归档目录>` 使用 Playwright 回放手机界面、模拟的 WebKit 消息和两版 ARM 固件。运行前先执行 `bash scripts/build-ios-site.sh`，也可将 `K10_SITE` 设为解包后应用内的 Site 目录。
- `web/sim/` 有网页按键面板和 Farad worker。部署后执行 `node tests/web-sim.test.mjs web`，检查固件启动与按键响应。
- `node --test tests/protocol.test.mjs tests/audio-orbit.test.mjs` 核对信道格式、APRS/NMEA、ADPCM、WAV 和过境计算。
- `node tests/arm-serial.mjs <仿真 Python> <8.01.49 归档目录>` 从两份本地 8.01.53 应用映像回放 USB 握手和读取信道。
- `node tests/arm-ble.mjs <仿真 Python> <8.01.49 归档目录>` 把客户端帧送入工作台固件的 BLE 串口接收环，核对调频恢复、写频回读、短波和 WAV。
- `tests/browser-radio.mjs` 用 Playwright 将移动宽度下的页面连接到同一 ARM 仿真。可用 `K10_PLAYWRIGHT` 指定 Playwright 模块、`K10_CHROMIUM` 指定浏览器。
- 设置 `K10_ARM_PY` 为包含 Unicorn 的 Python 路径、`K10_ARM_ARCHIVE` 为 8.01.49 仿真归档目录后运行 `testDebugUnitTest`。加上 `K10_ARM_INSTALL=1` 时，先回放两版 CPS 刷写、普通 USB 枚举与配套资源补装，再用同一块模拟板接收 Kotlin 客户端以 20 B 分段发送的真实帧。回复来自手台 UART，覆盖握手、断开重连、中文信道、GPS、调频、短波和 ADPCM。
- `node tests/arm-ble.mjs <仿真 Python> <8.01.49 归档目录> --install` 运行相同的固件安装联测，用网页协议读写。 `node tests/browser-radio.mjs <仿真 Python> <归档目录> mainDirect --install` 进一步使用 Chromium 界面和模拟的 GATT 设备。加 `--serial` 改用模拟 USB 端点，加 `--webusb --touch --listen` 回放手机 USB 直连、静音、触屏和重连，检查接收中按下 PTT、原厂禁发和松开。蓝牙模式加 `--impaired` 可延后连接事件，丢弃两次屏幕摘要、截断整页回包并丢弃一次 PTT 回执。测试覆盖控制层和固件指令，实际蓝牙模块与手机射频链路需要真机验证。
- Android 整机仿真使用英文界面的 Android Emulator。启动时加 `-netsim-args "--hci-port=22378 --no-test-beacons"`，开启模拟器蓝牙，再用包含 Bumble 和 Unicorn 的 Python 运行 `tests/android-gatt-radio.py <APK> <归档目录> main --serial emulator-5568`。默认 ATT MTU 247，`--mtu 23` 覆盖低容量链路，`--without-response` 模拟只支持无响应写入的 FFF2。数字直输版使用 `mainDirect`。加 `--audio` 可检查电压、切换主侧和 12 秒音频播放。用 `--audio --drop-long` 丢掉部分长帧并截断其余长帧，检查自动切换和录音保存。加 `--drop-audio-ack` 同时丢掉开启回执。用 `--drop-first-hello --drop-status 2` 先后丢掉首次握手和两次状态回复，核对电台页 A/B 频率、信道读写和手动重连。`--compact-only` 持续丢弃完整状态回复，`--saved-only` 还会丢弃频率短回复。
- `android/LICENSE` 和 `android/NOTICE` 保留 [f0c Android 源码](https://github.com/f0c/uv-k10-pro-firmware-custom/tree/44b53225f185380c2588606f801d3cbfa36adc77/android) 的许可和归属。Farad WASM 对应源码固定在 [fork 提交](https://github.com/guanzi008/farad/tree/e9c6f9e0b274efe32be2eb2dda9ad8707a10346a)。

使用 `--audio --outage --retune` 可在握手成功后丢弃 17 秒实时查询回复，保留原厂读信道回复，然后在原连接上接收音频并核对调频回读。

在 Android 模拟器测试中，`--stall-write` 延迟第一次实时状态写入回执，`--audio --stall-audio-poll` 延迟开启音频后的状态回执。两项都要求开启自动重连，使用有响应写入。USB 测试 `RadioTransportTest` 使用相同的本地 ARM 环境变量，覆盖两种键盘版、分包、地址核对和短写中止。
