# ESP32 UV-K10 BLE rail simulator

Simulates the radio's BLE UART so the iOS RAIL tab can be tested without RF
or firmware.  No firmware change and no Web TNC change are needed: the ESP32
sends the same **raw** pages the K10 sends today.

## Hardware

- ESP32 board on a USB serial port (the test board is a CH340 at **COM3**).
- Flash the `.ino` with Arduino IDE / arduino-cli, board "ESP32 Dev Module",
  library **NimBLE-Arduino** (hierarchical `NimBLEDevice` API).

## Files

- `cases.json` — test pages: LBJ short, LBJ detail, LBJ merged, TDCS.
  Edit this to change train numbers, direction, speed, km, route, coordinates.
- `mkframe.py` — turns `cases.json` into `frames.h` (C byte arrays and the
  framed 0x02BD / 0x0741 / 0x0744 replies).  Run it after every edit:

  ```powershell
  cd D:\新建文件夹\uvk10ble\tools\esp32_rail_sim
  python mkframe.py
  ```

- `esp32_rail_sim.ino` — NimBLE peripheral `UV-K10-SIM`:
  - service `0xFF12`, write `0xFFF2`, notify `0xFFF3`
  - `0x02BC → 0x02BD` with a 16-byte version body, so the app handshake passes
  - `0x0740 → 0x0741` with all four pages in one reply
  - `0x0744` push every 4 s, one page at a time, cycling through the cases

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
`(addr, func, bcd)` into `cases.json`, regenerate `frames.h`, and the app
sees the same data the K1 decoder produced.
