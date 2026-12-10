#!/usr/bin/env python3
"""Tkinter panel to manually build and push LBJ/TDCS pages to the iOS app.

The PC talks to the ESP32 simulator over COM3 (USB serial).  It sends a line
`#PUSH <hex>`; the MicroPython main.py turns it into a 0x0744 BLE notify.
"""
import json
import sys
from pathlib import Path

import serial
import tkinter as tk
from tkinter import ttk, messagebox

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import mkframe  # noqa: E402

CASES_FILE = HERE / "cases.json"
RSSI = -72
PORT = "COM3"


class App:
    def __init__(self, root):
        self.root = root
        root.title("UV-K10 RAIL simulator - manual TX")
        self.loop = False

        top = ttk.Frame(root, padding=8)
        top.pack(fill="x")
        ttk.Label(top, text="预设:").grid(row=0, column=0, sticky="w")
        self.preset = ttk.Combobox(top, width=28, state="readonly")
        self.preset.grid(row=0, column=1, sticky="w")
        self.preset.bind("<<ComboboxSelected>>", self.load_preset)
        ttk.Button(top, text="刷新", command=self.load_presets).grid(row=0, column=2, padx=4)

        self.kind = ttk.Combobox(top, values=["lbj", "tdcs"], width=8, state="readonly")
        self.kind.current(0)
        self.kind.grid(row=1, column=0, sticky="w")
        ttk.Label(top, text="(切换后填写下方字段)").grid(row=1, column=1, columnspan=2, sticky="w")

        self.body = ttk.Frame(root, padding=8)
        self.body.pack(fill="both", expand=True)

        self.v = {}
        self.build_lbj()
        self.build_tdcs()
        self.show_fields()

        btns = ttk.Frame(root, padding=8)
        btns.pack(fill="x")
        ttk.Button(btns, text="单次发射", command=self.send_once).pack(side="left", padx=4)
        ttk.Button(btns, text="连续发射 (4s)", command=self.start_loop).pack(side="left", padx=4)
        ttk.Button(btns, text="停止", command=self.stop_loop).pack(side="left", padx=4)
        ttk.Button(btns, text="存为预设", command=self.save_preset).pack(side="left", padx=4)
        self.status = ttk.Label(root, text="", foreground="green", padding=4)
        self.status.pack(fill="x")

        self.load_presets()

    def field(self, parent, row, col, key, label, default="", pfx=""):
        ttk.Label(parent, text=label).grid(row=row, column=col * 2, sticky="w", padx=(0, 4))
        var = tk.StringVar(value=str(default))
        ttk.Entry(parent, textvariable=var, width=16).grid(row=row, column=col * 2 + 1, sticky="w", padx=(0, 12))
        self.v[pfx + key] = var

    def build_lbj(self):
        f = ttk.LabelFrame(self.body, text="LBJ 列车预警", padding=8)
        f.grid(row=0, column=0, sticky="nsew")
        self.lbj = f
        self.field(f, 0, 0, "lbj_mode", "报文", "短")
        self.field(f, 0, 1, "addr", "地址", 1233999)
        self.field(f, 0, 2, "func", "func(3上/1下)", 3)
        self.field(f, 1, 0, "digits", "车次数字", "846")
        self.field(f, 1, 1, "lbj_speed", "速度", "087")
        self.field(f, 1, 2, "lbj_km", "公里标", "01234")
        self.field(f, 2, 0, "prefix", "前缀", "D ")
        self.field(f, 2, 1, "modelCode", "车型码", "201")
        self.field(f, 2, 2, "lbj_locoNo", "车号后5位", "12345")
        self.field(f, 3, 0, "lbj_route", "线路", "京广线")
        self.field(f, 3, 1, "lon", "经度", "106453000")
        self.field(f, 3, 2, "lat", "纬度", "28234000")

    def build_tdcs(self):
        f = ttk.LabelFrame(self.body, text="TDCS 车次号校核", padding=8)
        f.grid(row=0, column=0, sticky="nsew")
        self.tdcs = f
        self.field(f, 0, 0, "cls", "车次种类", "D")
        self.field(f, 0, 1, "trainNo", "车次号", 846)
        self.field(f, 0, 2, "sig", "信号(0-6)", 3)
        self.field(f, 1, 0, "sigType", "信号类型", 4)
        self.field(f, 1, 1, "crew", "本务补机(0-3)", 1)
        self.field(f, 1, 2, "locoType", "车型码", 199)
        self.field(f, 2, 0, "locoNo", "机车号", 1234)
        self.field(f, 2, 1, "km", "公里标", 1234)
        self.field(f, 2, 2, "speed", "速度", 87)
        self.field(f, 3, 0, "weight", "总重", 3000)
        self.field(f, 3, 1, "length10", "计长x10", 120)
        self.field(f, 3, 2, "cars", "辆数", 12)
        self.field(f, 4, 0, "station", "车站", 65)
        self.field(f, 4, 1, "stationExt", "车站ext", 66)
        self.field(f, 4, 2, "section", "区间", 67)
        self.field(f, 5, 0, "route", "线路", 68)
        self.field(f, 5, 1, "driver", "司机", 123)
        self.field(f, 5, 2, "driverExt", "司机ext", 0)
        self.field(f, 6, 0, "kmNeg", "公里负(0/1)", 0)
        self.field(f, 6, 1, "kmInc", "公里增(0/1)", 1)

    def show_fields(self):
        kind = self.kind.get()
        self.lbj.grid_remove()
        self.tdcs.grid_remove()
        (self.lbj if kind == "lbj" else self.tdcs).grid(row=0, column=0, sticky="nsew")

    def load_presets(self):
        data = json.loads(CASES_FILE.read_text(encoding="utf-8"))
        self.cases = data["records"]
        self.preset["values"] = [c["label"] for c in self.cases]
        if self.preset["values"]:
            self.preset.current(0)

    def load_preset(self, _event=None):
        case = self.cases[self.preset.current()]
        kind = "tdcs" if case["kind"] == "tdcs" else "lbj"
        self.kind.set(kind)
        self.show_fields()
        if kind == "tdcs":
            for k in ("cls", "trainNo", "sig", "sigType", "crew", "locoType", "locoNo",
                      "km", "speed", "weight", "length10", "cars", "station",
                      "stationExt", "section", "route", "driver", "driverExt"):
                if k in case:
                    self.v[k].set(str(case[k]))
            self.v["kmNeg"].set("1" if case.get("kmNeg") else "0")
            self.v["kmInc"].set("1" if case.get("kmInc") else "0")
        else:
            short = case.get("short", {})
            detail = case.get("detail", {})
            mode = "合并" if short and detail else ("详情" if detail else "短")
            self.v["lbj_mode"].set(mode)
            self.v["addr"].set(case.get("addr", 1233999))
            self.v["func"].set(case.get("func", 3))
            for vk, dk in (("digits", "digits"), ("lbj_speed", "speed"), ("lbj_km", "km")):
                if dk in short:
                    self.v[vk].set(short[dk])
            for vk, dk in (("prefix", "prefix"), ("modelCode", "modelCode"),
                           ("lbj_locoNo", "locoNo"), ("lbj_route", "route"),
                           ("lon", "lon"), ("lat", "lat")):
                if dk in detail:
                    self.v[vk].set(detail[dk])

    def build_case(self):
        g = lambda k: self.v[k].get().strip()
        if self.kind.get() == "tdcs":
            return {
                "kind": "tdcs",
                "sig": int(g("sig")), "sigType": int(g("sigType")),
                "crew": int(g("crew")), "cls": g("cls"),
                "trainNo": int(g("trainNo")), "locoType": int(g("locoType")),
                "locoNo": int(g("locoNo")), "km": int(g("km")),
                "kmNeg": g("kmNeg") == "1", "kmInc": g("kmInc") == "1",
                "speed": int(g("speed")), "weight": int(g("weight")),
                "length10": int(g("length10")), "cars": int(g("cars")),
                "station": int(g("station")), "stationExt": int(g("stationExt")),
                "section": int(g("section")), "route": int(g("route")),
                "driver": int(g("driver")), "driverExt": int(g("driverExt")),
            }
        short = {"digits": g("digits"), "speed": g("lbj_speed"), "km": g("lbj_km")}
        detail = {"prefix": g("prefix"), "modelCode": g("modelCode"),
                  "locoNo": g("lbj_locoNo"), "route": g("lbj_route"),
                  "lon": g("lon"), "lat": g("lat")}
        mode = g("lbj_mode")
        c = {"kind": "lbj", "addr": int(g("addr")), "func": int(g("func"))}
        if mode in ("短", "合并"):
            c["short"] = short
        if mode in ("详情", "合并"):
            c["detail"] = detail
        return c

    def send(self):
        try:
            case = self.build_case()
            rec = mkframe.record_bytes(case)
            body = bytes([len(rec), 0, 1 if case["kind"] == "tdcs" else 0, RSSI & 0xFF]) + rec
            with serial.Serial(PORT, 115200, timeout=1) as s:
                s.write(("#PUSH " + body.hex() + "\n").encode("ascii"))
            self.status.config(text="sent %s (%d B)" % (case["kind"], len(rec)), foreground="green")
        except Exception as e:
            self.status.config(text="ERROR: %s" % e, foreground="red")
        return not self.loop

    def send_once(self):
        self.loop = False
        self.send()

    def start_loop(self):
        self.loop = True
        self.tick()

    def tick(self):
        if not self.loop:
            return
        self.send()
        self.root.after(4000, self.tick)

    def stop_loop(self):
        self.loop = False
        self.status.config(text="stopped", foreground="blue")

    def save_preset(self):
        case = self.build_case()
        case["label"] = "manual-%s" % case["kind"]
        data = json.loads(CASES_FILE.read_text(encoding="utf-8"))
        data["records"] = [c for c in data["records"] if c.get("label") != case["label"]]
        data["records"].append(case)
        CASES_FILE.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        self.load_presets()
        self.preset.set(case["label"])
        self.status.config(text="saved to cases.json", foreground="green")


if __name__ == "__main__":
    App(tk.Tk()).root.mainloop()
