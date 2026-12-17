import SwiftUI

/// Detail view for one merged rail record.  The layout mirrors the TNC
/// record header: title + train number + type + time on top, large speed on
/// the right, formatted fields below.  Coordinates are never printed as
/// numbers; a located train gets a location button that jumps to the map.
struct RailDetailView: View {
    let rec: RailRecord
    var onLocate: (RailRecord) -> Void

    @Environment(\.dismiss) private var dismiss

    private static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy/MM/dd HH:mm:ss"
        return f
    }()

    private var title: String {
        rec.kind == .lbj ? "列车接近预警" : "车次号校核"
    }

    private var located: Bool {
        rec.latitude != nil && rec.longitude != nil
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                header
                Divider()
                fields
                if located {
                    Button {
                        onLocate(rec)
                        dismiss()
                    } label: {
                        HStack {
                            Image(systemName: "location.fill")
                            Text("已定位 · 点击在地图显示")
                            Spacer()
                            Image(systemName: "chevron.right")
                        }
                        .padding(12)
                        .background(Color.green.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
                    }
                    .buttonStyle(.plain)
                }
                if !rec.rawPages.isEmpty {
                    Divider()
                    VStack(alignment: .leading, spacing: 6) {
                        Text("原始页 (\(rec.rawPages.count))")
                            .font(.caption.weight(.bold)).foregroundColor(.secondary)
                        ForEach(Array(rec.rawPages.enumerated()), id: \.offset) { _, page in
                            Text(page)
                                .font(.caption2.monospaced())
                                .textSelection(.enabled)
                                .foregroundColor(.secondary)
                        }
                    }
                }
            }
            .padding()
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }

    private var header: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(rec.kind == .lbj ? .blue : .purple)
                    if rec.kind == .lbj && rec.direction != "--" {
                        Text(rec.direction)
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(.secondary)
                    }
                    if rec.testFrame { Text("TEST").font(.caption2).foregroundColor(.orange) }
                }
                Text(rec.displayTrain)
                    .font(.subheadline.weight(.semibold).monospaced())
                if !rec.trainType.isEmpty {
                    Text(rec.trainType)
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.secondary)
                }
            }
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 2) {
                Text(Self.timeFormatter.string(from: rec.time))
                    .font(.caption.monospacedDigit())
                    .foregroundColor(.secondary)
                if rec.speed != "-" {
                    HStack(alignment: .firstTextBaseline, spacing: 2) {
                        Text(rec.speed)
                            .font(.system(size: 44, weight: .semibold, design: .rounded))
                        Text("km/h")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                }
                if rec.rssi > -128 {
                    Text("\(rec.rssi) dBm")
                        .font(.caption2.monospacedDigit())
                        .foregroundColor(.secondary)
                }
            }
        }
    }

    @ViewBuilder
    private var fields: some View {
        if rec.kind == .tdcs {
            row("信号", rec.sig)
            row("信号类型", rec.sigType)
            row("本务/补机", rec.crew)
            row("车次种类", rec.trainClass.isEmpty ? "--" : rec.trainClass)
            row("车次", rec.paddedTrainNumber)
            row("车型", rec.locoType)
            row("机车号", rec.locoNo > 0 ? String(rec.locoNo) : "--")
            row("公里标", rec.kmPost)
            row("总重", rec.weight > 0 ? "\(rec.weight) t" : "--")
            row("计长", rec.length10 > 0 ? String(format: "%.1f", Double(rec.length10) / 10.0) : "--")
            row("辆数", rec.cars > 0 ? String(rec.cars) : "--")
            row("车站", "\(rec.station)\(rec.stationExt > 0 ? " / ext \(rec.stationExt)" : "")")
            row("区间", String(rec.section))
            row("线路", String(rec.routeCode))
            row("司机", rec.driver == "0" ? "--" :
                "\(rec.driver)\(rec.driverExt > 0 ? " / ext \(rec.driverExt)" : "")")
            row("状态", (rec.testFrame ? "TEST" : "ok") + " / CRC ok")
        } else {
            row("车次前缀", rec.trainPrefix.isEmpty ? "--" : rec.trainPrefix)
            row("方向", rec.direction)
            row("公里标", rec.km)
            row("车型", rec.model)
            row("车号", rec.registration.isEmpty ? "--" : rec.registration)
            row("线路", rec.routeName.isEmpty ? "--" : rec.routeName)
            row("报文", rec.hasDetail ? "详情" : (rec.hasShort ? "短报文" : "--"))
        }
        row("接收时间", Self.timeFormatter.string(from: rec.time))
    }

    private func row(_ key: String, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Text(key).font(.caption).foregroundColor(.secondary)
            Spacer()
            Text(value.isEmpty ? "--" : value)
                .font(.subheadline.monospaced())
                .multilineTextAlignment(.trailing)
        }
        .padding(.vertical, 2)
    }
}
