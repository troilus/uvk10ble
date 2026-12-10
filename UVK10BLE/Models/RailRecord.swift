import Foundation
import CoreFoundation

/// A decoded railway page received from the UV-K10 Pro LBJ firmware.
///
/// The radio hands over raw pages only (LBJ address/func/BCD text or a TDCS
/// 45-byte frame).  Field parsing is ported from the railtnc web page; a short
/// POCSAG page and its detail page are assembled into one record by
/// `RadioStore.upsertRailRecord()` following the K1 `lbj_dual.c` merge rules.
struct RailRecord: Identifiable, Codable, Hashable {
    let id: String
    let kind: Kind
    var time: Date
    var rssi: Int

    enum Kind: String, Codable { case lbj, tdcs }

    // Common
    var trainNo: String = "--"
    var direction: String = "--"       // 上行 / 下行 / --
    var speed: String = "-"
    var km: String = "-"
    var routeName: String = ""
    var model: String = "--"

    // Merge keys and short/detail halves
    var trainKey: String = ""          // LBJ 6 digits, TDCS number as string
    var trainPrefix: String = ""       // LBJ decoded prefix, TDCS class letters
    var trainNumber: Int = 0
    var hasShort: Bool = false
    var hasDetail: Bool = false
    var registration: String = ""      // 8-digit model + loco number
    var lastShortTime: Date? = nil
    var lastDetailTime: Date? = nil
    var rawPages: [String] = []
    var hits: Int = 1
    /// 0 = report-grade, 1 = low quality (many '?'), 2 = raw-only page.
    /// Computed by the app from the raw BCD; the firmware does not send it.
    var quality: UInt8 = 0

    // LBJ detail (from the 50-char detail block)
    var address: UInt32 = 0
    var funcBits: UInt8 = 0
    var bcd: String = ""
    var latitude: Double? = nil
    var longitude: Double? = nil

    // TDCS (all 18 fields of the A-class frame)
    var trainClass: String = ""
    var locoType: String = ""
    var locoNo: Int = 0
    var station: Int = 0
    var stationExt: Int = 0
    var section: Int = 0
    var routeCode: Int = 0
    var driverExt: Int = 0
    var kmValid: Bool = false
    var kmNeg: Bool = false
    var kmInc: Bool = false
    var kmAbs: Int = 0
    var rawFrame: Data = Data()
    var sig: String = "--"
    var sigType: String = "--"
    var crew: String = "--"
    var weight: Int = 0
    var length10: Int = 0
    var cars: Int = 0
    var driver: String = "--"
    var kmPost: String = "----"
    var testFrame: Bool = false

    // MARK: - LBJ BCD alphabet (same as the decoder's 4-bit cells)
    private static let nib: [Character: UInt8] = [
        "0": 0, "1": 1, "2": 2, "3": 3, "4": 4, "5": 5, "6": 6, "7": 7,
        "8": 8, "9": 9, "*": 10, "U": 11, " ": 12, "-": 13, ")": 14, "(": 15,
    ]

    private static let detNib = 50
    private static let detMerged = 65
    private static let detMin = 15

    private static let sigNames = ["始发车", "编组站", "出站", "进站", "通过", "预告", "容许"]
    private static let crewNames = ["本务 货", "本务 客", "补机 货", "补机 客"]

    /// Direction from the address function bits: 3 = 上行, 1 = 下行.
    private static func direction(_ funcBits: UInt8) -> String {
        funcBits == 3 ? "上行" : (funcBits == 1 ? "下行" : "--")
    }

    private static func isLbj(_ addr: UInt32) -> Bool {
        (addr &- 1233999) <= 3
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
        // The route field carries GB2312 double-byte characters; UTF-8 can
        // never decode those bytes (the old fallback produced U+FFFD and the
        // 线路 row looked empty).  GB18030 is a superset of GB2312 and also
        // decodes the plain-ASCII pinyin-initial pages.
        let gb18030 = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(
            CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        return String(bytes: bytes, encoding: gb18030)?
            .trimmingCharacters(in: .whitespaces) ??
            String(bytes: bytes, encoding: .utf8)?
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

    // MARK: - Derived display values

    var trainType: String {
        switch kind {
        case .lbj:
            return RailTrainType.trainType(trainPrefix.isEmpty ? trainNo : trainPrefix, trainNumber)
        case .tdcs:
            return RailTrainType.trainType(trainClass.isEmpty ? trainNo : trainClass, trainNumber)
        }
    }

    /// Raw BCD blocks for the card footer.  A merged 65-char page is split
    /// into its short half (first 15) and detail half (last 50); separately
    /// received short/detail pages stay as two complete blocks.
    var rawBlocks: [String] {
        if rawPages.count >= 2 { return rawPages }
        if let page = rawPages.first, page.count >= 65 {
            let c = Array(page)
            return [String(c[0..<15]), String(c[(c.count - 50)...])]
        }
        return rawPages
    }

    /// TNC-style 车次 field: 7-digit zero padding (0000846).
    var paddedTrainNumber: String { String(format: "%07d", trainNumber) }

    /// D + 0000846 -> D846 (leading zeroes dropped), per the TNC page header.
    var displayTrain: String {
        switch kind {
        case .lbj:
            guard !trainKey.isEmpty else { return trainNo }
            return RailTrainType.displayTrain(prefix: trainPrefix, digits: trainKey)
        case .tdcs:
            return RailTrainType.displayTrain(prefix: trainClass, digits: String(trainNumber))
        }
    }

    /// Stable key for upsert merging: 8-digit registration first, then the
    /// 6-digit train number, then a time-only fallback while either half is
    /// still unknown (the K1 `history_merge()` priority).
    var mergeKey: String {
        switch kind {
        case .lbj:
            if !registration.isEmpty { return "lbj-reg-\(registration)" }
            if !trainKey.isEmpty { return "lbj-trn-\(trainKey)" }
            return "lbj-tmp-\(id)"
        case .tdcs:
            return "tdcs-\(trainClass)-\(trainNumber)"
        }
    }

    private mutating func rebuildTrainNo() {
        switch kind {
        case .lbj:
            trainNo = trainKey.isEmpty ? "--" :
                RailTrainType.displayTrain(prefix: trainPrefix, digits: trainKey)
        case .tdcs:
            trainNo = RailTrainType.displayTrain(prefix: trainClass, digits: String(trainNumber))
        }
    }

    /// Fold a newer page into this record.  The short block and detail block
    /// own disjoint fields, so each side only writes what it actually carries.
    mutating func merge(with other: RailRecord) {
        guard other.kind == kind else { return }
        if other.time > time { time = other.time }
        rssi = other.rssi
        hits += other.hits
        quality = max(quality, other.quality)
        for page in other.rawPages where !rawPages.contains(page) { rawPages.append(page) }
        if rawPages.count > 20 { rawPages = Array(rawPages.suffix(20)) }

        switch kind {
        case .lbj:
            if other.hasShort {
                let wasShort = hasShort
                hasShort = true
                if let t = other.lastShortTime { lastShortTime = t }
                if !other.trainKey.isEmpty {
                    // A registration-matched detail absorbs a short-only entry.
                    if !wasShort || trainKey.isEmpty { trainKey = other.trainKey }
                    trainNumber = Int(trainKey) ?? 0
                }
                if other.direction != "--" { direction = other.direction }
                if other.speed != "-" { speed = other.speed }
                if other.km != "-" { km = other.km }
                if other.funcBits != 0 { funcBits = other.funcBits }
                if other.address != 0 { address = other.address }
            }
            if other.hasDetail {
                hasDetail = true
                if let t = other.lastDetailTime { lastDetailTime = t }
                if !other.trainPrefix.isEmpty { trainPrefix = other.trainPrefix }
                if !other.registration.isEmpty { registration = other.registration }
                if other.model != "--" { model = other.model }
                if !other.routeName.isEmpty { routeName = other.routeName }
                if other.latitude != nil { latitude = other.latitude }
                if other.longitude != nil { longitude = other.longitude }
                if other.address != 0 { address = other.address }
            }
            rebuildTrainNo()

        case .tdcs:
            // Newest validated frame wins; all fields come together.
            if other.time >= time {
                speed = other.speed
                direction = other.direction
                trainKey = other.trainKey
                trainNumber = other.trainNumber
                trainClass = other.trainClass
                locoType = other.locoType
                locoNo = other.locoNo
                station = other.station
                stationExt = other.stationExt
                section = other.section
                routeCode = other.routeCode
                driverExt = other.driverExt
                kmValid = other.kmValid
                kmNeg = other.kmNeg
                kmInc = other.kmInc
                kmAbs = other.kmAbs
                rawFrame = other.rawFrame
                sig = other.sig
                sigType = other.sigType
                crew = other.crew
                weight = other.weight
                length10 = other.length10
                cars = other.cars
                driver = other.driver
                kmPost = other.kmPost
                testFrame = other.testFrame
                rebuildTrainNo()
            }
        }
    }

    // MARK: - Constructors

    static func lbj(_ raw: K10Protocol.RailRawRecord, rssi: Int, now: Date = Date()) -> RailRecord {
        let chars = Array(raw.bcd)
        let len = chars.count
        let addr = raw.addr
        let known = isLbj(addr)
        let merged = known && len >= detMerged
        let detailPage = known && addr >= 1234001 && len >= detMin
        let shortPage = known && addr <= 1234000 && len >= detMin
        let hasDetail = merged || detailPage
        let hasShort = merged || shortPage

        // 65-char merged report: first 15 = short half, last 50 = detail half.
        let shortCells: [Character] = merged ? Array(chars[0..<15]) : (hasShort ? chars : [])
        let detailCells: [Character] = merged ? Array(chars[(len - detNib)...]) : (hasDetail ? chars : [])
        let pref = hasDetail && detailCells.count >= 4 ? decodePref(detailCells) : ""

        var r = RailRecord(
            id: "lbj-\(addr)-\(raw.functionBits)-\(raw.bcd)-\(Int(now.timeIntervalSince1970))",
            kind: .lbj, time: now, rssi: rssi,
            trainNo: "--", direction: direction(raw.functionBits), speed: "-", km: "-",
            address: addr, funcBits: raw.functionBits, bcd: raw.bcd
        )
        r.hasShort = hasShort
        r.hasDetail = hasDetail
        r.lastShortTime = hasShort ? now : nil
        r.lastDetailTime = hasDetail ? now : nil
        r.rawPages = [raw.bcd]

        // App-side mirror of the firmware's report gate: a page with more
        // than half its cells lost is low quality; a page that is neither a
        // short nor a detail block is raw-only.  A short block whose train
        // number and speed survived is still treated as report-grade.
        let lost = chars.filter { $0 == "?" }.count
        let lowQuality = 2 * lost > chars.count && !(
            chars.count >= 15 && hasShort &&
            chars.prefix(9).filter { $0 == "?" }.count <= 2)
        r.quality = (!hasShort && !hasDetail) ? 2 : (lowQuality ? 1 : 0)

        if hasDetail {
            let d = detailCells
            r.trainPrefix = pref
            if d.count >= 30 { r.routeName = decodeRoute(d) }
            // Longitude is 3+2+1 = 6 digits and latitude 2+2+1 = 5 digits,
            // but dmsToDeg() counts field separators too; hand it the full
            // 9/8-char slices or both fixes silently fail to decode.
            if d.count >= 47 {
                r.longitude = dmsToDeg(Array(d[30..<39]), 3, hemi: "E")
                r.latitude = dmsToDeg(Array(d[39..<47]), 2, hemi: "N")
            }
            if d.count >= 12 && bcdpad(Array(d[4..<12]), 8) {
                r.registration = String(d[4..<12])
                r.model = models[digv(Array(d[4..<7]), 3)] ?? "--"
            }
        }

        if hasShort {
            let sb = shortCells
            let digits = String(sb.prefix(6).filter { $0 != " " && $0 != "?" })
            if !digits.isEmpty {
                r.trainKey = digits
                r.trainNumber = Int(digits) ?? 0
            }
            if sb.count >= 9 && bcdpad(Array(sb[6..<9]), 3) {
                r.speed = String(digv(Array(sb[6..<9]), 3))
            }
            if sb.count >= 15 && bcdpad(Array(sb[10..<15]), 5) {
                let k = Array(sb[10..<15])
                r.km = String(k[0..<4]) + "." + String(k[4])
            }
        }
        r.rebuildTrainNo()
        return r
    }

    static func tdcs(_ raw: K10Protocol.RailRawRecord, rssi: Int, now: Date = Date()) -> RailRecord? {
        let f = [UInt8](raw.frame)
        guard f.count >= 45, f[0] == 0x0C, f[1] == 43, f[10] == 32 else { return nil }
        let p = 11

        let cls = [f[p + 3], f[p + 4], f[p + 5], f[p + 6]]
            .map { $0 >= 0x20 && $0 < 0x7F ? String(UnicodeScalar($0)) : "" }.joined()
            .trimmingCharacters(in: .whitespaces)
        let number = Int(f[p + 7]) | (Int(f[p + 8]) << 8) | (Int(f[p + 9]) << 16)
        let speed = (Int(f[p + 17]) | (Int(f[p + 18]) << 8) | (Int(f[p + 19]) << 16)) & 0x3FF

        let sigIdx = Int(f[p] & 0x0F)
        let sigTypeIdx = Int(f[p + 1] & 0x07)
        let crewIdx = Int(f[p + 2] & 0x03)

        var r = RailRecord(
            id: "tdcs-\(number)-\(Int(now.timeIntervalSince1970))",
            kind: .tdcs, time: now, rssi: rssi,
            direction: "--", speed: String(speed), km: "-"
        )
        r.trainClass = cls
        r.trainNumber = number
        r.trainKey = String(number)
        let locoCode = Int(f[p + 10])
        r.locoType = "\(models[locoCode] ?? String(format: "%02X", locoCode)) (\(locoCode))"
        r.locoNo = Int(f[p + 12]) | (Int(f[p + 13]) << 8)
        r.weight = Int(f[p + 20]) | (Int(f[p + 21]) << 8)
        r.length10 = Int(f[p + 22]) | (Int(f[p + 23]) << 8)
        r.cars = Int(f[p + 24])
        r.sig = sigIdx < sigNames.count ? sigNames[sigIdx] : "未知"
        r.sigType = (sigTypeIdx >= 2 && sigTypeIdx < sigNames.count) ? sigNames[sigTypeIdx] : "未知"
        r.crew = crewIdx < crewNames.count ? crewNames[crewIdx] : "--"
        r.station = Int(f[p + 25])
        r.stationExt = Int(f[p + 26])
        r.section = Int(f[p + 27])
        r.routeCode = Int(f[p + 28])
        r.driver = String(Int(f[p + 29]) | (Int(f[p + 30]) << 8))
        r.driverExt = Int(f[p + 31])
        r.testFrame = f[7] == 0xFF && f[8] == 0xFF && f[9] == 0xFF

        // Same format as the TNC page's fmtKm(): -K123+045^ / K123+045v.
        r.kmValid = !(f[p + 14] == 0xFF && f[p + 15] == 0xFF && f[p + 16] == 0xFF)
        r.kmNeg = (f[p + 16] & 0x80) != 0
        r.kmInc = (f[p + 16] & 0x40) != 0
        r.kmAbs = Int(f[p + 14]) | (Int(f[p + 15]) << 8) | ((Int(f[p + 16]) & 0x3F) << 16)
        if r.kmValid {
            let km = r.kmAbs / 1000
            let rem = r.kmAbs % 1000
            r.kmPost = (r.kmNeg ? "-" : "") + "K\(km)+\(String(format: "%03d", rem))\(r.kmInc ? "^" : "v")"
        } else {
            r.kmPost = "----"
        }
        r.rawFrame = raw.frame
        r.rebuildTrainNo()
        return r
    }

    private static func ascii(_ b: UInt8) -> String {
        b >= 0x20 && b < 0x7F ? String(UnicodeScalar(b)) : ""
    }
}
