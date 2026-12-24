# AGENTS.md — uvk10ble (iOS + Android RAIL app)

## 仓库定位

- 私有库 `troilus/uvk10ble`。**只推私有库**，绝不推公开 fork。
- 同时包含 iOS SwiftUI App（`UVK10BLE/`）和 Android RAIL APK（`android/`）。
- **iOS 的地图是 Apple MapKit（MKMapView）**；自绘高德瓦片是 Android
  `RailMapView.kt`，别把两者搞混。
- iOS 没有 "APRS Monitor" 详情页实现，只有 APRS 的 Monitor 原始包子页；
  RAIL 的详情页是 `Views/RailDetailView.swift`。

## BLE 协议（给 ESP32 模拟器用）

- 服务 `0xFF12`，写 `0xFFF2`，通知 `0xFFF3`（16-bit CBUUID，会匹配 0000xxxx 前缀）。
- 帧：`AB CD | payloadLen u16 LE | cmd u16 LE | bodyLen u16 LE | body |
  crc16_8408(payload) u16 LE | DC BA`。
  CRC：init 0xFFFF，反射 poly 0x8408，最后取反。
- 握手 `0x02BC → 0x02BD`，回复 body 前 16 字节是版本字符串（NUL 结尾）。
- K10 的 `FFF2` 只转发 **write without response**（Write Command）；带应答的 Write
  Request 在 GATT 层成功但模块不往电台串口转发，表现就是“握手未收到 0x02BD”。
  见 `lbjradioweb/_offline/railtnc/js/ble.js` 的实测注释，`BleManager.writeRaw()`
  现在先无应答、失败才回退带应答。
- `0x02BC` 只发 8 字节 body（session + UTC）＝ 20 B 整帧：固件只读 `body[0..3]`
  和 `body[4..7]`，iOS 附带的 16 字节手机坐标被忽略，却把帧撑到 32 B 而必须分包。
  K10 连接也要 `requestMtu(185)`，一帧尽量一次写完；分包之间留 5 ms，并用锁串行化。
- RAIL：`0x0740 → 0x0741`（轮询全部页），`0x0744` 是解码时主动推一页。
  body = `[Len][Drops][Mode][Rssi int8][type][plen][payload]...`。
  - type 1 = LBJ：`addr u32 LE + func u8 + ASCII BCD`；
    `func 3=上行, 1=下行`；addr 1233999/4000 短块，1234001/4002 详情块，
    `len>=65` 合并块（前 15 短 + 后 50 详情）。
  - type 2 = TDCS：原始 45 字节 A 类帧，`f[0]=0x0C, f[1]=43, f[10]=32`。
- **K10 固件发的是 raw 页，不是合并记录**：`rx_event.c` 的独立 ring，
  `lbj_dual.c` 的 history 合并只给机器 UI 用。所以合并逻辑在 App 侧做。
- Android（`android/app/src/main/java/com/troilus/uvk10rail/`）的 RAIL 功能已向
  iOS 对齐：`RailTrainType.kt` 移植车次类型表；`RailRecord.kt` 有短/详情合并、
  TDCS 18 字段、车次前缀/车型/线路/原始页；`RailRepository.kt` 做 2 s / 30 s
  合并和 90001–91998 / 93001–94998 硬过滤（固件 HIDE9 之前就推送，必须 App 过滤）。
  经纬度切片用 `d[30..<39]` / `d[39..<47]`（不是 6/5 字符），否则定位解不出。
  地图白色圆角车次徽标、列表两列字段网格、定位 LBJ 点击跳地图居中也都对齐 iOS。
  iOS 的 `RailDetailView.swift` 当前没有被引用，Android 没有新增 iOS 不存在的详情页。
- **线路名是 GB2312 字节**：`RailRecord.swift` 的 `decodeRoute()` 必须按 GB18030
  （`CFStringEncodings.GB_18030_2000` → `String.Encoding`）解码；旧代码用 `.utf8`
  会得到 U+FFFD，表现为「线路」栏空白。模拟器的 `mkframe.py` 也必须把 4-bit
  用 BCD 字母表 `0123456789*U -)(` 编码，不能用 `%X`（`A`–`F` 不是合法 BCD 字符）。

## K 头 BLE 适配器（K5V1 / K1 / K5V3）

- 适配器是 BLE ↔ K 头 UART 透明桥（BF_Writer 等），GATT 表：
  服务 `0xFF00`，写 `0xFF02`（**write without response**），收 `0xFF01`
  （**indicate**）。不是 K10 的 `0xFF12/FFF2/FFF3`。
- 适配器后面就是电台的 K 头 UART，字节和 CH340 插上去完全一样，所以协议层
  直接复用 `UvVcpProtocol`：`0x0514 → 0x0515`、200 ms `0x0740 → 0x0741`，
  body 仍由 `BleProtocol.parseRailBody()` 解析。
- `BleManager` 先找 `0xFF12`；没有就按特征 UUID 找 `FF02/FF01`，把方言标成
  `K1_ADAPTER`。FF01 的 CCCD 必须写 `ENABLE_INDICATION_VALUE`（0x02 0x00），
  写成 notify 的 0x01 0x00 会一条数据都收不到。
- FF02 是 writeNR，**不能等 `onCharacteristicWrite`**；`writeRaw` 按特征属性
  选择 NR 或带应答写入。K1 分支连上后 `requestMtu(185)`：一帧 0x0741 最大
  152 B，MTU 23 要拆 8 个通知。
- **FF00 里还有 `0xAE10`（模块 UART 波特率，u32 LE Hz）和 `0xAE01/0xAE02`
  （BLE 级回环）**。BF_Writer 上电时 AE10 不是 38400；在写 `00 96 00 00`
  （38400）之前，桥**不转发任何字节**，电台永远不应答。App 在 0x0514 前先读
  AE10，已是 38400 就跳过，否则写 38400 并等 150 ms。AE10 只能当配置口，
  AE01/AE02 只能当回环，都不能选作数据通道。
- **Android 必须等 CCCD 的 `onDescriptorWrite` 成功后再置 `Connected`**：
  `requestMtu` 和 `writeDescriptor` 还在队列里时写 AE10，`writeCharacteristic`
  会返回 `ERROR_GATT_WRITE_REQUEST_BUSY`，表现为“AE10 写入失败”。
- **K 头链路没有主动推送**：fusion 的 `UART_RailPushTick()` 在
  `#if defined(ENABLE_USB)` 里且只往 VCP 发；适配器上收到的 0x0741 全是轮询
  回复。App 按 200 ms 轮询，写完最多等 150 ms 回包，再补到 200 ms（38400 下
  152 B 约 40 ms，9600 下 158 ms，不能盲写）。
- K 头 UART 固定 **38400**（固件已删除速率菜单）；K 头蓝牙适配器和有线
  K 头写频线一样。USB-C 直连 115200 不受影响。
- 0x0514 会关背光并把串口/TX 占用计时重置 6 秒，和有线 K 头一样，只发一次。
- iOS 的 `K10Protocol.swift` 已加 `K1Vcp` 帧编解码，`K10BleManager` 有同样的
  方言检测；iOS 端只做 RAIL 监视，不把 K1 当 K10 去读 Flash/APRS。

## USB Type-C / K 头（K1 / K5 V3 / K10 Pro）

- 电台枚举为 CDC-ACM（虚拟串口），**115200 8N1**，VID `0x36B7` / PID `0xFFFF`；
  K1 与 K10 相同。Android 没有串口 API，`UsbRailLink.kt` 直接驱动 bulk 端点：
  claim COMM+CDC_DATA 接口、SET_LINE_CODING、DTR/RTS（0x0003）。
- **K 头写频线**：CH340 / CP210x / FTDI / PL2303，**38400 8N1**（`App/driver/uart.c`
  的 USART1 PA9/PA10）。App 用 `usb-serial-for-android:3.7.0`（JitPack）打开，
  按 VID 自动选路；`UsbRailLink.Kind` 区分 CDC 与 SERIAL，传输层在
  `Pipe`/`CdcPipe`/`SerialPipe`，协议层一行不改。K 头 UART 固定 **38400**
  （固件已删除速率菜单）；接 K 头 BLE 适配器时同样是 **38400**。
- 两条链路共用：`0x0514` 握手、200 ms `0x0740` 轮询、`UvVcpProtocol` 解析。
  **固件的会话时间戳按端口存**，换端口（USB-C ↔ K 头）必须重新握手。
- 帧（`UvVcpProtocol.kt`，照 K1 `App/app/uart.c` 和 tnc `js/vcp.js`）：
  `AB CD | size u16 LE | XOR(cmd u16 | bodyLen u16 | body | crc16) | DC BA`
  - `size = 4 + body`，不足偶数补 1 字节；
  - CRC 是 **CRC-16/0x1021，init 0**（不是 BLE 的 0x8408）；
  - XOR 表 `16 6C 14 E6 2E 91 0D 40 21 35 D5 40 13 03 E9 80`，
    从 cmd 到 CRC 全部异或；回复的 CRC 槽是 `FF FF` 占位，靠 footer 校验。
- 握手 `0x0514`（4 字节时间戳）→ `0x0515`（前 16 字节版本串）。
  **注意：K1 的 CMD_0514 会关电台背光**（和网页 TNC 一样）。
- 监视 `0x0740` → `0x0741`，body 与 BLE 的 `0x0741` 完全同构
  （`[Len][Drops][Mode][Rssi][records]`），所以直接复用
  `BleProtocol.parseRailBody()`。App 每 200 ms 轮询一次。
- K10 自定义固件同时接受 K5/XOR 方言；K10 原厂 plain 方言（CRC-8408）不做兼容。
- 设置页有“蓝牙 / USB / K 头写频线”连接入口；同一时刻只允许一种传输。
  插线只刷新设备列表，点“连接”才建立会话；拔线自动断开。
  设备列表会标注 `USB-C 直连 · 115200` 或 `K 头写频线 · 38400`。
- K 头双针线会顶开 2.5 mm 座内的喇叭切换开关；只用 3.5 mm 单针适配器可保留外放。
- 只推私有库 `troilus/uvk10ble`。

## Android UI（2026-12 更新）

- 应用名 `LBJ固件伴侣`（`res/values/strings.xml`），包名仍是
  `com.troilus.uvk10rail`（保持覆盖安装）。
- 顶栏只留一个连接状态圆点：绿=已连接、橙=连接中、红=错误、灰=未连接；
  连接/断开都移到“设置”页。
- **`TabRow` 必须放在 `Scaffold` 的 `topBar` 里**（和 `TopAppBar` 同一个
  `Column`），不能放进内容 `Column`：地图是原生 `AndroidView`，绘制层级在
  Compose 内容之上，放进内容区会把三个标签盖住（0.0.2 修）。地图容器再加
  `clipToBounds()` 兜底。
- 卡片按 iOS `RailTabView` 对齐：类型标题带图标、车次等宽加粗、两列字段
  （key 11sp 次要色 / value 12sp semibold）、原始页等宽、低质量/仅原始橙色标记。
- **仅原始码卡片默认隐藏**（`quality == 2`），设置页开关控制；
  长按卡片弹确认框删除；清空记录也移到设置页。
- 地图：拖动方向已修正（`center += distance / (tile * scale)`）；缩放用 Float
  `zoom` + `floor(zoom)` 瓦片 + `2^(zoom-floor)` 缩放，双指连续；右上角 +/−；
  手机定位用 `LocationManager`（不依赖 GMS），WGS-84 → GCJ-02 后画蓝点，
  首次定位居中到 **直径 5 km**；用户拖动/缩放后不再自动回中，右下角定位 FAB 重新居中。
- 地图中心内部存 **GCJ-02**（高德瓦片坐标系），列车/手机坐标在入口或绘制时转换；
  否则 5 km 级别会有约 500 m 偏移。

## RAIL 合并规则（照 K1 `lbj_dual.c`）

- 匹配优先级：**2 秒内待配的短块**（详情/合并页优先并入刚到的短报文卡）→
  8 位车号(reg) → 6 位车次数字(trainKey) → 2 秒内"短块等详情 / 详情等短块"
  的互补配对（`LBJ_MERGE_SECS=2`）。先匹配 reg 会把今天的详情并进昨天同车号的
  旧卡（标题还是旧车次），0.0.4 起短块优先。
- 短块只写车次/方向/速度/公里标；详情块只写前缀/车型/车号/线路/经纬度；
  65 字符合并块两边都写。新字段覆盖旧字段，时间取最新（`lastShortTime` 取
  max，短半段允许覆盖旧标题，对齐 `lbj_dual.c` 1701-1731 的搬移分支）。
- 详情页单独到达时**借用会话短块**（`sessTrainKey/sessSpeed/sessKm`，仅用于
  显示，不参与合并键），对应固件 `format()` 的 `g.sess`；否则卡片标题是 `--`。
- 地址：`1233980..1234020` 全部接收，`1233999..1234002` 才算报告；
  `1234008` 是授时页，只进日志不成卡；未知地址不再被静默隐藏。
- **记录页下半区是接收日志**（`RailDebug`，内存 400 行）：每帧 `0x0741/0x0744`
  的 `Len/Drops/Mode/Rssi`、每条记录 `addr/长度/短·详/判定`，以及"收 N · 记录 M ·
  丢 D"；可复制/清空。用来区分"根本没收到"（无 body）和"收到但并/藏错了"。
- 地图不画没有自己短半段车次的卡片（`trainKey` 为空，含借用会话车次的详情页），
  避免匿名/错标点。
- **固件 v5.6.19 起主动推送**：每解出一页，`UART_RailPushTick()`（10 ms 片）
  立即发一帧**未经请求的 `0x0741`**，body 与轮询回复完全相同
  （`[Len][Drops][Mode][Rssi][一条记录]`），因此复用同一解析器；app 只有在
  “没有在途轮询”时收到的帧才算推送。
  推送有两个前提：主机每 200 ms 的 `0x0740` 续 2 s 租约，以及 `dtr_enable`
  （只有电台自己的 USB-C CDC 口会置位；**K 头写频线不推送**，继续靠轮询）。
  空轮询（`Len=0`）只计数不写日志，否则 5 Hz × 80 s 就把 400 行环形冲掉。
  调试日志按 `PUSH`/`POLL` 标注帧，设置页显示“推送/轮询/空轮询/丢弃”计数，
  可据此判断是固件没发还是 app 没收到。
- TDCS 按 `class + 车次号`，30 秒窗口（`TDCS_MERGE_SECS`）。
- 车次类型表 `Models/RailTrainType.swift` 从 Web TNC `train_type.js` 移植；
  2026 版里 D=动集、X/G/T/K=高速，军车号（90001-91998/93001-94998）屏蔽。
  显示时去前导零：`D 0000846 → D846`。
- 经纬度解码坑：`dmsToDeg` 需要 `dg+6` 个字符，所以经度要传 `d[30..<39]`、
  纬度传 `d[39..<47]`，原先用 6/5 字符切片永远解不出来。

## 地图 / UI

- RAILMAP span `0.4°`（原来固定 200 km 且只在首条记录时设一次）。
  中心优先手机定位 → 第一条有坐标记录；用户手动拖动后不再自动居中。
- banner 必须是地图的兄弟节点（VStack 下方），不能用 ZStack 盖在地图上，
  否则会被地图缩放挡住。
- 详情页不打印经纬度数字，只给 `location.fill` 按钮；点击切回 RAILMAP 并居中。
- 列表卡片：类型标题独占一行；只有**已定位 LBJ** 整行可点，点了直接跳地图，
  不打开详情；TDCS / 未定位 LBJ 纯展示不可点（卡片已显示全字段）。
- 地图标记：白色圆角标签，里面直接写车次，不用 emoji。

## 测试

- `tools/esp32_rail_sim/`：ESP32 伪装 UV-K10。
  **`micropython/main.py` 是当前方案**（MicroPython **v1.25.0**，1.7 MB 固件，
  已烧到 COM3）；`esp32_rail_sim.ino` 是 Arduino/NimBLE 备选，需要 380 MB
  toolchain，代理下反复超时，别走那条。
  - **v1.29.0 的 `gap_advertise` 实测把 adv_data 丢了**（PC 扫到设备但无
    name/UUID），换回 v1.25.0 才正常。
  - **广播 AD 结构坑**：名字必须写成 `\x0b\x09UV-K10-SIM`
    （长度=1+10=11，type=0x09）。之前写成 `\x09UV-K10-SIM`，`\x09` 被当成
    长度、`U`(0x55) 被当成 type，手机只读到 manufacturer data，看不到名字。
  - 验证工具：`pip install bleak`，扫到 `UV-K10-SIM` + `0000ff12-...` 即成功。
- PC 手动发射：`python tools/esp32_rail_sim/send_tool.py`（Tkinter，COM3），
  填参数点「单次发射」/「连续发射」；它发 `#PUSH <hex>` 串口行给 ESP32，
  `main.py` 用 `uselect.select([sys.stdin])` 解析后转成 `0x0744` 通知。
- TDCS 字段对照 TNC：`station/section/route` 是**原始数值代码**不是 ASCII；
  公里标格式 `K123+045^` / `-K123+045v`（含 kmValid/kmNeg/kmInc）；
  `locoType` 走机型表显示 `8G (201)`。
- 90001–91998 / 93001–94998 在 `RadioStore` 入口**硬屏蔽**：固件
  `RX_EVENT_*` 推送发生在 `ENABLE_LBJ_HIDE9` 判断之前，所以 App 必须自己丢。
  `cases.json` 定义 LBJ 短/详情/合并 + TDCS 测试页，`mkframe.py` 同时生成
  `frames.h`（Arduino）和 `cases.py`（MicroPython）。改完必须重跑
  `python mkframe.py`，再用 mpremote 把 `cases.py` 推上板。
- 测试板 CH340 在 **COM3**（MAC `38:3e:51:d4:b8:64`，BLE 地址 `...:66`）。
  MicroPython 的 `ble.config(gap_name/rxbuf)` 会报
  `ValueError: unknown config param`，设备名必须写进 adv data 的 AD 结构。
- iOS 构建只能走 GitHub Actions `build-ipa.yml`（`macos-latest`，
  `macos-15` 曾反复排队超时），产物 unsigned IPA，用 Sideloadly/AltStore 签名。
  **`build-ipa.yml` 只有 `workflow_dispatch`，push 不会自动编译**：
  推完必须 POST `/repos/troilus/uvk10ble/actions/workflows/build-ipa.yml/dispatches`
  （`{"ref":"main"}`）触发，然后从 run 的 `UVK10BLE-unsigned-ipa` artifact 取 IPA。
  本轮产物：`D:\新建文件夹\UVK10BLE-artifact\UVK10BLE-1.0.0-4-unsigned.ipa`。
- Windows 上 GitHub API / 大文件下载走 `socks5h://127.0.0.1:10810` 代理；
  arduino-cli 内置下载器对 GitHub Releases 大文件会超时，改用
  `curl.exe -L -C - --proxy socks5h://127.0.0.1:10810` 断点续传到
  `%LOCALAPPDATA%\Arduino15\staging\packages\` 再装核心。
- Android APK 签名 keystore `D:\新建文件夹\uvk10rail.jks`，alias `uvk10rail`，
  密码 `uvk10rail2026`；CI 用 apksigner v2+v3。
