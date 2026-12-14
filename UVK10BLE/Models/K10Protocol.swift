import Foundation

/// UV-K10 Pro 原厂固件（v8.02.16）BLE / 串口协议帧编解码
/// 服务 0xFF12：写特征 FFF2，通知特征 FFF3（禁止触碰 PhyPlus OTA 服务 5833FF01-...）
enum K10Protocol {
    // MARK: - BLE UUIDs
    static let serviceUUID = "FF12"
    static let writeCharUUID = "FFF2"
    static let notifyCharUUID = "FFF3"
    static let forbiddenOtaServicePrefix = "5833FF01"

    // MARK: - Stock Command IDs
    static let cmdHandshake: UInt16     = 0x02BC  // -> 0x02BD (session, UTC, optional phone pos)
    static let repHandshake: UInt16     = 0x02BD
    static let cmdReadFlash: UInt16     = 0x02C3  // -> 0x02C4 (addr u32, size u16, pad u16, session u32)
    static let repReadFlash: UInt16     = 0x02C4
    static let cmdWriteFlash: UInt16    = 0x02C5  // -> 0x02C6 (addr u32, size u16, flag u16, session u32, data)
    static let repWriteFlash: UInt16    = 0x02C6
    static let cmdReadRSSI: UInt16      = 0x02CF  // -> 0x02D0 (rssi u16, noise u8, glitch u8)
    static let repReadRSSI: UInt16      = 0x02D0
    static let cmdReadBattery: UInt16   = 0x02D1  // -> 0x02D2 (rawADC u16, pad u16)
    static let repReadBattery: UInt16   = 0x02D2
    static let cmdSendAprs: UInt16      = 0x02DD  // -> 0x02DE (len u16, pad u16, ax25[len])
    static let repSendAprs: UInt16      = 0x02DE
    static let indAprsRx: UInt16        = 0x02E1  // unsolicited radio -> phone (len u16, pad u16, ax25[128])
    static let cmdReboot: UInt16        = 0x05DD  // reboot radio

    // MARK: - Railway LBJ/TDCS (UV-K10 Pro LBJ firmware)
    static let cmdRailPoll: UInt16      = 0x0740  // -> 0x0741 (decoded-page ring)
    static let repRailPoll: UInt16      = 0x0741
    static let indRailPush: UInt16      = 0x0744  // unsolicited push of one decoded page

    /// One decoded page from a 0x0741/0x0744 record block.  The radio only
    /// hands over raw pages; the field parsing lives in RailRecord.swift.
    struct RailRawRecord {
        let type: UInt8        // 1 = LBJ, 2 = TDCS
        let addr: UInt32       // LBJ address (0 for TDCS)
        let functionBits: UInt8 // LBJ function bits
        let bcd: String        // LBJ raw BCD characters
        let frame: Data        // TDCS raw 45-byte frame
    }

    /// Parse a 0x0741/0x0744 body: [Len][Drops][Mode][Rssi][records...].
    /// Each record is [type][payload len][payload].
    static func parseRailBody(_ body: Data) -> (len: Int, drops: Int, mode: Int, rssi: Int, records: [RailRawRecord]) {
        guard body.count >= 4 else { return (0, 0, 2, 0, []) }
        let len = Int(body[body.startIndex])
        let drops = Int(body[body.startIndex + 1])
        let mode = Int(body[body.startIndex + 2])
        let rssi = Int(Int8(bitPattern: body[body.startIndex + 3]))
        var records: [RailRawRecord] = []
        var i = body.startIndex + 4
        let end = Swift.min(body.endIndex, body.startIndex + 4 + len)
        while i + 2 <= end {
            let type = body[i]
            let plen = Int(body[i + 1])
            guard i + 2 + plen <= end else { break }
            let payload = body.subdata(in: (i + 2)..<(i + 2 + plen))
            if type == 1 && plen >= 5 {
                let addr = payload.readUInt32LE(at: 0)
                let fun = payload[payload.startIndex + 4]
                var bcd = ""
                if payload.count > 5 {
                    for k in 5..<payload.count {
                        bcd.append(Character(UnicodeScalar(payload[payload.startIndex + k])))
                    }
                }
                records.append(RailRawRecord(type: 1, addr: addr, functionBits: fun, bcd: bcd, frame: Data()))
            } else if type == 2 && plen >= 45 {
                records.append(RailRawRecord(type: 2, addr: 0, functionBits: 0, bcd: "", frame: Data(payload.prefix(45))))
            }
            i += 2 + plen
        }
        return (len, drops, mode, rssi, records)
    }

    static func makeRailPoll() -> Data {
        packFrame(cmd: cmdRailPoll)
    }

    static let defaultSessionId: UInt32 = 0x4B313050 // "K10P"
    static let maxFlashAddr: UInt32     = 0x1FF000
    static let maxFlashChunk: Int       = 128

    // MARK: - CRC-16/0x8408 (reflected, init 0xFFFF, final inverted)
    static func crc16_8408(_ data: Data) -> UInt16 {
        var c: UInt16 = 0xFFFF
        for b in data {
            c ^= UInt16(b)
            for _ in 0..<8 {
                if (c & 1) != 0 {
                    c = (c >> 1) ^ 0x8408
                } else {
                    c >>= 1
                }
            }
        }
        return ~c
    }

    // MARK: - Frame Packing / Unpacking
    /// 打包原厂明文帧：AB CD | len(u16) | payload | crc16_8408(u16) | DC BA
    static func packFrame(cmd: UInt16, body: Data = Data()) -> Data {
        var payload = Data(capacity: 4 + body.count)
        payload.appendLE(cmd)
        payload.appendLE(UInt16(body.count))
        payload.append(body)

        let crc = crc16_8408(payload)
        var frame = Data(capacity: 8 + payload.count)
        frame.append(contentsOf: [0xAB, 0xCD])
        frame.appendLE(UInt16(payload.count))
        frame.append(payload)
        frame.appendLE(crc)
        frame.append(contentsOf: [0xDC, 0xBA])
        return frame
    }

    struct DecodedFrame {
        let cmd: UInt16
        let declaredLength: UInt16
        let body: Data
        let rawPayload: Data
    }

    /// 流式接收缓冲区（使用 [UInt8] 保证 startIndex 恒为 0，彻底杜绝 Data.removeFirst 切片越界闪退）
    final class StreamParser {
        private var buffer: [UInt8] = []

        func reset() { buffer.removeAll(keepingCapacity: true) }

        func append(_ chunk: Data) -> [DecodedFrame] {
            buffer.append(contentsOf: chunk)
            var frames: [DecodedFrame] = []

            while true {
                guard let start = findHeader(in: buffer) else {
                    if buffer.count > 1, let last = buffer.last {
                        buffer = [last]
                    }
                    break
                }
                if start > 0 {
                    buffer.removeFirst(start)
                }
                guard buffer.count >= 4 else { break }
                let payloadLen = Int(UInt16(buffer[2]) | (UInt16(buffer[3]) << 8))
                if payloadLen < 4 || payloadLen > 512 {
                    buffer.removeFirst(2)
                    continue
                }
                let totalLen = 8 + payloadLen
                guard buffer.count >= totalLen else { break }

                if buffer[totalLen - 2] != 0xDC || buffer[totalLen - 1] != 0xBA {
                    buffer.removeFirst(2)
                    continue
                }

                let payload = Data(buffer[4..<(4 + payloadLen)])
                buffer.removeFirst(totalLen)

                let cmd = payload.readUInt16LE(at: 0)
                let bodyLen = payload.readUInt16LE(at: 2)
                let bodyEnd = Swift.min(payload.count, 4 + Int(bodyLen))
                let body = payload.count > 4 && bodyEnd >= 4 ? Data(payload[4..<bodyEnd]) : Data()
                frames.append(DecodedFrame(cmd: cmd, declaredLength: bodyLen, body: body, rawPayload: payload))
            }
            return frames
        }

        private func findHeader(in data: [UInt8]) -> Int? {
            guard data.count >= 2 else { return nil }
            for i in 0..<(data.count - 1) {
                if data[i] == 0xAB && data[i + 1] == 0xCD {
                    return i
                }
            }
            return nil
        }
    }

    // MARK: - Command Builders

    /// 0x02BC 握手 + 同步电台 RTC（可选附带手机经纬度与海拔：ddmm.mmmm x 10000 + 海拔米）
    static func makeHandshake(session: UInt32 = defaultSessionId,
                              utc: UInt32 = UInt32(Date().timeIntervalSince1970),
                              latDeg: Double? = nil,
                              lonDeg: Double? = nil,
                              altitudeMeters: Double? = nil) -> Data {
        var body = Data()
        body.appendLE(session)
        body.appendLE(utc)
        if let lat = latDeg, let lon = lonDeg {
            let ns: UInt8 = lat >= 0 ? UInt8(ascii: "N") : UInt8(ascii: "S")
            let ew: UInt8 = lon >= 0 ? UInt8(ascii: "E") : UInt8(ascii: "W")
            let altU32 = UInt32(max(0, Int((altitudeMeters ?? 0).rounded())))
            body.append(contentsOf: [1, ns, ew, 0])
            body.appendLE(toStockDDMM(abs(lat)))
            body.appendLE(toStockDDMM(abs(lon)))
            body.appendLE(altU32)
        } else {
            body.append(Data(repeating: 0, count: 16))
        }
        return packFrame(cmd: cmdHandshake, body: body)
    }


    static func makeReadFlash(address: UInt32, size: UInt16, session: UInt32 = defaultSessionId) -> Data {
        var body = Data()
        body.appendLE(address)
        body.appendLE(size)
        body.appendLE(UInt16(0))
        body.appendLE(session)
        return packFrame(cmd: cmdReadFlash, body: body)
    }

    static func makeWriteFlash(address: UInt32, data: Data, flag: UInt16 = 0, session: UInt32 = defaultSessionId) -> Data {
        var body = Data()
        body.appendLE(address)
        body.appendLE(UInt16(data.count))
        body.appendLE(flag)
        body.appendLE(session)
        body.append(data)
        return packFrame(cmd: cmdWriteFlash, body: body)
    }

    static func makeReadRSSI() -> Data {
        packFrame(cmd: cmdReadRSSI, body: Data(repeating: 0, count: 4))
    }

    static func makeReadBattery() -> Data {
        packFrame(cmd: cmdReadBattery, body: Data(repeating: 0, count: 4))
    }


    /// 0x02DD 发射原始 AX.25 帧（不含 FCS，最长 128 字节）
    static func makeSendAprs(ax25Frame: Data) -> Data {
        let trimmed = ax25Frame.prefix(128)
        var body = Data()
        body.appendLE(UInt16(trimmed.count))
        body.appendLE(UInt16(0))
        body.append(trimmed)
        return packFrame(cmd: cmdSendAprs, body: body)
    }

    static func makeReboot() -> Data {
        packFrame(cmd: cmdReboot)
    }

    // MARK: - K-head BLE adapter (K5V1 / K1 / K5V3)

    static let uartServiceUUID = "FF00"
    static let uartWriteCharUUID = "FF02"
    static let uartNotifyCharUUID = "FF01"
    /// BF_Writer's module UART baud register (u32 LE Hz).  Not a data path.
    static let uartConfigCharUUID = "AE10"

    /// UV-K1/K5 V3 VCP framing, as carried by a BF_Writer-style K-head BLE
    /// bridge.  The bridge is a transparent UART pipe, so these are the same
    /// bytes the radio's K-head port sees (UvVcpProtocol.kt on Android).
    enum K1Vcp {
        static let cmdDevInfo: UInt16 = 0x0514
        static let repDevInfo: UInt16 = 0x0515
        static let cmdMonitor: UInt16 = 0x0740
        static let repMonitor: UInt16 = 0x0741

        private static let obfuscation: [UInt8] = [
            0x16, 0x6C, 0x14, 0xE6, 0x2E, 0x91, 0x0D, 0x40,
            0x21, 0x35, 0xD5, 0x40, 0x13, 0x03, 0xE9, 0x80
        ]

        /// CRC-16/0x1021, init 0 (the K1 firmware's CRC_Calculate()).
        static func crc16(_ data: Data) -> UInt16 {
            var crc: UInt16 = 0
            for b in data {
                crc ^= UInt16(b) << 8
                for _ in 0..<8 {
                    crc = (crc & 0x8000) != 0
                        ? ((crc << 1) ^ 0x1021)
                        : (crc << 1)
                }
            }
            return crc
        }

        static func pack(cmd: UInt16, body: Data = Data()) -> Data {
            let payloadLen = 4 + body.count
            let msgLen = payloadLen + (payloadLen & 1)
            var out = Data(capacity: 8 + msgLen)
            out.append(contentsOf: [0xAB, 0xCD])
            out.appendLE(UInt16(msgLen))
            out.appendLE(cmd)
            out.appendLE(UInt16(body.count))
            out.append(body)
            if msgLen > payloadLen { out.append(0) }
            out.appendLE(crc16(out.subdata(in: 4..<(4 + msgLen))))
            out.append(contentsOf: [0xDC, 0xBA])
            for i in 0..<(msgLen + 2) {
                out[4 + i] = out[4 + i] ^ obfuscation[i % 16]
            }
            return out
        }

        static func makeDevInfo(now: UInt32 = UInt32(Date().timeIntervalSince1970)) -> Data {
            var body = Data()
            body.appendLE(now)
            return pack(cmd: cmdDevInfo, body: body)
        }

        static func makeMonitorPoll() -> Data {
            pack(cmd: cmdMonitor)
        }

        /// First 16 bytes of a 0x0515 body, printable only.
        static func versionOf(_ body: Data) -> String {
            var text = ""
            for i in 0..<Swift.min(16, body.count) {
                let c = body[body.startIndex + i]
                if c == 0 { break }
                if c >= 0x20 && c <= 0x7E {
                    text.append(Character(UnicodeScalar(c)))
                }
            }
            return text.trimmingCharacters(in: .whitespacesAndNewlines)
        }

        /// Streaming reply parser.  Replies keep 0xFFFF in the CRC slot, so
        /// the footer validates them (same as UvVcpProtocol.kt).
        final class StreamParser {
            private var buffer: [UInt8] = []

            func reset() { buffer.removeAll(keepingCapacity: true) }

            func append(_ chunk: Data) -> [K10Protocol.DecodedFrame] {
                buffer.append(contentsOf: chunk)
                var frames: [K10Protocol.DecodedFrame] = []
                while true {
                    guard let start = findHeader() else {
                        if let last = buffer.last, last == 0xAB {
                            buffer = [last]
                        } else {
                            buffer.removeAll(keepingCapacity: true)
                        }
                        break
                    }
                    if start > 0 { buffer.removeFirst(start) }
                    guard buffer.count >= 4 else { break }
                    let msgLen = Int(UInt16(buffer[2]) | (UInt16(buffer[3]) << 8))
                    if msgLen < 4 || msgLen > 512 {
                        buffer.removeFirst(2)
                        continue
                    }
                    let total = 8 + msgLen
                    guard buffer.count >= total else { break }
                    if buffer[total - 2] != 0xDC || buffer[total - 1] != 0xBA {
                        buffer.removeFirst(2)
                        continue
                    }
                    var payload = [UInt8](buffer[4..<(4 + msgLen)])
                    for i in 0..<payload.count {
                        payload[i] ^= obfuscation[i % 16]
                    }
                    let cmd = UInt16(payload[0]) | (UInt16(payload[1]) << 8)
                    let bodyLen = Int(UInt16(payload[2]) | (UInt16(payload[3]) << 8))
                    let available = Swift.max(0, payload.count - 4)
                    let body = Data(payload[4..<(4 + Swift.min(bodyLen, available))])
                    frames.append(K10Protocol.DecodedFrame(
                        cmd: cmd,
                        declaredLength: UInt16(bodyLen),
                        body: body,
                        rawPayload: Data(payload)))
                    buffer.removeFirst(total)
                }
                return frames
            }

            private func findHeader() -> Int? {
                guard buffer.count >= 2 else { return nil }
                for i in 0..<(buffer.count - 1) {
                    if buffer[i] == 0xAB && buffer[i + 1] == 0xCD {
                        return i
                    }
                }
                return nil
            }
        }
    }

    // MARK: - Helpers
    private static func toStockDDMM(_ absDeg: Double) -> UInt32 {
        let d = floor(absDeg)
        let m = (absDeg - d) * 60.0
        let val = d * 1_000_000.0 + m * 10_000.0
        return UInt32(max(0, val.rounded()))
    }
}

// MARK: - Little-Endian Data Helpers (slice-safe using startIndex)
extension Data {
    mutating func appendLE(_ value: UInt16) {
        var v = value.littleEndian
        Swift.withUnsafeBytes(of: &v) { append(contentsOf: $0) }
    }

    mutating func appendLE(_ value: UInt32) {
        var v = value.littleEndian
        Swift.withUnsafeBytes(of: &v) { append(contentsOf: $0) }
    }

    mutating func appendLE(_ value: Int32) {
        var v = value.littleEndian
        Swift.withUnsafeBytes(of: &v) { append(contentsOf: $0) }
    }

    func readUInt16LE(at offset: Int) -> UInt16 {
        guard offset >= 0, offset + 2 <= count else { return 0 }
        let base = startIndex + offset
        return UInt16(self[base]) | (UInt16(self[base + 1]) << 8)
    }

    func readUInt32LE(at offset: Int) -> UInt32 {
        guard offset >= 0, offset + 4 <= count else { return 0 }
        let base = startIndex + offset
        return UInt32(self[base])
            | (UInt32(self[base + 1]) << 8)
            | (UInt32(self[base + 2]) << 16)
            | (UInt32(self[base + 3]) << 24)
    }

    func readInt32LE(at offset: Int) -> Int32 {
        Int32(bitPattern: readUInt32LE(at: offset))
    }

    func readCString(at offset: Int, maxLength: Int) -> String {
        guard offset >= 0, offset < count else { return "" }
        let base = startIndex + offset
        let limit = startIndex + Swift.min(count, offset + maxLength)
        let slice = self[base..<limit]
        var bytes: [UInt8] = []
        for b in slice {
            if b == 0 || b == 0xFF { break }
            bytes.append(b)
        }
        return String(bytes: bytes, encoding: .utf8)
            ?? String(bytes: bytes, encoding: .ascii)
            ?? ""
    }
}
