import Foundation
import CoreBluetooth

enum K10BleError: LocalizedError {
    case bluetoothUnavailable
    case notConnected
    case missingCharacteristics
    case timeout(cmd: UInt16)
    case protectedRegion(UInt32)
    case radioRejected(String)

    var errorDescription: String? {
        switch self {
        case .bluetoothUnavailable: return L10n.tr("蓝牙未开启或未授权")
        case .notConnected: return L10n.tr("未连接 UV-K10 Pro")
        case .missingCharacteristics: return L10n.tr("未找到 0xFF12 (FFF2/FFF3) 或 0xFF00 (FF02/FF01) 透传特征")
        case .timeout(let cmd): return L10n.fmt("等待电台应答 0x%04X 超时", cmd)
        case .protectedRegion(let addr): return L10n.fmt("地址 0x%06X 属于保护区，禁止写入", addr)
        case .radioRejected(let msg): return L10n.fmt("电台拒绝操作：%@", msg)
        }
    }

    var logDescription: String {
        switch self {
        case .bluetoothUnavailable: return "Bluetooth unavailable or unauthorized"
        case .notConnected: return "Not connected to UV-K10 Pro"
        case .missingCharacteristics: return "Missing 0xFF12 (FFF2/FFF3) or 0xFF00 (FF02/FF01) characteristics"
        case .timeout(let cmd): return String(format: "Timed out waiting for reply 0x%04X", cmd)
        case .protectedRegion(let addr): return String(format: "Write blocked for protected address 0x%06X", addr)
        case .radioRejected(let msg): return "Radio rejected: \(msg)"
        }
    }
}

struct DiscoveredK10Device: Identifiable, Equatable {
    let id: UUID
    let name: String
    let rssi: Int
    let lastSeen: Date
}

/// Which GATT dialect the active link speaks.  K10 Pro uses FF12; a K-head
/// BLE bridge (BF_Writer etc.) uses FF00/FF02/FF01 and the K1 VCP dialect.
enum BleDialect: Equatable {
    case unknown
    case k10Pro
    case k1Adapter

    var label: String {
        switch self {
        case .unknown: return "—"
        case .k10Pro: return "K10 Pro · 0xFF12"
        case .k1Adapter: return "K 头适配器 · 0xFF02/0xFF01"
        }
    }
}

enum K10FirmwareProfile: String, CaseIterable, Identifiable {
    case stock = "原厂固件 (v8.02.x)"
    case ported = "移植固件 (F4HWN · 即将支持)"

    var id: String { rawValue }
    var isSupportedNow: Bool { self == .stock }
}

@MainActor
final class K10BleManager: NSObject, ObservableObject {
    enum ConnectionState: Equatable {
        case idle
        case scanning
        case connecting(String)
        case connected(String)
        case error(String)

        var isConnected: Bool {
            if case .connected = self { return true }
            return false
        }

        var displayText: String {
            switch self {
            case .idle: return L10n.tr("未连接")
            case .scanning: return L10n.tr("正在扫描…")
            case .connecting(let n): return L10n.fmt("正在连接 %@…", n)
            case .connected(let n): return L10n.fmt("已连接 · %@", n)
            case .error(let m): return L10n.fmt("错误：%@", m)
            }
        }
    }

    private enum DefaultsKey {
        static let lastUUID = "k10_last_ble_uuid"
        static let lastName = "k10_last_ble_name"
        static let autoReconnect = "k10_auto_reconnect"
    }

    @Published var state: ConnectionState = .idle
    @Published var bluetoothState: CBManagerState = .unknown
    @Published var discoveredDevices: [DiscoveredK10Device] = []
    @Published var firmwareVersion: String = ""
    @Published var mtuSize: Int = 20
    @Published private(set) var dialect: BleDialect = .unknown
    private let k1Parser = K10Protocol.K1Vcp.StreamParser()
    @Published var autoReconnect: Bool {
        didSet { UserDefaults.standard.set(autoReconnect, forKey: DefaultsKey.autoReconnect) }
    }
    @Published var firmwareProfile: K10FirmwareProfile = .stock
    @Published var showAllBleDevices: Bool = false
    @Published var rxByteCount: Int = 0
    @Published var txByteCount: Int = 0
    @Published var lastDeviceName: String
    @Published var lastDeviceUUIDString: String
    @Published var recentLogs: [String] = []

    var onAprsFrameReceived: ((Data) -> Void)?
    var onRailFrameReceived: ((K10Protocol.DecodedFrame) -> Void)?
    var onLog: ((String) -> Void)?

    private var central: CBCentralManager!
    private var peripherals: [UUID: CBPeripheral] = [:]
    private var activePeripheral: CBPeripheral?
    private var writeChar: CBCharacteristic?
    private var notifyChar: CBCharacteristic?
    private var configChar: CBCharacteristic?
    private var sessionId: UInt32 = K10Protocol.defaultSessionId

    private let parser = K10Protocol.StreamParser()
    private var pendingWaiter: (id: UUID, expectedCmd: UInt16, continuation: CheckedContinuation<K10Protocol.DecodedFrame, Error>)?
    private var pendingTimeoutTask: Task<Void, Never>?
    private var connectTimeoutTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var userInitiatedDisconnect = false
    private var isAutoScanningForSaved = false
    private var commandLock = false
    private var lockWaiters: [CheckedContinuation<Void, Never>] = []

    override init() {
        let ud = UserDefaults.standard
        if ud.object(forKey: DefaultsKey.autoReconnect) == nil {
            ud.set(true, forKey: DefaultsKey.autoReconnect)
        }
        self.autoReconnect = ud.bool(forKey: DefaultsKey.autoReconnect)
        self.lastDeviceName = ud.string(forKey: DefaultsKey.lastName) ?? ""
        self.lastDeviceUUIDString = ud.string(forKey: DefaultsKey.lastUUID) ?? ""
        super.init()
        central = CBCentralManager(delegate: self, queue: .main)
    }

    var hasSavedDevice: Bool {
        !lastDeviceUUIDString.isEmpty
    }

    var isK1Adapter: Bool { dialect == .k1Adapter }

    private func log(_ message: String) {
        let df = DateFormatter()
        df.dateFormat = "HH:mm:ss"
        let line = "[\(df.string(from: Date()))] \(message)"
        recentLogs.append(line)
        if recentLogs.count > 12 {
            recentLogs.removeFirst(recentLogs.count - 12)
        }
        onLog?(message)
    }

    private func saveLastDevice(uuid: UUID, name: String) {
        lastDeviceUUIDString = uuid.uuidString
        lastDeviceName = name
        UserDefaults.standard.set(uuid.uuidString, forKey: DefaultsKey.lastUUID)
        UserDefaults.standard.set(name, forKey: DefaultsKey.lastName)
    }

    func forgetSavedDevice() {
        lastDeviceUUIDString = ""
        lastDeviceName = ""
        UserDefaults.standard.removeObject(forKey: DefaultsKey.lastUUID)
        UserDefaults.standard.removeObject(forKey: DefaultsKey.lastName)
        log("Cleared saved BLE device")
    }

    // MARK: - Scan / Connect / Auto-Reconnect / Disconnect

    func startScan() {
        guard central.state == .poweredOn else {
            state = .error(L10n.tr("请先开启系统蓝牙"))
            log("Bluetooth unavailable (state=\(central.state.rawValue))")
            return
        }
        isAutoScanningForSaved = false
        reconnectTask?.cancel()
        discoveredDevices.removeAll()
        peripherals.removeAll()
        state = .scanning
        // 扫描全部周边，按名称过滤 K10/K8（部分原厂模块广播不带 0xFF12 UUID）
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        log("Scanning for UV-K10 Pro / K-head BLE adapter devices...")
    }

    func stopScan() {
        isAutoScanningForSaved = false
        if central.state == .poweredOn {
            central.stopScan()
        }
        if case .scanning = state { state = .idle }
    }

    func connect(deviceId: UUID) {
        guard let peripheral = peripherals[deviceId] else { return }
        let name = peripheral.name ?? discoveredDevices.first(where: { $0.id == deviceId })?.name ?? "UV-K10 Pro"
        connectPeripheral(peripheral, displayName: name)
    }

    /// 尝试自动重连上次记住的设备（优先通过系统已记住的 UUID 直连，失败后回退扫描）
    func attemptAutoReconnect(silent: Bool = false) {
        guard autoReconnect, !userInitiatedDisconnect else { return }
        guard central.state == .poweredOn else { return }
        guard activePeripheral == nil, !state.isConnected else { return }
        guard let uuid = UUID(uuidString: lastDeviceUUIDString) else { return }

        let known = central.retrievePeripherals(withIdentifiers: [uuid])
        if let p = known.first {
            let name = p.name ?? (lastDeviceName.isEmpty ? "UV-K10 Pro" : lastDeviceName)
            peripherals[p.identifier] = p
            if !silent { log("Auto-reconnecting to saved device: \(name)...") }
            connectPeripheral(p, displayName: name, timeoutSeconds: 10.0, fallbackScanOnTimeout: true)
            return
        }

        // 系统未缓存该外设，短暂后台扫描匹配 UUID 或名称
        startAutoScanForSavedDevice()
    }

    private func startAutoScanForSavedDevice() {
        guard central.state == .poweredOn, !lastDeviceUUIDString.isEmpty else { return }
        isAutoScanningForSaved = true
        state = .scanning
        log("Scanning to auto-reconnect \(lastDeviceName.isEmpty ? "UV-K10 Pro" : lastDeviceName)...")
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])

        reconnectTask?.cancel()
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 10_000_000_000)
            guard let self, !Task.isCancelled else { return }
            if self.isAutoScanningForSaved && !self.state.isConnected {
                self.stopScan()
                self.log("Auto-reconnect scan timed out; device not found")
            }
        }
    }

    private func connectPeripheral(_ peripheral: CBPeripheral, displayName: String, timeoutSeconds: Double = 12.0, fallbackScanOnTimeout: Bool = false) {
        userInitiatedDisconnect = false
        stopScan()
        connectTimeoutTask?.cancel()
        reconnectTask?.cancel()
        dialect = .unknown
        parser.reset()
        k1Parser.reset()

        if let old = activePeripheral, old.identifier != peripheral.identifier {
            central.cancelPeripheralConnection(old)
            cleanupConnection()
        }

        activePeripheral = peripheral
        peripheral.delegate = self
        state = .connecting(displayName)
        log("Connecting to \(displayName)...")
        central.connect(peripheral, options: nil)

        connectTimeoutTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(timeoutSeconds * 1_000_000_000))
            guard let self, !Task.isCancelled else { return }
            if case .connecting(let n) = self.state {
                self.log("Connection to \(n) timed out (\(Int(timeoutSeconds))s)")
                if let p = self.activePeripheral {
                    self.central.cancelPeripheralConnection(p)
                }
                self.cleanupConnection()
                if fallbackScanOnTimeout && self.autoReconnect && !self.userInitiatedDisconnect {
                    self.startAutoScanForSavedDevice()
                } else {
                    self.state = .error(L10n.fmt("连接 %@ 超时，请确认电台蓝牙已开且未被其他手机占用", n))
                }
            }
        }
    }

    func disconnect() {
        userInitiatedDisconnect = true
        connectTimeoutTask?.cancel()
        connectTimeoutTask = nil
        reconnectTask?.cancel()
        reconnectTask = nil
        stopScan()
        if let p = activePeripheral {
            central.cancelPeripheralConnection(p)
        }
        cleanupConnection()
        state = .idle
        log("BLE disconnected by user")
    }

    private func cleanupConnection() {
        connectTimeoutTask?.cancel()
        connectTimeoutTask = nil
        pendingTimeoutTask?.cancel()
        pendingTimeoutTask = nil
        activePeripheral = nil
        writeChar = nil
        notifyChar = nil
        configChar = nil
        firmwareVersion = ""
        dialect = .unknown
        parser.reset()
        k1Parser.reset()
        if let w = pendingWaiter {
            pendingWaiter = nil
            w.continuation.resume(throwing: K10BleError.notConnected)
        }
    }

    // MARK: - Command Transport

    private func acquireLock() async {
        if !commandLock {
            commandLock = true
            return
        }
        await withCheckedContinuation { cont in
            lockWaiters.append(cont)
        }
    }

    private func releaseLock() {
        if !lockWaiters.isEmpty {
            let next = lockWaiters.removeFirst()
            next.resume()
        } else {
            commandLock = false
        }
    }

    private func preferredWriteType(for ch: CBCharacteristic) -> CBCharacteristicWriteType {
        // K 头桥的 FF02 是 write-without-response；K10 的 FFF2 要带应答写入。
        if dialect == .k1Adapter && ch.properties.contains(.writeWithoutResponse) {
            return .withoutResponse
        }
        if ch.properties.contains(.write) {
            return .withResponse
        }
        return .withoutResponse
    }

    private func writeRaw(_ data: Data) throws {
        guard let p = activePeripheral, let ch = writeChar else {
            throw K10BleError.notConnected
        }
        let writeType = preferredWriteType(for: ch)
        let maxChunk = max(20, p.maximumWriteValueLength(for: writeType))
        mtuSize = maxChunk
        var offset = 0
        while offset < data.count {
            let end = min(offset + maxChunk, data.count)
            p.writeValue(data.subdata(in: offset..<end), for: ch, type: writeType)
            offset = end
        }
        txByteCount += data.count
    }

    /// 无死锁单 Continuation + @MainActor 超时保护的指令收发
    func sendCommand(_ frame: Data, expectReply: UInt16, timeoutSeconds: Double = 3.0) async throws -> K10Protocol.DecodedFrame {
        guard state.isConnected, writeChar != nil else { throw K10BleError.notConnected }
        await acquireLock()
        defer { releaseLock() }

        let token = UUID()
        return try await withCheckedThrowingContinuation { (cont: CheckedContinuation<K10Protocol.DecodedFrame, Error>) in
            self.pendingWaiter = (token, expectReply, cont)
            self.pendingTimeoutTask?.cancel()
            self.pendingTimeoutTask = Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(timeoutSeconds * 1_000_000_000))
                guard let self, !Task.isCancelled else { return }
                if let w = self.pendingWaiter, w.id == token {
                    self.pendingWaiter = nil
                    self.log(String(format: "Reply 0x%04X timed out (%.1fs)", expectReply, timeoutSeconds))
                    w.continuation.resume(throwing: K10BleError.timeout(cmd: expectReply))
                }
            }

            do {
                try self.writeRaw(frame)
            } catch {
                self.pendingTimeoutTask?.cancel()
                self.pendingTimeoutTask = nil
                if let w = self.pendingWaiter, w.id == token {
                    self.pendingWaiter = nil
                    w.continuation.resume(throwing: error)
                }
            }
        }
    }

    // MARK: - High-Level Stock Commands

    /// BF_Writer ships with AE10 = 0; until the module UART is programmed to
    /// 38400 the bridge forwards nothing.  The vendor app writes it on every
    /// connection; the write is queued before the 0x0514 that follows.
    private func configureModuleBaud() async {
        guard let ch = configChar, let p = activePeripheral else { return }
        /* The register survives power-off; skip the write when already 38400. */
        if ch.properties.contains(.read),
           let v = try? await p.readValue(for: ch),
           v.count >= 4, v[0] == 0x00, v[1] == 0x96, v[2] == 0, v[3] == 0 {
            log("K-head bridge AE10 already 38400; skip write")
            return
        }
        let canWrite = ch.properties.contains(.write)
        let canWriteNr = ch.properties.contains(.writeWithoutResponse)
        guard canWrite || canWriteNr else {
            log("AE10 not writable; module baud left unchanged")
            return
        }
        let value = Data([0x00, 0x96, 0x00, 0x00]) // 38400 u32 LE
        let type: CBCharacteristicWriteType = canWrite ? .withResponse : .withoutResponse
        p.writeValue(value, for: ch, type: type)
        log("K-head bridge AE10 = 38400 (module UART)")
        try? await Task.sleep(nanoseconds: 150_000_000)
    }

    func handshake(latDeg: Double? = nil, lonDeg: Double? = nil, altitudeMeters: Double? = nil) async throws -> String {
        if dialect == .k1Adapter {
            /* K-head bridge: program the module UART first, then 0x0514 ->
             * 0x0515 (16-byte version).  It only carries the timestamp; the
             * K1 firmware has no phone GPS slot. */
            await configureModuleBaud()
            let rep = try await sendCommand(
                K10Protocol.K1Vcp.makeDevInfo(),
                expectReply: K10Protocol.K1Vcp.repDevInfo,
                timeoutSeconds: 3.5)
            let fw = K10Protocol.K1Vcp.versionOf(rep.body)
            firmwareVersion = fw.isEmpty ? "K1 / K5 V3" : fw
            log("K1 adapter handshake OK (0x0514->0x0515), FW: \(firmwareVersion)")
            return firmwareVersion
        }
        let frame = K10Protocol.makeHandshake(session: sessionId, latDeg: latDeg, lonDeg: lonDeg, altitudeMeters: altitudeMeters)
        let rep = try await sendCommand(frame, expectReply: K10Protocol.repHandshake, timeoutSeconds: 3.5)
        let fw = rep.body.readCString(at: 0, maxLength: 16)
        firmwareVersion = fw.isEmpty ? "K10 Stock" : fw
        if let lat = latDeg, let lon = lonDeg {
            let ns = lat >= 0 ? "N" : "S"
            let ew = lon >= 0 ? "E" : "W"
            let alt = Int((altitudeMeters ?? 0).rounded())
            log(String(format: "Handshake OK (0x02BC->0x02BD), FW: %@ · GPS %.5f%@ %.5f%@ %dm", firmwareVersion, abs(lat), ns, abs(lon), ew, alt))
        } else {
            log("Handshake OK (0x02BC->0x02BD), FW: \(firmwareVersion) · time only (no GPS fix yet)")
        }
        return firmwareVersion
    }


    func readRSSI() async throws -> (rssi: UInt16, noise: UInt8, glitch: UInt8) {
        var lastError: Error = K10BleError.timeout(cmd: K10Protocol.repReadRSSI)
        for attempt in 0..<2 {
            if attempt > 0 { try? await Task.sleep(nanoseconds: 80_000_000) }
            do {
                let rep = try await sendCommand(K10Protocol.makeReadRSSI(), expectReply: K10Protocol.repReadRSSI, timeoutSeconds: 3.5)
                let rssi = rep.body.readUInt16LE(at: 0)
                let noise = rep.body.count > 2 ? rep.body[2] : 0
                let glitch = rep.body.count > 3 ? rep.body[3] : 0
                return (rssi, noise, glitch)
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    func readBatteryRaw() async throws -> UInt16 {
        var lastError: Error = K10BleError.timeout(cmd: K10Protocol.repReadBattery)
        for attempt in 0..<2 {
            if attempt > 0 { try? await Task.sleep(nanoseconds: 80_000_000) }
            do {
                let rep = try await sendCommand(K10Protocol.makeReadBattery(), expectReply: K10Protocol.repReadBattery, timeoutSeconds: 3.5)
                return rep.body.readUInt16LE(at: 0)
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    /// Poll the decoded-page ring once.  On K10 this is a fallback for pages
    /// missed by the 0x0744 push; on a K-head bridge it is the only path.
    func pollRailRecords() async throws -> K10Protocol.DecodedFrame {
        if dialect == .k1Adapter {
            return try await sendCommand(
                K10Protocol.K1Vcp.makeMonitorPoll(),
                expectReply: K10Protocol.K1Vcp.repMonitor,
                timeoutSeconds: 0.8)
        }
        return try await sendCommand(K10Protocol.makeRailPoll(), expectReply: K10Protocol.repRailPoll, timeoutSeconds: 3.5)
    }


    func sendAprsFrame(_ ax25: Data) async throws {
        let frame = K10Protocol.makeSendAprs(ax25Frame: ax25)
        let rep = try await sendCommand(frame, expectReply: K10Protocol.repSendAprs, timeoutSeconds: 4.0)
        let status = rep.body.first ?? 0
        if status != 0 {
            throw K10BleError.radioRejected("TX busy or rejected (status=\(status))")
        }
        log("TX AX.25 frame (\(ax25.count) B)")
    }

    func rebootRadio() async throws {
        guard state.isConnected else { throw K10BleError.notConnected }
        try writeRaw(K10Protocol.makeReboot())
        log("Sent reboot command (0x05DD)")
    }

    func readFlash(address: UInt32, length: Int, progress: ((Double) -> Void)? = nil) async throws -> Data {
        var result = Data(capacity: length)
        var offset = 0
        while offset < length {
            let chunk = min(K10Protocol.maxFlashChunk, length - offset)
            let addr = address + UInt32(offset)
            let req = K10Protocol.makeReadFlash(address: addr, size: UInt16(chunk), session: sessionId)

            var block: Data?
            for _ in 0..<3 {
                if let rep = try? await sendCommand(req, expectReply: K10Protocol.repReadFlash, timeoutSeconds: 2.5),
                   rep.body.count >= 8 + chunk,
                   rep.body.readUInt32LE(at: 0) == addr {
                    block = rep.body.subdata(in: 8..<(8 + chunk))
                    break
                }
            }
            guard let okBlock = block else {
                throw K10BleError.timeout(cmd: K10Protocol.repReadFlash)
            }
            result.append(okBlock)
            offset += chunk
            progress?(Double(offset) / Double(length))
        }
        return result
    }

    func writeFlash(address: UInt32, data: Data, progress: ((Double) -> Void)? = nil) async throws {
        let end = address + UInt32(data.count)
        // 严格保护校准区 (0x020000)、Si4732 补丁 (0x0A0000) 与设备信息 (0x1FF000)
        if (address < 0x021000 && end > 0x020000) || (address < 0x0A6000 && end > 0x0A0000) || end > K10Protocol.maxFlashAddr {
            throw K10BleError.protectedRegion(address)
        }

        var offset = 0
        while offset < data.count {
            let chunk = min(K10Protocol.maxFlashChunk, data.count - offset)
            let addr = address + UInt32(offset)
            let slice = data.subdata(in: offset..<(offset + chunk))
            let req = K10Protocol.makeWriteFlash(address: addr, data: slice, session: sessionId)

            var ok = false
            for _ in 0..<3 {
                if let rep = try? await sendCommand(req, expectReply: K10Protocol.repWriteFlash, timeoutSeconds: 3.0),
                   rep.body.count >= 4,
                   rep.body.readUInt32LE(at: 0) == addr {
                    ok = true
                    break
                }
            }
            guard ok else {
                throw K10BleError.timeout(cmd: K10Protocol.repWriteFlash)
            }
            offset += chunk
            progress?(Double(offset) / Double(data.count))
        }
    }

    // MARK: - UUID Matching Helpers

    private func isTargetService(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        if s.hasPrefix(K10Protocol.forbiddenOtaServicePrefix) { return false }
        return s == K10Protocol.serviceUUID || s.hasPrefix("0000\(K10Protocol.serviceUUID)")
    }

    private func isWriteChar(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        return s == K10Protocol.writeCharUUID || s.hasPrefix("0000\(K10Protocol.writeCharUUID)")
    }

    private func isNotifyChar(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        return s == K10Protocol.notifyCharUUID || s.hasPrefix("0000\(K10Protocol.notifyCharUUID)")
    }

    private func isK1Service(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        return s == K10Protocol.uartServiceUUID || s.hasPrefix("0000\(K10Protocol.uartServiceUUID)")
    }

    private func isK1WriteChar(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        return s == K10Protocol.uartWriteCharUUID || s.hasPrefix("0000\(K10Protocol.uartWriteCharUUID)")
    }

    private func isK1NotifyChar(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        return s == K10Protocol.uartNotifyCharUUID || s.hasPrefix("0000\(K10Protocol.uartNotifyCharUUID)")
    }

    private func isK1ConfigChar(_ uuid: CBUUID) -> Bool {
        let s = uuid.uuidString.uppercased()
        return s == K10Protocol.uartConfigCharUUID || s.hasPrefix("0000\(K10Protocol.uartConfigCharUUID)")
    }
}

// MARK: - CoreBluetooth Delegates

extension K10BleManager: CBCentralManagerDelegate, CBPeripheralDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        Task { @MainActor in
            self.bluetoothState = central.state
            if central.state == .poweredOn {
                // 启动后或蓝牙重新开启时，自动重连上次记住的 UV-K10 Pro
                if self.autoReconnect && self.hasSavedDevice && !self.state.isConnected && self.activePeripheral == nil {
                    self.attemptAutoReconnect()
                }
            } else {
                self.cleanupConnection()
                if central.state == .poweredOff {
                    self.state = .error(L10n.tr("蓝牙已关闭"))
                }
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let name = peripheral.name ?? (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? ""
        let rssiVal = RSSI.intValue
        Task { @MainActor in
            let upper = name.uppercased()
            let isSavedUUID = (!self.lastDeviceUUIDString.isEmpty && peripheral.identifier.uuidString == self.lastDeviceUUIDString)
            let isSavedName = (!self.lastDeviceName.isEmpty && !name.isEmpty && name == self.lastDeviceName)
            let isK10 = upper.contains("K10") || upper.contains("K8_") || upper.contains("QUANSHENG") || isSavedUUID || isSavedName
            let isK1Adapter = upper.contains("BF_WRITER") || upper.contains("BF-WRITER") || upper.contains("WRITER")
            guard isK10 || isK1Adapter || (self.showAllBleDevices && !name.isEmpty) else { return }

            self.peripherals[peripheral.identifier] = peripheral
            let displayName = name.isEmpty ? peripheral.identifier.uuidString.prefix(8).description : name
            let item = DiscoveredK10Device(id: peripheral.identifier, name: displayName, rssi: rssiVal, lastSeen: Date())
            if let idx = self.discoveredDevices.firstIndex(where: { $0.id == item.id }) {
                self.discoveredDevices[idx] = item
            } else {
                self.discoveredDevices.append(item)
                self.discoveredDevices.sort { $0.rssi > $1.rssi }
            }

            // 如果处于自动重连扫描模式，搜到上次设备即立刻直连
            if self.isAutoScanningForSaved && (isSavedUUID || isSavedName) {
                self.isAutoScanningForSaved = false
                self.connectPeripheral(peripheral, displayName: displayName)
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        Task { @MainActor in
            let name = peripheral.name ?? (self.lastDeviceName.isEmpty ? "UV-K10 Pro" : self.lastDeviceName)
            self.saveLastDevice(uuid: peripheral.identifier, name: name)
            self.log("BLE link connected, discovering services...")
            peripheral.discoverServices(nil)
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        Task { @MainActor in
            self.cleanupConnection()
            let msg = error?.localizedDescription ?? "Connection failed"
            self.state = .error(msg)
            self.log("Failed to connect: \(msg)")
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        Task { @MainActor in
            let wasUser = self.userInitiatedDisconnect
            self.cleanupConnection()
            self.state = .idle
            self.log("BLE disconnected\(error != nil ? ": \(error!.localizedDescription)" : "")")

            if !wasUser && self.autoReconnect && self.hasSavedDevice {
                self.reconnectTask?.cancel()
                self.reconnectTask = Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 2_000_000_000)
                    guard let self, !Task.isCancelled else { return }
                    self.attemptAutoReconnect()
                }
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        Task { @MainActor in
            if let error = error {
                self.log("Service discovery failed: \(error.localizedDescription)")
                self.state = .error(error.localizedDescription)
                return
            }
            guard let services = peripheral.services, !services.isEmpty else {
                self.log("No BLE services found")
                self.state = .error(L10n.tr("未发现蓝牙透传服务"))
                return
            }
            let uuidList = services.map { $0.uuid.uuidString }.joined(separator: ", ")
            self.log("Discovered services: \(uuidList)")

            let hasK10 = services.contains { self.isTargetService($0.uuid) }
            let hasK1 = services.contains { self.isK1Service($0.uuid) }
            self.dialect = hasK10 ? .k10Pro : (hasK1 ? .k1Adapter : .unknown)
            var foundTarget = false
            for svc in services {
                // 严禁触碰 PhyPlus OTA 服务 (5833FF01)
                if self.isTargetService(svc.uuid) || self.isK1Service(svc.uuid) {
                    foundTarget = true
                    peripheral.discoverCharacteristics(nil, for: svc)
                }
            }
            if !foundTarget {
                self.connectTimeoutTask?.cancel()
                self.state = .error(L10n.tr("未发现 0xFF12 或 0xFF00 透传服务"))
            } else {
                self.log("BLE dialect: \(self.dialect.label)")
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        Task { @MainActor in
            if let error = error {
                self.log("Characteristic discovery failed: \(error.localizedDescription)")
                self.state = .error(error.localizedDescription)
                return
            }
            let chars = service.characteristics ?? []
            for ch in chars {
                if self.dialect == .k10Pro {
                    if self.isWriteChar(ch.uuid) {
                        self.writeChar = ch
                    } else if self.isNotifyChar(ch.uuid) {
                        self.notifyChar = ch
                    }
                } else {
                    if self.isK1WriteChar(ch.uuid) {
                        self.writeChar = ch
                    } else if self.isK1NotifyChar(ch.uuid) {
                        self.notifyChar = ch
                    } else if self.isK1ConfigChar(ch.uuid) {
                        self.configChar = ch
                    }
                }
            }
            guard let wch = self.writeChar, let nch = self.notifyChar else {
                self.connectTimeoutTask?.cancel()
                let found = chars.map { $0.uuid.uuidString }.joined(separator: ", ")
                self.log("Transport chars missing; found: \(found)")
                self.state = .error(L10n.tr("未找到蓝牙透传特征"))
                return
            }

            let wt = self.preferredWriteType(for: wch)
            self.mtuSize = max(20, peripheral.maximumWriteValueLength(for: wt))
            self.log("Found \(wch.uuid.uuidString)(\(wt == .withResponse ? "WriteWithResp" : "WriteNoResp")) / \(nch.uuid.uuidString), enabling notify...")
            peripheral.setNotifyValue(true, for: nch)
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        Task { @MainActor in
            if let error = error {
                self.connectTimeoutTask?.cancel()
                self.log("Failed to enable notify: \(error.localizedDescription)")
                self.state = .error(L10n.fmt("开启通知失败：%@", error.localizedDescription))
                return
            }
            guard self.isNotifyChar(characteristic.uuid) || self.isK1NotifyChar(characteristic.uuid) else { return }
            if characteristic.isNotifying {
                self.connectTimeoutTask?.cancel()
                self.connectTimeoutTask = nil
                let name = peripheral.name ?? (self.lastDeviceName.isEmpty ? "UV-K10 Pro" : self.lastDeviceName)
                self.saveLastDevice(uuid: peripheral.identifier, name: name)
                self.state = .connected(name)
                self.log("\(characteristic.uuid.uuidString) notify ready, MTU=\(self.mtuSize) B, link active")
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error = error {
            Task { @MainActor in
                self.log("FFF2 write error: \(error.localizedDescription)")
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, let data = characteristic.value, !data.isEmpty else { return }
        Task { @MainActor in
            self.rxByteCount += data.count
            let frames = self.dialect == .k1Adapter
                ? self.k1Parser.append(data)
                : self.parser.append(data)
            if frames.isEmpty, self.pendingWaiter != nil, self.dialect != .k1Adapter {
                let hex = data.prefix(24).map { String(format: "%02X", $0) }.joined(separator: " ")
                self.log("RX raw (\(data.count) B, unparsed): \(hex)")
            }
            for f in frames {
                if f.cmd == K10Protocol.indAprsRx {
                    // 0x02E1: u16 length, u16 pad, AX.25 payload (without FCS)
                    let len = Int(f.body.readUInt16LE(at: 0))
                    if len >= 16 && f.body.count >= 4 + len {
                        let ax25 = f.body.subdata(in: 4..<(4 + len))
                        self.onAprsFrameReceived?(ax25)
                    }
                    continue
                }
                if f.cmd == K10Protocol.indRailPush {
                    // 0x0744: unsolicited decoded page, never consumes a waiter.
                    self.onRailFrameReceived?(f)
                    continue
                }
                if let waiter = self.pendingWaiter, waiter.expectedCmd == f.cmd {
                    self.pendingWaiter = nil
                    self.pendingTimeoutTask?.cancel()
                    self.pendingTimeoutTask = nil
                    waiter.continuation.resume(returning: f)
                } else if let waiter = self.pendingWaiter {
                    self.log(String(format: "Unexpected frame 0x%04X (len=%d), waiting for 0x%04X", f.cmd, f.body.count, waiter.expectedCmd))
                }
            }
        }
    }
}
