import Foundation
import CoreLocation
import Combine

/// 全局状态协调器：整合 BLE、原厂协议读写、APRS-IS 站点/消息/TNC、卫星与本地缓存
@MainActor
final class RadioStore: ObservableObject {
    let ble = K10BleManager()
    let location = PhoneLocationManager()
    let aprsIs = AprsIsClient()

    // MARK: - Live Telemetry & Real VFO A/B State
    struct VfoLiveState: Equatable {
        let isVfoMode: Bool      // true = VFO 频率模式, false = MR 频道模式
        let screenSlot: UInt16
        let channel: K10Channel
    }

    @Published var vfoA: VfoLiveState? = nil
    @Published var vfoB: VfoLiveState? = nil
    @Published var rssiRaw: UInt16 = 0
    @Published var rssiDbm: Int = -125
    @Published var sMeter: Int = 0
    @Published var rssiDbmA: Int? = nil
    @Published var sMeterA: Int = 0
    @Published var rssiDbmB: Int? = nil
    @Published var sMeterB: Int = 0
    @Published var noiseLevel: UInt8 = 0
    @Published var glitchLevel: UInt8 = 0
    @Published var batteryRaw: UInt16 = 0
    @Published var batteryVoltage: Double = 0.0
    @Published var batteryPercent: Int = 0
    @Published var batteryCalPoint: UInt16 = 1950
    @Published var livePolling: Bool = false
    @Published var lastTelemetryAt: Date? = nil
    @Published var telemetryDebugText: String = ""
    @Published var currentTuneMHz: Double = 144.64000

    // MARK: - Radio Memory (Channels & Settings)
    @Published var channels: [K10Channel] = []
    @Published var channelScanLimit: Int = K10MemoryMap.defaultScanChannels
    @Published var stockSettings: K10StockSettings = K10StockSettings()
    @Published var aprsConfig: K10AprsConfig = K10AprsConfig()
    @Published var calibrationBackup: Data?
    @Published var calibrationSha256: String = ""
    @Published var fullFlashBackup: Data?
    @Published var fullFlashSha256: String = ""
    @Published var fullFlashStatusText: String = ""

    // MARK: - APRS / APRS-IS / TNC（地图仅显示来自 APRS-IS 与电台 RF 的站点）
    @Published var packets: [AprsPacket] = []
    @Published var isStations: [String: AprsPacket] = [:]
    @Published var mapStationsVersion: Int = 0
    @Published var aprsIsRadiusKm: Int = 150
    @Published var mapStationMaxAgeMinutes: Int = {
        let v = UserDefaults.standard.integer(forKey: "k10_map_max_age_min")
        return v > 0 ? v : 60
    }() {
        didSet { UserDefaults.standard.set(mapStationMaxAgeMinutes, forKey: "k10_map_max_age_min") }
    }
    @Published var tncTxCount: Int = 0
    @Published var tncRxCount: Int = 0
    @Published var igateEnabled: Bool = UserDefaults.standard.bool(forKey: "k10_igate_enabled") {
        didSet {
            UserDefaults.standard.set(igateEnabled, forKey: "k10_igate_enabled")
            if igateEnabled { connectIgate() } else { aprsIs.disconnect() }
        }
    }
    @Published var igateCallsign: String = UserDefaults.standard.string(forKey: "k10_igate_callsign") ?? "" {
        didSet { UserDefaults.standard.set(igateCallsign, forKey: "k10_igate_callsign") }
    }
    @Published var igateServer: String = UserDefaults.standard.string(forKey: "k10_igate_server") ?? "auto" {
        didSet {
            UserDefaults.standard.set(igateServer, forKey: "k10_igate_server")
            if aprsIs.state != .off { connectIgate() }
        }
    }
    @Published var igatePort: UInt16 = 14580
    var effectiveIgateCallsign: String {
        let trimmed = igateCallsign.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        return trimmed.isEmpty ? aprsConfig.fullCallsign : trimmed
    }
    private var recentOwnTx: [(key: String, at: Date)] = []

    // MARK: - Railway LBJ / TDCS (UV-K10 Pro LBJ firmware)
    @Published var railRecords: [RailRecord] = []
    @Published var railMapVersion: Int = 0
    @Published var railConnected: Bool = false
    private var railPollTask: Task<Void, Never>?
    private var railSeenKeys: Set<String> = []

    // MARK: - Satellites
    @Published var satellites: [AmateurSatellite] = SatelliteEngine.defaultCatalog
    @Published var upcomingPasses: [SatellitePass] = []
    @Published var tleUpdating: Bool = false

    // MARK: - Busy / Progress / Console Log
    @Published var isBusy: Bool = false
    @Published var progress: Double = 0
    @Published var statusBanner: String?
    @Published var logs: [String] = []
    let bleSheetRouter = BleSheetRouter()
    var showBleSheet: Bool {
        get { bleSheetRouter.isPresented }
        set { bleSheetRouter.isPresented = newValue }
    }

    var activeTransferTask: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    private var cancellables = Set<AnyCancellable>()
    private var nextMsgSeq: Int = 1
    private var didStartUp = false
    private var handshakeRunning = false
    private var didSyncGpsToRadio = false
    private var lastGpsPushAt: Date = .distantPast
    private var telemetryFailStreak: Int = 0
    private var telemetryAutoPaused: Bool = false
    private var lastPassObserverCoord: CLLocationCoordinate2D? = nil
    private var isCacheSaveTask: Task<Void, Never>? = nil

    init() {
        // 仅转发关键状态变化，并在 FFF3 通知真正就绪进入 .connected 后自动执行一次握手
        ble.$state
            .removeDuplicates()
            .sink { [weak self] newState in
                guard let self else { return }
                self.objectWillChange.send()
                if case .connected = newState {
                    Task { @MainActor in
                        await self.performHandshakeAndSync()
                    }
                }
            }
            .store(in: &cancellables)

        ble.$firmwareVersion
            .removeDuplicates()
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)

        aprsIs.$state
            .removeDuplicates()
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)

        aprsIs.$verified
            .removeDuplicates()
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)

        aprsIs.$gatedCount
            .removeDuplicates()
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)

        location.$coordinate
            .compactMap { $0 }
            .sink { [weak self] newCoord in
                guard let self else { return }
                let shouldRecompute: Bool
                if let last = self.lastPassObserverCoord {
                    let dLat = abs(newCoord.latitude - last.latitude)
                    let dLon = abs(newCoord.longitude - last.longitude)
                    shouldRecompute = (dLat > 0.05 || dLon > 0.05)
                } else {
                    shouldRecompute = true
                }
                if shouldRecompute {
                    self.lastPassObserverCoord = newCoord
                    self.recomputePasses()
                    // 真实 GPS 定位就绪或移动超过 5km 时，自动按真实坐标重连 APRS-IS 订阅附近站点
                    self.connectIgate(center: newCoord)
                }
                // 蓝牙已连且尚未推送过 GPS（或距上次推送超过 30s），自动通过 0x02BC 写入手机坐标
                let now = Date()
                if self.ble.state.isConnected && !self.isBusy && !self.handshakeRunning,
                   (!self.didSyncGpsToRadio || now.timeIntervalSince(self.lastGpsPushAt) >= 30.0) {
                    self.didSyncGpsToRadio = true
                    self.lastGpsPushAt = now
                    let alt = self.location.altitudeMeters
                    Task { @MainActor in
                        _ = try? await self.ble.handshake(latDeg: newCoord.latitude, lonDeg: newCoord.longitude, altitudeMeters: alt)
                    }
                }
            }
            .store(in: &cancellables)

        aprsIs.onLog = { [weak self] msg in
            self?.appendLog(msg)
        }

        aprsIs.onLine = { [weak self] line in
            self?.handleIncomingAprsIsLine(line)
        }

        ble.onLog = { [weak self] msg in
            self?.appendLog(msg)
        }

        ble.onAprsFrameReceived = { [weak self] ax25 in
            self?.handleIncomingAX25(ax25)
        }

        ble.onRailFrameReceived = { [weak self] frame in
            self?.handleIncomingRailFrame(frame)
        }
        loadRailCache()
    }

    /// 异步启动初始化（在 MainTabView .task 中执行，避免阻塞 App 启动主线程导致白屏）
    func startUp() {
        guard !didStartUp else { return }
        didStartUp = true

        loadCachedPackets()
        loadCachedIsStations()
        loadOfflineChannels()
        loadOfflineSettings()
        location.requestAndStart()
        recomputePasses()
        ble.attemptAutoReconnect(silent: true)
        // 启动时自动连接 APRS-IS（未填呼号时以只读模式接收地图站点，连上电台后自动同步呼号升级）
        connectIgate()

        #if targetEnvironment(simulator)
        if vfoA == nil {
            let chA = K10Channel(
                index: 0,
                rxFreq10Hz: 14_480_000,
                txOffset10Hz: 0,
                offsetDir: .none,
                txPower: .medium,
                bandwidth: .wide,
                modulation: .fm,
                stepIndex: 4,
                rxCtcssTenths: 0,
                txCtcssTenths: 0,
                name: "APRS",
                rawBytes: Data(repeating: 0, count: K10MemoryMap.channelRecordSize)
            )
            vfoA = VfoLiveState(isVfoMode: false, screenSlot: 0, channel: chA)
        }
        if vfoB == nil {
            let chB = K10Channel(
                index: 5,
                rxFreq10Hz: 43_782_500,
                txOffset10Hz: 0,
                offsetDir: .none,
                txPower: .medium,
                bandwidth: .wide,
                modulation: .fm,
                stepIndex: 4,
                rxCtcssTenths: 0,
                txCtcssTenths: 0,
                name: "",
                rawBytes: Data(repeating: 0, count: K10MemoryMap.channelRecordSize)
            )
            vfoB = VfoLiveState(isVfoMode: true, screenSlot: 1004, channel: chB)
        }
        #endif
    }

    func appendLog(_ text: String) {
        let df = DateFormatter()
        df.dateFormat = "HH:mm:ss"
        logs.append("[\(df.string(from: Date()))] \(text)")
        if logs.count > 200 { logs.removeFirst(logs.count - 200) }
    }

    // MARK: - Post-Connect Handshake & Quick Sync

    func performHandshakeAndSync() async {
        guard ble.state.isConnected, !handshakeRunning else { return }
        handshakeRunning = true
        didSyncGpsToRadio = false
        telemetryFailStreak = 0
        telemetryAutoPaused = false
        defer { handshakeRunning = false }

        do {
            let coord = location.coordinate
            _ = try await ble.handshake(
                latDeg: coord?.latitude,
                lonDeg: coord?.longitude,
                altitudeMeters: coord != nil ? location.altitudeMeters : nil
            )
            if ble.dialect == .k1Adapter {
                /* K-head bridge: 0x0514 only carries the RTC.  K1/K5 has no
                 * K10 flash layout, so skip every readFlash/APRS sync. */
                statusBanner = L10n.fmt("已连接 K 头适配器 · %@", ble.firmwareVersion)
                return
            }
            if coord != nil {
                didSyncGpsToRadio = true
                lastGpsPushAt = Date()
            }
            if let cal = try? await ble.readFlash(address: K10MemoryMap.calibrationBase + UInt32(K10MemoryMap.batteryCalOffset), length: 12),
               cal.count >= 8 {
                let cal3 = cal.readUInt16LE(at: 6)
                if cal3 > 500 && cal3 < 4000 { batteryCalPoint = cal3 }
            }
            if let sysData = try? await ble.readFlash(address: K10MemoryMap.settingsBase, length: K10MemoryMap.settingsSize) {
                stockSettings = K10StockSettings.decode(sysData)
            }
            await readLiveVfoStates()
            // 实机 BLE 验证确认：原厂 v8.02.16 经 BLE (0xFF12) 发送 0x02D1/0x02CF 均无回包，跳过遥测轮询
            if let aprsData = try? await ble.readFlash(address: K10MemoryMap.aprsConfigBase, length: K10MemoryMap.aprsConfigSize) {
                aprsConfig = K10AprsConfig.decode(aprsData)
                // 若用户尚未手动填写 APRS-IS 呼号，且电台内有有效呼号，自动同步并重连为已验证模式
                let radioCall = aprsConfig.fullCallsign.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
                if igateCallsign.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                   !radioCall.isEmpty, !radioCall.hasPrefix("N0CALL"), !radioCall.hasPrefix("NOCALL") {
                    igateCallsign = radioCall
                    connectIgate()
                }
            }
            statusBanner = L10n.fmt("已同步电台状态 (%@)", ble.firmwareVersion)
        } catch {
            statusBanner = error.localizedDescription
            appendLog("Sync failed: \((error as? K10BleError)?.logDescription ?? error.localizedDescription)")
        }
    }

    /// 同步时间与蓝牙实时定位 (0x02BC)，无需重启立即生效，不改动 Flash 固定坐标
    func syncTimeAndLocationToRadio() async {
        guard ble.state.isConnected else {
            statusBanner = L10n.tr("请先连接 UV-K10 Pro 蓝牙")
            return
        }
        isBusy = true
        defer { isBusy = false }
        do {
            let coord = location.coordinate
            let alt = coord != nil ? location.altitudeMeters : nil
            _ = try await ble.handshake(latDeg: coord?.latitude, lonDeg: coord?.longitude, altitudeMeters: alt)
            if ble.dialect == .k1Adapter {
                statusBanner = L10n.tr("已同步时间（K 头适配器不支持 GPS 写入）")
                return
            }
            if coord != nil {
                didSyncGpsToRadio = true
                lastGpsPushAt = Date()
                statusBanner = L10n.tr("已同步时间与蓝牙定位")
            } else {
                statusBanner = L10n.tr("已同步时间（尚未获取到手机 GPS 坐标）")
            }
        } catch {
            statusBanner = error.localizedDescription
            appendLog("Sync location failed: \((error as? K10BleError)?.logDescription ?? error.localizedDescription)")
        }
    }

    /// 从原厂 0x013000 与 0x015000 实时同步主副段 A/B 选择 (+0x00)、双守 (+0x0C) 与当前 A/B 屏频率/频道记录
    func readLiveVfoStates() async {
        guard ble.state.isConnected else { return }
        if let flags = try? await ble.readFlash(address: K10MemoryMap.settingsBase, length: 0x10),
           flags.count >= 0x0D {
            stockSettings.mainVfoB = flags[0x00] != 0
            stockSettings.dualWatch = flags[0x0C] != 0
        }

        guard let stateData = try? await ble.readFlash(address: K10MemoryMap.vfoStateBase, length: K10MemoryMap.vfoStateSize),
              stateData.count >= 4 else { return }

        let slotA = stateData.readUInt16LE(at: 0)
        let slotB = stateData.readUInt16LE(at: 2)

        func fetchSlot(_ slot: UInt16, vfoIdx: Int) async -> VfoLiveState? {
            if slot < 999 {
                let addr = K10MemoryMap.channelsBase + UInt32(slot) * UInt32(K10MemoryMap.channelRecordSize)
                guard let raw = try? await ble.readFlash(address: addr, length: K10MemoryMap.channelRecordSize) else { return nil }
                let ch = K10Channel.decode(index: Int(slot), raw: raw)
                return VfoLiveState(isVfoMode: false, screenSlot: slot, channel: ch)
            } else {
                let band = max(0, min(6, Int(slot) - 999))
                let addr = K10MemoryMap.vfoRecordsBase + UInt32(band * 2 + vfoIdx) * UInt32(K10MemoryMap.channelRecordSize)
                guard let raw = try? await ble.readFlash(address: addr, length: K10MemoryMap.channelRecordSize) else { return nil }
                let ch = K10Channel.decode(index: band, raw: raw)
                return VfoLiveState(isVfoMode: true, screenSlot: slot, channel: ch)
            }
        }

        if let a = await fetchSlot(slotA, vfoIdx: 0) { vfoA = a }
        if let b = await fetchSlot(slotB, vfoIdx: 1) { vfoB = b }

        let active = stockSettings.mainVfoB ? vfoB : vfoA
        if let f = active?.channel.rxFreqMHz, f > 18.0 {
            currentTuneMHz = f
        }
    }

    /// 刷新电台当前 VFO A/B 与双守状态（原厂 BLE 实测不返回 0x02D1/0x02CF，留待 F4HWN 固件开启）
    func refreshTelemetryOnce(includeVfo: Bool = false, allowDuringHandshake: Bool = false, forceTelemetry: Bool = false) async {
        guard ble.state.isConnected, (allowDuringHandshake || !handshakeRunning) else { return }
        if ble.dialect == .k1Adapter { return }
        if includeVfo {
            await readLiveVfoStates()
            lastTelemetryAt = Date()
        }
    }

    /// 打开电台页自动开启轮询（同步 A/B 频率与主副段状态），离开电台页自动停止
    func startAutoPolling() {
        guard !livePolling else { return }
        if ble.dialect == .k1Adapter { return }
        livePolling = true
        pollTask?.cancel()
        pollTask = Task { [weak self] in
            while let self, !Task.isCancelled, self.livePolling {
                if self.ble.state.isConnected && !self.isBusy && !self.handshakeRunning {
                    await self.readLiveVfoStates()
                }
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    func stopAutoPolling() {
        livePolling = false
        pollTask?.cancel()
        pollTask = nil
    }

    // MARK: - Railway page polling (fallback for the 0x0744 push)
    /// Called on the RAIL tab appearing: start a slow poll that catches any
    /// pages missed while BLE was not linked.  Live push remains the primary path.
    func startRailPolling() {
        railConnected = true
        railPollTask?.cancel()
        railPollTask = Task { [weak self] in
            while let self, !Task.isCancelled, self.railConnected {
                let started = Date()
                if self.ble.state.isConnected && !self.isBusy && !self.handshakeRunning {
                    await self.pollRailOnce()
                }
                /* K-head bridge: 200 ms like the Android/web session.  K10
                 * keeps the 2 s catch-up cadence because 0x0744 is primary. */
                let target = self.ble.dialect == .k1Adapter ? 0.2 : 2.0
                let remain = max(0, target - Date().timeIntervalSince(started))
                try? await Task.sleep(nanoseconds: UInt64(remain * 1_000_000_000))
            }
        }
    }

    func stopRailPolling() {
        railConnected = false
        railPollTask?.cancel()
        railPollTask = nil
    }

    private func pollRailOnce() async {
        do {
            let frame = try await ble.pollRailRecords()
            ingestRailFrame(frame)
        } catch {
            // Polling is best-effort; the unsolicited push covers live pages.
        }
    }

    private func handleIncomingRailFrame(_ frame: K10Protocol.DecodedFrame) {
        ingestRailFrame(frame)
    }

    private static func isBlockedTrainNumber(_ n: Int) -> Bool {
        (n >= 90001 && n <= 91998) || (n >= 93001 && n <= 94998)
    }

    private static func isBlockedRailTrain(_ raw: K10Protocol.RailRawRecord) -> Bool {
        if raw.type == 1 {
            let digits = String(raw.bcd.prefix(6).filter { $0 >= "0" && $0 <= "9" })
            guard let n = Int(digits) else { return false }
            return isBlockedTrainNumber(n)
        }
        if raw.type == 2, raw.frame.count >= 21 {
            let f = [UInt8](raw.frame)
            let n = Int(f[18]) | (Int(f[19]) << 8) | (Int(f[20]) << 16)
            return isBlockedTrainNumber(n)
        }
        return false
    }

    /// Parse a 0x0744/0x0741 frame body into records and fold each page into
    /// its per-train entry (K1 `lbj_dual.c` merge rules), then cap the list.
    private func ingestRailFrame(_ frame: K10Protocol.DecodedFrame) {
        let parsed = K10Protocol.parseRailBody(frame.body)
        let now = Date()
        var changed = false
        for raw in parsed.records {
            // Military train-number blocks are dropped here, before any
            // record is built, stored or shown.  The firmware pushes raw
            // pages before its own optional HIDE9 gate, so this is required.
            if Self.isBlockedRailTrain(raw) { continue }
            let rec: RailRecord?
            if raw.type == 1 {
                rec = RailRecord.lbj(raw, rssi: parsed.rssi, now: now)
            } else if raw.type == 2 {
                rec = RailRecord.tdcs(raw, rssi: parsed.rssi, now: now)
            } else {
                rec = nil
            }
            guard let rec else { continue }
            if upsertRailRecord(rec) { changed = true }
        }
        if changed {
            if railRecords.count > 300 { railRecords = Array(railRecords.prefix(300)) }
            railMapVersion &+= 1
            scheduleRailCacheSave()
        }
    }

    /// Find the entry a page belongs to.  Priority follows the firmware:
    /// 8-digit registration, then 6-digit train number, then a short window
    /// where the other half of the report is still waiting.
    private func railEntryIndex(for rec: RailRecord) -> Int? {
        if rec.kind == .lbj {
            if !rec.registration.isEmpty,
               let i = railRecords.firstIndex(where: {
                   $0.kind == .lbj && $0.registration == rec.registration
               }) { return i }
            if !rec.trainKey.isEmpty,
               let i = railRecords.firstIndex(where: {
                   $0.kind == .lbj && !$0.trainKey.isEmpty && $0.trainKey == rec.trainKey
               }) { return i }
            return railRecords.firstIndex { item in
                guard item.kind == .lbj,
                      abs(item.time.timeIntervalSince(rec.time)) <= 2 else { return false }
                if rec.hasShort && !rec.hasDetail { return item.hasDetail && !item.hasShort }
                if rec.hasDetail && !rec.hasShort { return item.hasShort && !item.hasDetail }
                return false
            }
        }
        // TDCS: same train class + number inside 30 s (TDCS_MERGE_SECS).
        return railRecords.firstIndex { item in
            item.kind == .tdcs && item.trainClass == rec.trainClass &&
            item.trainNumber == rec.trainNumber &&
            abs(item.time.timeIntervalSince(rec.time)) <= 30
        }
    }

    /// Insert or update one train entry.  A detail page that learned the
    /// registration also absorbs a short-only entry for the same train.
    @discardableResult
    private func upsertRailRecord(_ rec: RailRecord) -> Bool {
        if let idx = railEntryIndex(for: rec) {
            railRecords[idx].merge(with: rec)
            let merged = railRecords.remove(at: idx)
            railRecords.insert(merged, at: 0)

            if rec.kind == .lbj, !rec.registration.isEmpty {
                var absorbed = railRecords[0]
                var rest: [RailRecord] = []
                let key = absorbed.trainKey
                for item in railRecords.dropFirst() {
                    if item.kind == .lbj && !item.hasDetail &&
                       !item.trainKey.isEmpty && item.trainKey == key {
                        absorbed.merge(with: item)   // absorb the short-only twin
                    } else {
                        rest.append(item)
                    }
                }
                railRecords = [absorbed] + rest
            }
        } else {
            railRecords.insert(rec, at: 0)
        }
        return true
    }

    /* 原厂 v8.02.16 协议无免锁机实时调频指令，暂注释保留
    func tuneTo(mhz: Double) async {
        currentTuneMHz = mhz
    }
    */

    // MARK: - Channels Read / Write (0x000000)

    func readChannels(count: Int? = nil) async {
        guard ble.state.isConnected else { statusBanner = L10n.tr("请先连接蓝牙"); return }
        let targetCount = min(K10MemoryMap.maxChannels, count ?? channelScanLimit)
        isBusy = true
        progress = 0
        statusBanner = L10n.fmt("正在读取前 %d 个频道…", targetCount)
        defer { isBusy = false }

        do {
            let totalBytes = targetCount * K10MemoryMap.channelRecordSize
            let data = try await ble.readFlash(address: K10MemoryMap.channelsBase, length: totalBytes) { p in
                Task { @MainActor in self.progress = p * 0.9 }
            }
            let attrs = try await ble.readFlash(address: K10MemoryMap.channelAttrBase, length: targetCount) { p in
                Task { @MainActor in self.progress = 0.9 + p * 0.1 }
            }
            var parsed: [K10Channel] = []
            parsed.reserveCapacity(targetCount)
            for i in 0..<targetCount {
                let start = i * K10MemoryMap.channelRecordSize
                let rec = data.subdata(in: start..<(start + K10MemoryMap.channelRecordSize))
                if i < attrs.count && attrs[i] == 0xFF {
                    parsed.append(K10Channel.empty(index: i))
                } else {
                    parsed.append(K10Channel.decode(index: i, raw: rec))
                }
            }
            channels = parsed
            saveOfflineChannels()
            let active = parsed.filter { !$0.isEmpty }.count
            statusBanner = L10n.fmt("读取完成：共 %d 个有效频道（扫描 %d 槽）", active, targetCount)
            appendLog("Read \(targetCount) channel slots + 0x011000 attrs (\(active) active)")
        } catch {
            statusBanner = L10n.fmt("读取频道失败：%@", error.localizedDescription)
            appendLog("Read channels failed: \((error as? K10BleError)?.logDescription ?? error.localizedDescription)")
        }
    }

    /// 仅保存到本地频道列表与离线缓存（不写入电台、不重启；需点击「写入电台」统一写入）
    func saveChannelLocally(_ ch: K10Channel) {
        if let idx = channels.firstIndex(where: { $0.index == ch.index }) {
            channels[idx] = ch
        } else {
            channels.append(ch)
            channels.sort { $0.index < $1.index }
        }
        saveOfflineChannels()
        statusBanner = L10n.fmt("已本地保存 CH-%d（点击写入电台后生效）", ch.index + 1)
        appendLog("Saved CH-\(ch.index + 1) (\(ch.name)) locally")
    }

    func writeChannel(_ ch: K10Channel) async {
        if let idx = channels.firstIndex(where: { $0.index == ch.index }) {
            channels[idx] = ch
        } else {
            channels.append(ch)
            channels.sort { $0.index < $1.index }
        }
        saveOfflineChannels()
        guard ble.state.isConnected else {
            statusBanner = L10n.fmt("已本地保存 CH-%d（连接电台后可写入）", ch.index + 1)
            return
        }
        isBusy = true
        progress = 0
        defer { isBusy = false }
        do {
            let addr = K10MemoryMap.channelsBase + UInt32(ch.index * K10MemoryMap.channelRecordSize)
            try await ble.writeFlash(address: addr, data: ch.encode()) { p in
                Task { @MainActor in self.progress = p * 0.7 }
            }
            let attrAddr = K10MemoryMap.channelAttrBase + UInt32(ch.index)
            try await ble.writeFlash(address: attrAddr, data: Data([ch.attrByte])) { p in
                Task { @MainActor in self.progress = 0.7 + p * 0.3 }
            }
            try? await Task.sleep(nanoseconds: 200_000_000)
            try? await ble.rebootRadio()
            statusBanner = L10n.fmt("已写入 CH-%d (%@)", ch.index + 1, ch.name)
            appendLog("Wrote CH-\(ch.index + 1) (0x000000 + 0x011000=0x\(String(format: "%02X", ch.attrByte))) & rebooted")
        } catch {
            statusBanner = L10n.fmt("写入失败：%@", error.localizedDescription)
        }
    }

    func writeAllChannels() async {
        guard ble.state.isConnected, !channels.isEmpty else { return }
        isBusy = true
        progress = 0
        statusBanner = L10n.fmt("正在批量写入 %d 个频道…", channels.count)
        defer { isBusy = false }

        let sorted = channels.sorted(by: { $0.index < $1.index })
        var payload = Data(capacity: sorted.count * K10MemoryMap.channelRecordSize)
        var attrBuf = Data(capacity: sorted.count)
        for ch in sorted {
            payload.append(ch.encode())
            attrBuf.append(ch.attrByte)
        }
        do {
            try await ble.writeFlash(address: K10MemoryMap.channelsBase, data: payload) { p in
                Task { @MainActor in self.progress = p * 0.85 }
            }
            try await ble.writeFlash(address: K10MemoryMap.channelAttrBase, data: attrBuf) { p in
                Task { @MainActor in self.progress = 0.85 + p * 0.15 }
            }
            try? await Task.sleep(nanoseconds: 200_000_000)
            try? await ble.rebootRadio()
            statusBanner = L10n.tr("批量写频完成（建议重启电台生效）")
            appendLog("Wrote \(sorted.count) channels + 0x011000 attrs & rebooted")
        } catch {
            statusBanner = L10n.fmt("批量写频失败：%@", error.localizedDescription)
        }
    }

    // MARK: - Settings & Calibration Read / Write

    func readRadioSettings() async {
        guard ble.state.isConnected else { statusBanner = L10n.tr("请先连接蓝牙"); return }
        isBusy = true
        progress = 0
        defer { isBusy = false }
        do {
            let sysData = try await ble.readFlash(address: K10MemoryMap.settingsBase, length: K10MemoryMap.settingsSize) { p in
                Task { @MainActor in self.progress = p * 0.5 }
            }
            stockSettings = K10StockSettings.decode(sysData)

            let aprsData = try await ble.readFlash(address: K10MemoryMap.aprsConfigBase, length: K10MemoryMap.aprsConfigSize) { p in
                Task { @MainActor in self.progress = 0.5 + p * 0.5 }
            }
            aprsConfig = K10AprsConfig.decode(aprsData)
            saveOfflineSettings()
            statusBanner = L10n.tr("电台设置与 APRS 设置读取完成")
            appendLog("Read settings 0x013000 & APRS 0x01E000")
        } catch {
            statusBanner = L10n.fmt("读取设置失败：%@", error.localizedDescription)
        }
    }

    func writeRadioSettings() async {
        guard ble.state.isConnected else { statusBanner = L10n.tr("请先连接蓝牙"); return }
        isBusy = true
        progress = 0
        defer { isBusy = false }
        do {
            try await ble.writeFlash(address: K10MemoryMap.settingsBase, data: stockSettings.encode()) { p in
                Task { @MainActor in self.progress = p * 0.5 }
            }
            try await ble.writeFlash(address: K10MemoryMap.aprsConfigBase, data: aprsConfig.encode()) { p in
                Task { @MainActor in self.progress = 0.5 + p * 0.5 }
            }
            try? await Task.sleep(nanoseconds: 200_000_000)
            try? await ble.rebootRadio()
            statusBanner = L10n.tr("已写入电台设置与 APRS 设置")
            appendLog("Wrote settings 0x013000 & APRS 0x01E000 & rebooted")
        } catch {
            statusBanner = L10n.fmt("写入设置失败：%@", error.localizedDescription)
        }
    }

    func backupCalibrationSector() async {
        guard ble.state.isConnected else { statusBanner = L10n.tr("请先连接蓝牙"); return }
        isBusy = true
        progress = 0
        defer { isBusy = false }
        do {
            let cal = try await ble.readFlash(address: K10MemoryMap.calibrationBase, length: K10MemoryMap.calibrationSize) { p in
                Task { @MainActor in self.progress = p }
            }
            calibrationBackup = cal
            calibrationSha256 = K10BackupCodec.sha256Hex(cal)
            statusBanner = L10n.fmt("出厂校准扇区备份完成 (4,096 B, SHA-256 %@…)", String(calibrationSha256.prefix(12)))
            appendLog("Backed up calibration sector 0x020000 (4096 B, SHA-256=\(calibrationSha256))")
        } catch {
            statusBanner = L10n.fmt("校准备份失败：%@", error.localizedDescription)
        }
    }

    // MARK: - APRS / APRS-IS / TNC

    func connectIgate(center: CLLocationCoordinate2D? = nil) {
        let coord = center ?? location.coordinate ?? CLLocationCoordinate2D(latitude: 31.2304, longitude: 121.4737)
        let filter = String(format: "r/%.2f/%.2f/%d", coord.latitude, coord.longitude, aprsIsRadiusKm)
        aprsIs.connect(callsign: effectiveIgateCallsign, server: igateServer, port: igatePort, filter: filter, coordinate: coord)
    }

    private func handleIncomingAprsIsLine(_ line: String) {
        guard let pkt = AX25Aprs.parseTnc2Line(line, direction: .net) else { return }
        if pkt.latitude != nil && pkt.longitude != nil {
            isStations[pkt.mapDisplayName] = pkt
            if isStations.count > 1200 {
                // 清理最旧的站点
                if let oldest = isStations.min(by: { $0.value.timestamp < $1.value.timestamp })?.key {
                    isStations.removeValue(forKey: oldest)
                }
            }
            mapStationsVersion &+= 1
            scheduleSaveIsStations()
        }
        packets.insert(pkt, at: 0)
        if packets.count > 500 { packets.removeLast(packets.count - 500) }
    }

    private func ownTxKey(_ pkt: AprsPacket) -> String {
        "\(pkt.source.uppercased())|\(pkt.destination.uppercased())|\(pkt.info)"
    }

    private func isRelayedOwnPacket(_ pkt: AprsPacket, now: Date = Date()) -> Bool {
        guard pkt.path.contains("*") else { return false }
        let k = ownTxKey(pkt)
        recentOwnTx.removeAll { now.timeIntervalSince($0.at) > 30 }
        return recentOwnTx.contains { $0.key == k && now.timeIntervalSince($0.at) <= 30 }
    }

    private func handleIncomingAX25(_ ax25: Data) {
        tncRxCount += 1
        if let pkt = AX25Aprs.decodeAX25(ax25, direction: .rx) {
            packets.insert(pkt, at: 0)
            if packets.count > 500 { packets.removeLast(packets.count - 500) }
            if pkt.latitude != nil && pkt.longitude != nil { mapStationsVersion &+= 1 }
            saveCachedPackets()
            appendLog("APRS RX: \(pkt.tnc2Line)")

            if igateEnabled && aprsIs.state == .logged && !isRelayedOwnPacket(pkt) {
                aprsIs.gatePacket(pkt)
            }
        }
    }

    func syncRadioAprsLog() async {
        guard ble.state.isConnected else { statusBanner = L10n.tr("请先连接蓝牙"); return }
        isBusy = true
        progress = 0
        defer { isBusy = false }
        do {
            let total = 16 * K10MemoryMap.aprsLogSlotSize
            let raw = try await ble.readFlash(address: K10MemoryMap.aprsLogBase, length: total) { p in
                Task { @MainActor in self.progress = p }
            }
            var imported = 0
            for i in 0..<16 {
                let slot = raw.subdata(in: (i * 256)..<((i + 1) * 256))
                let seq = slot.readUInt32LE(at: 0)
                if seq == 0xFFFF_FFFF { continue }
                let utc = slot.readUInt32LE(at: 4)
                let frameArea = slot.subdata(in: 24..<256)
                let zeroIdx = frameArea.firstIndex(of: 0) ?? frameArea.count
                let ax25 = frameArea.prefix(zeroIdx)
                if let pkt = AX25Aprs.decodeAX25(ax25, timestamp: utc > 0 ? Date(timeIntervalSince1970: Double(utc)) : Date(), direction: .rx) {
                    if !packets.contains(where: { $0.tnc2Line == pkt.tnc2Line && abs($0.timestamp.timeIntervalSince(pkt.timestamp)) < 5 }) {
                        packets.append(pkt)
                        imported += 1
                    }
                }
            }
            packets.sort { $0.timestamp > $1.timestamp }
            saveCachedPackets()
            statusBanner = L10n.fmt("已同步机内 APRS 历史，新增 %d 条", imported)
        } catch {
            statusBanner = L10n.fmt("同步机内日志失败：%@", error.localizedDescription)
        }
    }

    func sendPositionBeacon(customComment: String? = nil) async {
        let lat = location.coordinate?.latitude ?? aprsConfig.fixedLat
        let lon = location.coordinate?.longitude ?? aprsConfig.fixedLon
        guard lat != 0 || lon != 0 else {
            statusBanner = L10n.tr("无有效 GPS 坐标，请开启定位或设置固定坐标")
            return
        }
        let info = AX25Aprs.buildPositionInfo(
            lat: lat, lon: lon,
            comment: customComment ?? aprsConfig.comment
        )
        await sendAprsInfo(info)
    }

    func sendAprsMessage(to addressee: String, text: String) async {
        let mid = String(nextMsgSeq)
        nextMsgSeq = (nextMsgSeq % 999) + 1
        let info = AX25Aprs.buildMessageInfo(to: addressee, text: text, msgId: mid)
        await sendAprsInfo(info)
    }

    func sendAprsInfo(_ info: String) async {
        let src = aprsConfig.fullCallsign
        let ax25 = AX25Aprs.encodeAX25(source: src, path: aprsConfig.path, info: info)
        do {
            try await ble.sendAprsFrame(ax25)
            tncTxCount += 1
            if let pkt = AX25Aprs.decodeAX25(ax25, direction: .tx) {
                recentOwnTx.append((ownTxKey(pkt), Date()))
                if recentOwnTx.count > 64 { recentOwnTx.removeFirst(recentOwnTx.count - 64) }
                packets.insert(pkt, at: 0)
                saveCachedPackets()
            }
            statusBanner = L10n.tr("APRS 已发射")
        } catch {
            statusBanner = L10n.fmt("发射失败：%@", error.localizedDescription)
        }
    }

    // MARK: - Satellites（后台线程计算过境，避免阻塞主线程导致启动白屏）

    func recomputePasses() {
        let sats = satellites
        let coord = location.coordinate ?? CLLocationCoordinate2D(latitude: 31.2304, longitude: 121.4737)
        Task.detached(priority: .utility) {
            let computed = SatelliteEngine.predictPasses(for: sats, observer: coord, hours: 18, minElDeg: 10)
            await MainActor.run { [weak self] in
                self?.upcomingPasses = computed
            }
        }
    }

    func refreshSatelliteTLEs() async {
        tleUpdating = true
        defer { tleUpdating = false }
        do {
            satellites = try await SatelliteEngine.refreshTLEs(catalog: satellites)
            recomputePasses()
            statusBanner = L10n.tr("卫星 TLE 轨道数据已更新")
        } catch {
            statusBanner = L10n.fmt("TLE 更新失败：%@", error.localizedDescription)
        }
    }

    // MARK: - Persistence
    private var packetsFileURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("k10_aprs_packets.json")
    }

    private func saveCachedPackets() {
        let rfOnly = packets.filter { $0.direction != .net }.prefix(300)
        if let data = try? JSONEncoder().encode(Array(rfOnly)) {
            try? data.write(to: packetsFileURL)
        }
    }

    private func loadCachedPackets() {
        guard let data = try? Data(contentsOf: packetsFileURL),
              let saved = try? JSONDecoder().decode([AprsPacket].self, from: data) else { return }
        packets = saved
    }

    // MARK: - Railway page cache
    private var railFileURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("k10_rail_records.json")
    }
    private var isRailCacheSaveTask: Task<Void, Never>? = nil

    private func scheduleRailCacheSave() {
        guard isRailCacheSaveTask == nil else { return }
        isRailCacheSaveTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard let self else { return }
            self.isRailCacheSaveTask = nil
            self.saveRailCache()
        }
    }

    private func saveRailCache() {
        let list = Array(railRecords.prefix(300))
        let url = railFileURL
        Task.detached(priority: .utility) {
            if let data = try? JSONEncoder().encode(list) {
                try? data.write(to: url, options: .atomic)
            }
        }
    }

    private func loadRailCache() {
        guard let data = try? Data(contentsOf: railFileURL),
              let saved = try? JSONDecoder().decode([RailRecord].self, from: data) else { return }
        railRecords = Array(saved.prefix(300))
        railSeenKeys = Set(railRecords.map { $0.mergeKey })
    }

    private var isStationsFileURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("k10_aprs_is_stations.json")
    }

    /// 节流保存 APRS-IS 站点缓存（每 5 秒最多落盘一次，避免频繁写盘影响地图流畅度）
    private func scheduleSaveIsStations() {
        guard isCacheSaveTask == nil else { return }
        isCacheSaveTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard let self else { return }
            self.isCacheSaveTask = nil
            self.saveCachedIsStations()
        }
    }

    func saveCachedIsStations() {
        let cutoff = Date().addingTimeInterval(-24 * 3600)
        let fresh = isStations.values.filter { $0.timestamp >= cutoff }
        let list = Array(fresh.sorted { $0.timestamp > $1.timestamp }.prefix(1200))
        let url = isStationsFileURL
        Task.detached(priority: .utility) {
            if let data = try? JSONEncoder().encode(list) {
                try? data.write(to: url, options: .atomic)
            }
        }
    }

    private func loadCachedIsStations() {
        guard let data = try? Data(contentsOf: isStationsFileURL),
              let saved = try? JSONDecoder().decode([AprsPacket].self, from: data) else { return }
        let cutoff = Date().addingTimeInterval(-24 * 3600)
        var dict: [String: AprsPacket] = [:]
        dict.reserveCapacity(saved.count)
        for pkt in saved where pkt.timestamp >= cutoff && pkt.latitude != nil && pkt.longitude != nil {
            dict[pkt.mapDisplayName] = pkt
        }
        isStations = dict
    }
}
