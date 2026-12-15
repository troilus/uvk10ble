import SwiftUI
import CoreBluetooth

struct BleConnectSheet: View {
    @ObservedObject var ble: K10BleManager
    let onHandshake: () -> Void
    let onClose: () -> Void

    var body: some View {
        NavigationStack {
            List {
                // 当前连接状态
                Section("连接状态") {
                    HStack(spacing: 12) {
                        Circle()
                            .fill(statusColor)
                            .frame(width: 10, height: 10)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(ble.state.displayText)
                                .font(.headline)
                            if ble.state.isConnected {
                                Text(L10n.fmt("固件：%@ · MTU %d B", ble.firmwareVersion.isEmpty ? L10n.tr("已连 · 正在握手…") : ble.firmwareVersion, ble.mtuSize))
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                Text(ble.dialect.label)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                        if ble.state.isConnected {
                            Button("断开", role: .destructive) {
                                ble.disconnect()
                            }
                            .buttonStyle(.bordered)
                        } else if case .connecting = ble.state {
                            Button("取消") {
                                ble.disconnect()
                            }
                            .buttonStyle(.bordered)
                        }
                    }

                    if ble.state.isConnected {
                        Button {
                            ble.stopScan()
                            onClose()
                        } label: {
                            Label("完成并返回主界面", systemImage: "checkmark.circle.fill")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)
                        .foregroundStyle(.white)
                        .tint(.green)

                        Button {
                            onHandshake()
                        } label: {
                            Label("重新握手并同步 RTC / 手机定位", systemImage: "arrow.triangle.2.circlepath")
                        }
                    }
                }

                // 自动重连设置
                Section {
                    Toggle("启动时自动重连上次电台", isOn: $ble.autoReconnect)
                    if ble.hasSavedDevice {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("已记住设备")
                                    .font(.subheadline)
                                Text(ble.lastDeviceName.isEmpty ? ble.lastDeviceUUIDString.prefix(13).description : ble.lastDeviceName)
                                    .font(.caption.monospaced())
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            if !ble.state.isConnected {
                                Button("重连") {
                                    ble.attemptAutoReconnect()
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                            Button("忘记", role: .destructive) {
                                ble.forgetSavedDevice()
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                        }
                    }
                } header: {
                    Text("自动连接")
                }

                // 固件协议模式
                Section {
                    Picker("固件协议", selection: $ble.firmwareProfile) {
                        ForEach(K10FirmwareProfile.allCases) { p in
                            Text(LocalizedStringKey(p.rawValue)).tag(p)
                        }
                    }
                    if !ble.firmwareProfile.isSupportedNow {
                        Label("当前版本优先完整支持原厂固件 (v8.02.x)，移植固件适配将在后续版本加入。", systemImage: "info.circle")
                            .font(.caption)
                            .foregroundStyle(.orange)
                    }
                    Toggle("显示附近全部 BLE 设备", isOn: $ble.showAllBleDevices)
                } header: {
                    Text("协议与过滤")
                } footer: {
                    Text("通信仅使用标准蓝牙串口透传通道，自动忽略固件升级服务。\nK5V1 / K1 / K5V3 接 K 头蓝牙适配器（BF_Writer 等）时，适配器模块串口 AE10 连接时自动写 38400，电台 SERVICE → KENSPD 保持 38400（默认）即可；有线 K 头写频线同为 38400。")
                }

                // 扫描列表
                Section("附近设备") {
                    if ble.discoveredDevices.isEmpty {
                        HStack {
                            if case .scanning = ble.state {
                                ProgressView()
                                    .padding(.trailing, 6)
                                Text("正在搜索 UV-K10Pro / K8 / K 头蓝牙适配器…")
                                    .foregroundStyle(.secondary)
                            } else {
                                Text("点击右上角“扫描”查找附近电台（请确认电台蓝牙已开启）")
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    } else {
                        ForEach(ble.discoveredDevices) { dev in
                            Button {
                                ble.connect(deviceId: dev.id)
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(dev.name)
                                            .font(.body.weight(.medium))
                                            .foregroundStyle(.primary)
                                        Text(dev.id.uuidString.prefix(13) + "…")
                                            .font(.caption2.monospaced())
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Text("\(dev.rssi) dBm")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(dev.rssi > -75 ? .green : .secondary)
                                    Image(systemName: "chevron.right")
                                        .font(.caption)
                                        .foregroundStyle(.tertiary)
                                }
                            }
                        }
                    }
                }

                if ble.rxByteCount > 0 || ble.txByteCount > 0 {
                    Section("链路统计") {
                        LabeledContent("已发送", value: "\(ble.txByteCount) B")
                        LabeledContent("已接收", value: "\(ble.rxByteCount) B")
                    }
                }

                if !ble.recentLogs.isEmpty {
                    Section("连接诊断日志") {
                        ForEach(ble.recentLogs.suffix(6).reversed(), id: \.self) { line in
                            Text(line)
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .navigationTitle("BLE 连接设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") {
                        ble.stopScan()
                        onClose()
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if case .scanning = ble.state {
                        Button("停止") { ble.stopScan() }
                    } else {
                        Button("扫描") { ble.startScan() }
                    }
                }
            }
        }
    }

    private var statusColor: Color {
        switch ble.state {
        case .connected: return .green
        case .scanning, .connecting: return .blue
        case .error: return .red
        case .idle: return .gray
        }
    }
}
