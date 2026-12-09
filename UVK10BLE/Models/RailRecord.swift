import Foundation

/// A decoded railway page received from the UV-K10 Pro LBJ firmware.
///
/// The radio hands over the raw page only (LBJ address/func/BCD text or a
/// TDCS 45-byte frame).  All field parsing happens here, ported from the
/// railtnc web page (`tools/railtnc/js/lbj.js` and `tdcs.js`) so the app and
/// the web page show the same fields.
struct RailRecord: Identifiable, Codable, Hashable {
    let id: String
    let kind: Kind
    let time: Date
    let rssi: Int

    enum Kind: String, Codable { case lbj, tdcs }

    // Common
    var trainNo: String = "--"
    var direction: String = "--"       // 上行 / 下行 / --
    var speed: String = "-"
    var km: String = "-"
    var routeName: String = ""
    var model: String = "--"

    // LBJ detail
    var address: UInt32 = 0
    var funcBits: UInt8 = 0
    var bcd: String = ""
    var hasDetail: Bool = false
    var registration: String = ""
    var latitude: Double? = nil
    var longitude: Double? = nil

    // TDCS
    var trainClass: String = ""
    var locoType: String = ""
    var locoNo: Int = 0
    var station: String = ""
    var section: String = ""
    var rawFrame: Data = Data()

    // MARK: - LBJ BCD alphabet (same as the decoder's 4-bit cells)
    private static let nib: [Character: UInt8] = [
        "0": 0, "1": 1, "2": 2, "3": 3, "4": 4, "5": 5, "6": 6, "7": 7,
        "8": 8, "9": 9, "*": 10, "U": 11, " ": 12, "-": 13, ")": 14, "(": 15,
    ]

    private static let detNib = 50
    private static let detMerged = 65
    private static let detMin = 15

    /// Direction from the address function bits (TB/T 3504-2018: parity bits,
    /// which match Chinese up=even/down=odd numbering).
    private static func direction(_ funcBits: UInt8) -> String {
        funcBits == 3 ? "上行" : (funcBits == 1 ? "下行" : "--")
    }

    private static func isLbj(_ addr: UInt32) -> Bool {
        (addr &- 1233999) <= 3
    }
    private static func hasDetail(_ addr: UInt32, _ len: Int) -> Bool {
        guard isLbj(addr) else { return false }
        return addr >= 1234001 ? len >= detMin : len >= detMerged
    }

    private static func digv(_ s: [Character], _ n: Int) -> Int {
        var v = 0
        for i in 0..<Swift.min(n, s.count) {
            let c = s[i]
            if c >= "0" && c <= "9" { v = v * 10 + Int(c.unicodeScalars.first!.value - 48) }
        }
        return v
    }

    private static func bcdpad(_ s: [Character], _ n: Int) -> Bool {
        var any = false
        for i in 0..<Swift.min(n, s.count) {
            let c = s[i]
            if c == " " { continue }
            if c < "0" || c > "9" { return false }
            any = true
        }
        return any
    }

    private static func dmsToDeg(_ s: [Character], _ dg: Int, hemi: Character) -> Double? {
        guard s.count >= dg + 6 else { return nil }
        for i in 0..<(dg + 6) where s[i] < "0" || s[i] > "9" { return nil }
        guard s[dg] <= "5" else { return nil }
        if dg == 3 && s[0] > "1" { return nil }
        let deg = digv(Array(s[0..<dg]), dg)
        let min = digv(Array(s[dg..<(dg + 2)]), 2) + digv([s[dg + 2]], 1) / 10
        var v = Double(deg) + Double(min) / 60.0
        if hemi == "W" || hemi == "S" { v = -v }
        return v
    }

    private static func decodePref(_ d: [Character]) -> String {
        var p = ""
        for i in 0..<2 {
            let hi = nib[d[i * 2]] ?? 0
            let lo = nib[d[i * 2 + 1]] ?? 0
            let v = (hi << 4) | lo
            if v > 0x20 && v < 0x7F { p.append(Character(UnicodeScalar(v))) }
        }
        return p
    }

    private static func decodeRoute(_ d: [Character]) -> String {
        var raw: [UInt8] = []
        for m in 0..<4 {
            let k = 14 + 4 * m
            guard k + 3 < d.count else { break }
            let hi = (nib[d[k]] ?? 0) << 4 | (nib[d[k + 1]] ?? 0)
            let lo = (nib[d[k + 2]] ?? 0) << 4 | (nib[d[k + 3]] ?? 0)
            if hi == 0 || lo == 0 { break }
            raw.append(contentsOf: [hi, lo])
        }
        var bytes: [UInt8] = []
        var i = 0
        while i < raw.count {
            let hi = raw[i]
            let lo = i + 1 < raw.count ? raw[i + 1] : 0
            if hi >= 0xA1 && hi <= 0xF7 && lo >= 0xA1 && lo <= 0xFE {
                i += 2
                if hi == 0xA1 && lo == 0xA1 { continue }
                bytes.append(contentsOf: [hi, lo])
            } else if hi >= 0x20 && hi < 0x7F {
                bytes.append(hi); i += 1
            } else {
                bytes.append(0x3F); i += 2
            }
        }
        return String(bytes: bytes, encoding: .utf8)?
            .trimmingCharacters(in: .whitespaces) ??
            String(decoding: bytes, as: UTF8.self).trimmingCharacters(in: .whitespaces)
    }

    private static let models: [Int: String] = [
        1: "JF", 3: "QJ", 5: "JS", 6: "KD7", 55: "LJK", 81: "DF21",
        101: "DF", 102: "DF2", 103: "DF3", 104: "DF4", 105: "DF4K", 106: "DF4C",
        107: "DF5", 108: "DF5W", 109: "DF6", 110: "DF7", 111: "DF8", 112: "DF9",
        113: "DF10", 114: "DFH1", 115: "DFH2", 116: "DFH3", 117: "DFH5", 118: "BJ",
        119: "BJW", 120: "ND2", 121: "ND3", 122: "ND4", 123: "ND5", 124: "NY5",
        125: "NY6", 126: "NY7", 127: "QY", 128: "DFH21", 129: "DF7B", 130: "DF5S",
        131: "DF7C", 132: "DF7S", 133: "GK1", 134: "GK1F", 135: "DF4E", 136: "DF7D",
        137: "GK1A", 138: "DF11", 139: "TA", 140: "DF10F", 141: "DF4D", 142: "DF8B",
        143: "DF12", 144: "DF7E", 145: "NYJ1", 146: "NZJ1", 147: "NZJ2", 148: "DF4DJ",
        149: "XSG", 150: "SZ", 151: "NJ2", 152: "DF7G", 153: "NDJ3", 156: "DF11Z",
        157: "FXN3D", 158: "DF11G", 160: "HXN3", 161: "HXN5", 162: "HXN3B", 163: "HXN5B",
        167: "FXN3B", 169: "FXN3C", 170: "FXN5C", 171: "FXN3-J", 201: "8G", 202: "8K",
        203: "6G", 204: "6K", 205: "SS1", 206: "SS3", 207: "SS4", 208: "SS5",
        209: "SS6", 210: "SS3B", 211: "SS7", 212: "SS8", 213: "SS7B", 214: "SS7C",
        215: "SS6B", 216: "SS9", 217: "SS7D", 218: "DJXM", 219: "DJ1", 220: "DJ2",
        221: "DJF", 222: "LJD", 223: "XFH", 224: "SS7E", 225: "SS4G", 226: "SS3C",
        228: "TS", 229: "DJ4HX", 230: "KTT", 231: "HXD1", 232: "HXD2", 233: "HXD3",
        234: "HXD1B", 235: "HXD2B", 236: "HXD3B", 237: "HXD1C", 238: "HXD2C", 239: "HXD3C",
        240: "HXD1D", 241: "HXD2D", 242: "HXD3D", 243: "FXD1B", 244: "FXD2B", 245: "FXD1",
        246: "FXD3", 247: "FXD1-J", 248: "FXD3-J", 249: "KZ25TA", 251: "KZ25TB",
        252: "HXD1D-J", 254: "FXD1H", 300: "XYSZ", 301: "CRH1", 302: "CRH2", 303: "CRH3",
        305: "CRH5", 306: "CRH380A", 307: "CRH380B", 308: "CRH380C", 309: "CRH380D",
        310: "CRH6A", 311: "CR400AF", 312: "CR400BF", 313: "CR300AF", 314: "CR300BF",
        315: "CRH2E", 316: "CRH6F", 330: "CJ1", 331: "CJ2", 332: "CJ3", 333: "CJ4",
        334: "CJ5", 335: "CJ6", 400: "GCD-1000J", 403: "GX-160",
    ]

    // MARK: - Constructors
    static func lbj(_ raw: K10Protocol.RailRawRecord, rssi: Int, now: Date = Date()) -> RailRecord {
        let chars = Array(raw.bcd)
        let det = hasDetail(raw.addr, chars.count)
        let merged = det && chars.count >= detMerged
        let start = merged ? chars.count - detNib : 0
        let d = Array(chars[start...])
        let pref = det && d.count >= 4 ? decodePref(d) : ""

        var r = RailRecord(
            id: "lbj-\(raw.addr)-\(raw.functionBits)-\(raw.bcd)-\(Int(now.timeIntervalSince1970))",
            kind: .lbj, time: now, rssi: rssi,
            trainNo: "--", direction: direction(raw.functionBits), speed: "-", km: "-",
            address: raw.addr, funcBits: raw.functionBits, bcd: raw.bcd, hasDetail: det
        )
        guard chars.count >= 15 else { return r }

        if det {
            r.routeName = d.count >= 30 ? decodeRoute(d) : ""
            if d.count >= 47 {
                r.longitude = dmsToDeg(Array(d[30..<36]), 3, hemi: "E")
                r.latitude = dmsToDeg(Array(d[39..<45]), 2, hemi: "N")
            }
            if d.count >= 12 && bcdpad(Array(d[4..<12]), 8) {
                r.registration = String(d[4..<12])
                let code = digv(Array(d[4..<7]), 3)
                r.model = models[code] ?? "--"
            }
        }

        let sb = merged ? chars : (det ? chars : chars)
        let digits = String(sb.prefix(6).filter { $0 != " " })
        if !digits.isEmpty {
            r.trainNo = pref + digits
        }
        if sb.count >= 9 && bcdpad(Array(sb[6..<9]), 3) {
            r.speed = String(digv(Array(sb[6..<9]), 3))
        }
        if sb.count >= 15 && bcdpad(Array(sb[10..<15]), 5) {
            let k = Array(sb[10..<15])
            r.km = String(k[0..<4]) + "." + String(k[4])
        }
        return r
    }

    static func tdcs(_ raw: K10Protocol.RailRawRecord, rssi: Int, now: Date = Date()) -> RailRecord? {
        let f = [UInt8](raw.frame)
        guard f.count >= 45, f[0] == 0x0C, f[1] == 43, f[10] == 32 else { return nil }
        let p = 11
        let cls = [f[p + 3], f[p + 4], f[p + 5], f[p + 6]]
            .map { $0 >= 0x20 && $0 < 0x7F ? String(UnicodeScalar($0)) : "" }.joined()
        let trainNo = Int(f[p + 7]) | (Int(f[p + 8]) << 8) | (Int(f[p + 9]) << 16)
        let locoType = String(format: "%02X", f[p + 10])
        let locoNo = Int(f[p + 12]) | (Int(f[p + 13]) << 8)
        let speed = (Int(f[p + 17]) | (Int(f[p + 18]) << 8) | (Int(f[p + 19]) << 16)) & 0x3FF
        let station = f[p + 25]
        let section = f[p + 27]

        return RailRecord(
            id: "tdcs-\(trainNo)-\(Int(now.timeIntervalSince1970))",
            kind: .tdcs, time: now, rssi: rssi,
            trainNo: cls.isEmpty ? String(trainNo) : cls + String(trainNo),
            direction: "--", speed: String(speed), km: "-",
            trainClass: cls, locoType: locoType, locoNo: Int(locoNo),
            station: station >= 0x20 && station < 0x7F ? String(UnicodeScalar(station)) : "",
            section: section >= 0x20 && section < 0x7F ? String(UnicodeScalar(section)) : "",
            rawFrame: raw.frame
        )
    }

    /// Dedup key: LBJ = addr+func+bcd; TDCS = the 45-byte frame.
    var dedupKey: String {
        switch kind {
        case .lbj: return "lbj-\(address)-\(funcBits)-\(bcd)"
        case .tdcs: return "tdcs-\(rawFrame.map { String(format: "%02X", $0) }.joined())"
        }
    }
}
