# ESP32 UV-K10 BLE rail simulator

Simulates the radio's BLE UART so the iOS RAIL tab can be tested without RF
or firmware changes.  The ESP32 sends the same **raw** pages the K10 sends
today (the app does the short/detail merge itself).

## Two implementations

| Path | Toolchain | Status |
|---|---|---|
| **`micropython/main.py`** | MicroPython v1.25.0 + esptool + mpremote | **current, flashed to COM3** |
| `esp32_rail_sim.ino` | Arduino IDE + esp32 core + NimBLE-Arduino | kept as reference; needs ~380 MB toolchain |

MicroPython is the practical choice here: the firmware is 1.7 MB and flashes
in under a minute, while the Arduino core needs a 380 MB Xtensa/RISC-V
toolchain that kept timing out over the proxy.

**Use v1.25.0, not v1.29.0.** Both work at the GATT level, but v1.29.0's
`gap_advertise` ignored our adv data in testing; v1.25.0 advertises correctly.

## Flashed setup (this machine)

- Board: ESP32 with CH340 on **COM3** (MAC `38:3e:51:d4:b8:64`, BLE addr
  `38:3E:51:D4:B8:66`)
- Firmware: `C:\Users\wangli\AppData\Local\Temp\opencode\micropython\ESP32_GENERIC-20250415-v1.25.0.bin`

```powershell
python -m esptool --port COM3 erase_flash
python -m esptool --port COM3 --baud 460800 write_flash 0x1000 ESP32_GENERIC-20250415-v1.25.0.bin
cd D:\新建文件夹\uvk10ble\tools\esp32_rail_sim\micropython
python -m mpremote connect COM3 fs cp main.py :main.py
python -m mpremote connect COM3 fs cp cases.py :cases.py
python -m mpremote connect COM3 reset
```

Serial log should show `[SIM] advertising UV-K10-SIM`.

## Files

- `cases.json` — test pages: LBJ short, LBJ detail, LBJ merged, TDCS.
  Edit this to change train numbers, direction, speed, km, route, coordinates.
- `mkframe.py` — from `cases.json` generates **both** `frames.h` (Arduino) and
  `cases.py` (Python bytes literals).  Run it after every edit:

  ```powershell
  cd D:\新建文件夹\uvk10ble\tools\esp32_rail_sim
  python mkframe.py
  cd micropython
  python -m mpremote connect COM3 fs cp cases.py :cases.py
  ```

- `micropython/main.py` — BLE peripheral `UV-K10-SIM`:
  - service `0xFF12`, write `0xFFF2`, notify `0xFFF3`
  - `0x02BC → 0x02BD` with a 16-byte version body so the app handshake passes
  - `0x0740 → 0x0741` with all four pages in one reply
  - `0x0744` push every 4 s, one page at a time, cycling through the cases
  - packets are reassembled from 20-byte GATT writes and sent as 20-byte
    notifications (ATT default MTU)

## Wire format (matches `K10Protocol.swift`)

```
AB CD | payload len u16 LE | cmd u16 LE | body len u16 LE | body |
       crc16_8408(payload) u16 LE | DC BA
```

`crc16_8408`: init `0xFFFF`, reflected poly `0x8408`, final `~c`.

Rail body: `[Len][Drops][Mode][Rssi(int8)][type][plen][payload]...`
- LBJ payload: `addr u32 LE + func u8 + ASCII BCD chars`
  - `func 3 = 上行`, `func 1 = 下行`
  - address `1233999/1234000` = short page, `1234001/1234002` = detail page,
    `len >= 65` = merged page (first 15 short + last 50 detail)
- TDCS payload: the raw 45-byte A-class frame (`f[0]=0x0C, f[1]=43, f[10]=32`)

## Manual TX panel (PC)

```powershell
python tools/esp32_rail_sim/send_tool.py
```

Tkinter window with LBJ / TDCS tabs, presets loaded from `cases.json`, and
单次发射 / 连续发射(4s) / 停止 / 存为预设 buttons.  It builds the raw record
with `mkframe.record_bytes()` and sends `#PUSH <hex>\n` over COM3.  The ESP32
`main.py` parses that line with `uselect.select([sys.stdin])` and notifies the
phone as a `0x0744` push.  Verified by serial echo: `[SIM] serial push 26 bytes`.

## Expected app result

1. Connect to `UV-K10-SIM` in the app; handshake shows firmware `8.01.52`.
2. The short + detail pages of D846 fold into **one** entry:
   `列车预警 D846 上行 动集旅客列车`, speed 87, km 0123.4, model 8G,
   registration 20112345, route 京广线, and a green "已定位" badge.
3. The merged D846 page updates that same entry to speed 65 / km 0124.0 /
   下行 — proving "newest record updates the old one".
4. TDCS appears as `车次号校核 D846 动集旅客列车` with all TNC fields.
5. Tapping the located row opens the detail view; tapping "已定位" jumps to
   RAILMAP centered on the train.

## Real IQ captures (optional)

The K1 tree has two 821.25 MHz SDR IQ recordings:
`09-59-23_821250000Hz.wav`, `09-59-42_821250000Hz.wav` (2-ch I/Q, 250 kHz).
`tools/lbj_sim/make_audio.py` in that tree converts them to discriminator
audio, and `tools/lbj_sim/run.py` decodes real pages.  Copy a decoded page's
`(addr, func, bcd)` into `cases.json`, regenerate, and the app sees the same
data the K1 decoder produced.
