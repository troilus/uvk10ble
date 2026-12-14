import SwiftUI

/// 电台主页（仿照 UV-K10 Pro 实机双段界面，无频谱，无预设一键改频）
/// 打开本页自动轮询 RSSI / 电池 / A&B 状态，离开本页自动停止
struct RadioHomeTabView: View {
    @EnvironmentObject var store: RadioStore
    @State private var freqInput: String = "144.64000"
    @State private var stepKHz: Double = 12.5
    @FocusState private var isFreqFocused: Bool

    private let stepOptionsKHz: [Double] = [2.5, 5.0, 6.25, 10.0, 12.5, 25.0, 50.0]

    private var stepDisplayText: String {
        stepKHz.truncatingRemainder(dividingBy: 1) == 0
            ? String(format: "%.0f kHz", stepKHz)
            : String(format: "%.2f kHz", stepKHz).replacingOccurrences(of: "0 kHz", with: " kHz")
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    connectionStatusCard
                    radioScreenCard
                    quickControlsCard
                    tncSummaryCard
                }
                .padding()
            }
            .scrollDismissesKeyboard(.interactively)
            .background(Color(.systemGroupedBackground))
            .navigationTitle("UV-K10 Pro")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        store.showBleSheet = true
                    } label: {
                        Image(systemName: store.ble.state.isConnected ? "dot.radiowaves.left.and.right" : "antenna.radiowaves.left.and.right.slash")
                            .foregroundStyle(store.ble.state.isConnected ? .green : .secondary)
                    }
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button {
                        isFreqFocused = false
                    } label: {
                        Image(systemName: "keyboard.chevron.compact.down")
                    }
                }
            }
            .onChange(of: store.currentTuneMHz) { newVal in
                freqInput = String(format: "%.5f", newVal)
            }
            .onAppear {
                freqInput = String(format: "%.5f", store.currentTuneMHz)
                store.startAutoPolling()
            }
            .onDisappear {
                store.stopAutoPolling()
            }
        }
    }

    // MARK: - 1. 连接与固件状态卡
    private var connectionStatusCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Circle()
                    .fill(store.ble.state.isConnected ? Color.green : Color.gray)
                    .frame(width: 10, height: 10)
                VStack(alignment: .leading, spacing: 2) {
                    Text(store.ble.state.displayText)
                        .font(.headline)
                    Text(store.ble.state.isConnected
                         ? (store.ble.dialect == .k1Adapter
                            ? L10n.fmt("K 头适配器 · %@", store.ble.firmwareVersion.isEmpty ? "K1 / K5 V3" : store.ble.firmwareVersion)
                            : L10n.fmt("原厂协议 · %@", store.ble.firmwareVersion.isEmpty ? "UV-K10 Pro" : store.ble.firmwareVersion))
                         : L10n.tr("点击右侧按钮通过 BLE 连接电台"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    store.showBleSheet = true
                } label: {
                    Text(store.ble.state.isConnected ? "管理" : "连接")
                        .foregroundStyle(.white)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
            }

            if let banner = store.statusBanner {
                Text(banner)
                    .font(.caption)
                    .foregroundStyle(.blue)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding()
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: - 2. 仿电台实机屏：A/B 双段（含 V/M、频率、频道名、步进、功率、双段 RSSI 与电池）+ 手动调谐
    private var radioScreenCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            // 顶部状态栏（双守、跨段、电池电压与手动刷新，电池单独成行防止截断）
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 6) {
                    HStack(spacing: 4) {
                        Circle()
                            .fill(store.stockSettings.dualWatch ? Color.green : Color.gray)
                            .frame(width: 7, height: 7)
                        Text(store.stockSettings.dualWatch ? "双守：开 (TDR)" : "双守：关 (单守)")
                            .font(.caption2.weight(.semibold))
                    }
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background((store.stockSettings.dualWatch ? Color.green : Color.secondary).opacity(0.14), in: Capsule())

                    if store.stockSettings.crossBand {
                        Text("跨段")
                            .font(.caption2.weight(.semibold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(Color.orange.opacity(0.15), in: Capsule())
                            .foregroundStyle(.orange)
                    }

                    Spacer()

                    Button {
                        Task { await store.refreshTelemetryOnce(includeVfo: true, forceTelemetry: true) }
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                    .disabled(!store.ble.state.isConnected)
                }

                /* 原厂 v8.02.16 经 BLE 实测无 0x02D1 回包，电池电压暂注释留待 F4HWN 固件
                HStack(spacing: 8) {
                    Image(systemName: store.batteryPercent > 20 ? "battery.75" : "battery.25")
                        .foregroundStyle(store.batteryVoltage > 0 ? (store.batteryPercent > 20 ? .green : .orange) : .secondary)
                    Text("电池电压")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Text(store.batteryVoltage > 0
                         ? String(format: "%.2f V (%d%%)", store.batteryVoltage, store.batteryPercent)
                         : "-- V")
                        .font(.subheadline.bold().monospacedDigit())
                    Spacer()
                    if !store.telemetryDebugText.isEmpty {
                        Text(store.telemetryDebugText)
                            .font(.caption2)
                            .foregroundStyle(.orange)
                            .lineLimit(1)
                    }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(Color(.tertiarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 8))
                */
            }

            // VFO A 频段块（含 A 段 RSSI）
            vfoBandRow(
                bandTag: "A",
                isActive: !store.stockSettings.mainVfoB,
                vfoState: store.vfoA,
                rssiDbm: store.rssiDbmA,
                sMeter: store.sMeterA
            )

            // VFO B 频段块（含 B 段 RSSI）
            vfoBandRow(
                bandTag: "B",
                isActive: store.stockSettings.mainVfoB,
                vfoState: store.vfoB,
                rssiDbm: store.rssiDbmB,
                sMeter: store.sMeterB
            )

            /* 原厂 v8.02.16 无免锁机实时调频指令，手动调谐暂注释保留
            Divider()
            ... (freqInput / 调谐 / 步进微调) ...
            */
        }
        .padding()
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    }

    /// 单个 VFO 频段显示块（VFO/MR 模式、频率、频道号/名称、步进、发射功率、带宽、调制、亚音与本段 RSSI S 表）
    @ViewBuilder
    private func vfoBandRow(bandTag: String, isActive: Bool, vfoState: RadioStore.VfoLiveState?, rssiDbm: Int?, sMeter: Int) -> some View {
        let ch = vfoState?.channel
        let isVfo = vfoState?.isVfoMode ?? true
        let freqMHz: Double? = {
            if let f = ch?.rxFreqMHz, f > 18.0 { return f }
            return nil
        }()
        let modeBadge = isVfo ? "VFO" : "MR"
        let chTitle: String = {
            if let ch, !isVfo {
                let chNum = String(format: "CH-%03d", ch.index + 1)
                return ch.name.isEmpty ? chNum : "\(chNum) · \(ch.name)"
            }
            return ""
        }()
        let powerCode: String = {
            switch ch?.txPower ?? .high {
            case .low: return "L"
            case .medium: return "H"
            case .high: return "T"
            }
        }()
        let bwText = (ch?.bandwidth ?? .wide) == .wide ? "25k" : "12.5k"
        let modText = (ch?.modulation ?? .fm).label
        let bandStepText = ch?.formattedStep ?? stepDisplayText

        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 5) {
                if isActive {
                    Image(systemName: "play.fill")
                        .font(.system(size: 9))
                        .foregroundStyle(.blue)
                }
                Text(bandTag)
                    .font(.caption.bold().monospaced())
                    .foregroundStyle(isActive ? .blue : .secondary)
                Text(modeBadge)
                    .font(.system(size: 10, weight: .bold, design: .monospaced))
                    .padding(.horizontal, 5)
                    .padding(.vertical, 1)
                    .background((isVfo ? Color.purple : Color.teal).opacity(0.16), in: RoundedRectangle(cornerRadius: 4))
                    .foregroundStyle(isVfo ? .purple : .teal)
                if !chTitle.isEmpty {
                    Text(chTitle)
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer()
                HStack(spacing: 4) {
                    Text(powerCode)
                        .font(.system(size: 10, weight: .bold, design: .monospaced))
                        .padding(.horizontal, 5)
                        .padding(.vertical, 1)
                        .background(Color.orange.opacity(0.18), in: RoundedRectangle(cornerRadius: 4))
                        .foregroundStyle(.orange)
                    Text(modText)
                        .font(.system(size: 10, weight: .semibold, design: .monospaced))
                        .padding(.horizontal, 5)
                        .padding(.vertical, 1)
                        .background(Color.blue.opacity(0.14), in: RoundedRectangle(cornerRadius: 4))
                        .foregroundStyle(.blue)
                    Text(bwText)
                        .font(.system(size: 10, weight: .medium, design: .monospaced))
                        .padding(.horizontal, 5)
                        .padding(.vertical, 1)
                        .background(Color.secondary.opacity(0.14), in: RoundedRectangle(cornerRadius: 4))
                        .foregroundStyle(.secondary)
                }
            }

            HStack(alignment: .firstTextBaseline) {
                Text(freqMHz != nil ? String(format: "%.5f", freqMHz!) : "---.-----")
                    .font(.system(size: 26, weight: .bold, design: .monospaced))
                    .foregroundStyle(isActive ? .primary : .secondary)
                Text("MHz")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.secondary)
                Spacer()
                VStack(alignment: .trailing, spacing: 1) {
                    Text(L10n.fmt("步进 %@", bandStepText))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                    if let ch, (ch.rxCtcssTenths > 0 || ch.txCtcssTenths > 0) {
                        Text(ch.formattedTone)
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                }
            }

            /* 原厂 v8.02.16 经 BLE 实测无 0x02CF 回包，RSSI S 表暂注释留待 F4HWN 固件
            HStack(spacing: 8) {
                ProgressView(value: Double(sMeter), total: 9.0)
                    .tint(sMeter >= 7 ? .green : .blue)
                Text(rssiDbm != nil ? "S\(sMeter) · \(rssiDbm!) dBm" : "S0 · -- dBm")
                    .font(.caption2.bold().monospacedDigit())
                    .foregroundStyle(rssiDbm != nil ? .primary : .secondary)
                    .frame(minWidth: 86, alignment: .trailing)
            }
            */
        }
        .padding(10)
        .background(
            RoundedRectangle(cornerRadius: 10)
                .fill(Color(.tertiarySystemGroupedBackground))
                .overlay(
                    RoundedRectangle(cornerRadius: 10)
                        .stroke(isActive ? Color.blue.opacity(0.45) : Color.clear, lineWidth: 1.5)
                )
        )
    }

    // MARK: - 3. 实时快捷设置与同步
    private var quickControlsCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("实时电台控制", systemImage: "slider.horizontal.3")
                .font(.subheadline.weight(.semibold))

            HStack(spacing: 10) {
                Button {
                    Task { await store.syncTimeAndLocationToRadio() }
                } label: {
                    Label("同步时间与定位", systemImage: "clock.arrow.circlepath")
                        .font(.caption.weight(.medium))
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .disabled(!store.ble.state.isConnected)

                Button(role: .destructive) {
                    Task { try? await store.ble.rebootRadio() }
                } label: {
                    Label("重启电台", systemImage: "power")
                        .font(.caption.weight(.medium))
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .disabled(!store.ble.state.isConnected)
            }
        }
        .padding()
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: - 4. TNC 快捷状态
    private var tncSummaryCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Label("APRS / TNC 快捷状态", systemImage: "dot.radiowaves.up.forward")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Text(store.aprsConfig.fullCallsign)
                    .font(.caption.bold().monospaced())
                    .foregroundStyle(.blue)
            }

            if let latest = store.packets.first(where: { $0.direction != .net }) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(L10n.fmt("最近：%@ (%@)", latest.source, L10n.tr(latest.type.rawValue)))
                        .font(.caption.weight(.semibold))
                    Text(latest.tnc2Line)
                        .font(.caption2.monospaced())
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
            } else {
                Text("尚未收到 APRS 帧（仅通过 BLE 收发 AX.25 数据帧，不含音频链路）")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Button {
                Task { await store.sendPositionBeacon() }
            } label: {
                Label("立即发射位置信标", systemImage: "paperplane.fill")
                    .symbolRenderingMode(.monochrome)
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!store.ble.state.isConnected)
        }
        .padding()
        .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14))
    }
}
