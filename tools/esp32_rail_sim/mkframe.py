#!/usr/bin/env python3
"""Build UV-K10 BLE rail frames from cases.json and emit frames.h for the
ESP32 sketch.  The wire format is the one in the iOS K10Protocol.swift:
    AB CD | plen(u16 LE) | cmd(u16 LE) | bodylen(u16 LE) | body | crc(u16 LE) | DC BA
with crc = crc16_8408(cmd + bodylen + body), init 0xFFFF, reflected, inverted.
"""
import json
import struct
from pathlib import Path

HERE = Path(__file__).resolve().parent
NIB = "0123456789*U -)("
ASCII_TO_NIB = {c: i for i, c in enumerate(NIB)}


def crc16_8408(data: bytes) -> int:
    c = 0xFFFF
    for b in data:
        c ^= b
        for _ in range(8):
            c = (c >> 1) ^ 0x8408 if c & 1 else c >> 1
    return (~c) & 0xFFFF


def frame(cmd: int, body: bytes) -> bytes:
    payload = struct.pack("<HH", cmd, len(body)) + body
    return b"\xAB\xCD" + struct.pack("<H", len(payload)) + payload + \
        struct.pack("<H", crc16_8408(payload)) + b"\xDC\xBA"


def short_block(s: dict) -> str:
    digits = s.get("digits", "").ljust(6)[:6]
    speed = s.get("speed", "000").rjust(3, "0")[:3]
    km = s.get("km", "00000").rjust(5, "0")[:5]
    return digits + speed + " " + km          # 6 + 3 + 1 + 5 = 15


def detail_block(d: dict) -> str:
    prefix = (d.get("prefix", "") + "  ")[:2]
    pre = ""
    for ch in prefix:
        v = ord(ch)
        pre += NIB[(v >> 4) & 0x0F] + NIB[v & 0x0F]   # 4 chars
    ident = (d.get("modelCode", "000") + d.get("locoNo", "00000"))[:8].ljust(8, "0")
    route_bytes = d.get("route", "").encode("gb2312", errors="replace")[:6]
    route_bytes = route_bytes.ljust(6, b"\xA1")        # 3 GB2312 chars + A1A1 pad
    # The LBJ BCD alphabet encodes 10..15 as "*U -)(", not "A".."F".
    # Using %X here produced illegal BCD cells, so iOS/Android saw a
    # corrupted route field even before the UTF-8/GB2312 decoding issue.
    route = "".join(NIB[(b >> 4) & 0xF] + NIB[b & 0xF] for b in route_bytes).ljust(16, "0")
    lon = (d.get("lon", "000000000") + "0" * 9)[:9]
    lat = (d.get("lat", "00000000") + "0" * 8)[:8]
    return pre + ident + "  " + route + lon + lat + "   "   # 4+8+2+16+9+8+3 = 50


def tdcs_frame(c: dict) -> bytes:
    f = bytearray(45)
    f[0], f[1], f[10] = 0x0C, 43, 32
    f[2] = 0
    f[3], f[4] = 0x3F, 0x1F
    f[7:10] = b"\x1F\x8C\x30"                  # not a TEST frame
    p = 11
    f[p] = c.get("sig", 0) & 0x0F
    f[p + 1] = c.get("sigType", 0) & 0x07
    f[p + 2] = c.get("crew", 0) & 0x03
    cls = (c.get("cls", "") + "    ")[:4]
    f[p + 3:p + 7] = cls.encode("ascii", errors="replace")
    f[p + 7:p + 10] = struct.pack("<I", int(c.get("trainNo", 0)))[:3]
    f[p + 10] = c.get("locoType", 0) & 0xFF
    f[p + 11] = 0
    f[p + 12:p + 14] = struct.pack("<H", int(c.get("locoNo", 0)))
    km = int(c.get("km", 0))
    km_flags = (0x80 if c.get("kmNeg") else 0) | (0x40 if c.get("kmInc") else 0)
    f[p + 14] = km & 0xFF
    f[p + 15] = (km >> 8) & 0xFF
    f[p + 16] = ((km >> 16) & 0x3F) | km_flags
    f[p + 17:p + 20] = struct.pack("<I", int(c.get("speed", 0)))[:3]
    f[p + 20:p + 22] = struct.pack("<H", int(c.get("weight", 0)))
    f[p + 22:p + 24] = struct.pack("<H", int(c.get("length10", 0)))
    f[p + 24] = c.get("cars", 0) & 0xFF
    f[p + 25] = c.get("station", 0) & 0xFF
    f[p + 26] = c.get("stationExt", 0) & 0xFF
    f[p + 27] = c.get("section", 0) & 0xFF
    f[p + 28] = c.get("route", 0) & 0xFF
    f[p + 29:p + 31] = struct.pack("<H", int(c.get("driver", 0)))
    f[p + 31] = c.get("driverExt", 0) & 0xFF
    crc = 0
    for b in f[:43]:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if crc & 0x8000 else (crc << 1) & 0xFFFF
    f[43], f[44] = crc >> 8, crc & 0xFF
    return bytes(f)


def lbj_record(c: dict) -> bytes:
    if c.get("detail"):
        if c.get("short"):
            bcd = short_block(c["short"]) + detail_block(c["detail"])
        else:
            bcd = detail_block(c["detail"])
    else:
        bcd = short_block(c.get("short", {}))
    addr = int(c["addr"])
    return bytes([1, 5 + len(bcd)]) + \
        struct.pack("<I", addr) + bytes([int(c.get("func", 0))]) + bcd.encode("ascii")


def record_bytes(c: dict) -> bytes:
    if c["kind"] == "lbj":
        return lbj_record(c)
    f = tdcs_frame(c)
    return bytes([2, len(f)]) + f


def c_array(name: str, data: bytes) -> str:
    rows = []
    for i in range(0, len(data), 16):
        rows.append("    " + " ".join(f"0x{b:02X}," for b in data[i:i + 16]))
    return f"static const uint8_t {name}[] PROGMEM = {{\n" + "\n".join(rows) + "\n};\n"


def main():
    cfg = json.loads((HERE / "cases.json").read_text(encoding="utf-8"))
    rssi = int(cfg.get("rssi", -72)) & 0xFF
    records = [(c["label"], record_bytes(c)) for c in cfg["records"]]

    # 0x0741: every record in one poll reply.
    all_records = b"".join(r for _, r in records)
    body_0741 = bytes([len(all_records), 0, 0, rssi]) + all_records

    # 0x0744: one record per unsolicited push.
    pushes = [bytes([len(r), 0, 1 if c["kind"] == "tdcs" else 0, rssi]) + r
              for c, (_, r) in zip(cfg["records"], records)]

    handshake_body = cfg.get("version", "8.01.52").encode("ascii")[:16].ljust(16, b"\0")

    out = ["// Generated by mkframe.py from cases.json -- do not edit by hand.\n"]
    out.append("#pragma once\n#include <Arduino.h>\n")
    out.append(c_array("HS_BODY", handshake_body))
    out.append(c_array("POLL_BODY", body_0741))
    for i, name in enumerate([lbl for lbl, _ in records]):
        out.append(c_array(f"PUSH_BODY_{i}", pushes[i]))
    out.append(f"static const uint8_t PUSH_COUNT = {len(pushes)};\n")
    out.append("static const char *const PUSH_LABELS[] PROGMEM = {\n")
    out.extend(f'    "{lbl}",\n' for lbl, _ in records)
    out.append("};\n")
    (HERE / "frames.h").write_text("".join(out), encoding="utf-8")

    # MicroPython variant: plain Python bytes literals, uploaded with mpremote.
    py = ["# Generated by mkframe.py from cases.json -- do not edit by hand.\n"]
    py.append(f"VERSION = {cfg.get('version', '8.01.52')!r}\n")
    py.append(f"RSSI = {rssi}\n")
    py.append(f"HS_BODY = {handshake_body!r}\n")
    py.append(f"POLL_BODY = {body_0741!r}\n")
    py.append("PUSH_BODIES = [\n")
    py.extend(f"    {p!r},\n" for p in pushes)
    py.append("]\n")
    py.append("PUSH_LABELS = [\n")
    py.extend(f"    {lbl!r},\n" for lbl, _ in records)
    py.append("]\n")
    (HERE / "cases.py").write_text("".join(py), encoding="utf-8")

    print(f"handshake {len(handshake_body)} B, poll {len(body_0741)} B")
    for i, (lbl, r) in enumerate(records):
        print(f"  push {i}: {lbl} record={len(r)} B")
    print(f"wrote {HERE / 'frames.h'}")


if __name__ == "__main__":
    main()
