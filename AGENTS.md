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

## RAIL 合并规则（照 K1 `lbj_dual.c`）

- 匹配优先级：8 位车号(reg) → 6 位车次数字(trainKey) → 2 秒内"短块等详情 /
  详情等短块"的互补配对（`LBJ_MERGE_SECS=2`）。
- 短块只写车次/方向/速度/公里标；详情块只写前缀/车型/车号/线路/经纬度；
  65 字符合并块两边都写。新字段覆盖旧字段，时间取最新。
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
