import SwiftUI
import MapKit
import UIKit

// MARK: - Train annotation / trail

private final class RailTrainAnnotation: NSObject, MKAnnotation {
    let trainNo: String
    @objc dynamic var coordinate: CLLocationCoordinate2D
    let title: String?
    let subtitle: String?

    init(trainNo: String, coordinate: CLLocationCoordinate2D, subtitle: String) {
        self.trainNo = trainNo
        self.coordinate = coordinate
        self.title = trainNo
        self.subtitle = subtitle
        super.init()
    }
}

/// One train's newest fix plus its time-ordered trail (WGS-84, converted to
/// GCJ-02 for Apple Maps at render time).  Only LBJ detail pages carry lat/lon.
private struct RailTrainFix {
    let trainNo: String
    let coordinate: CLLocationCoordinate2D   // WGS-84
    let time: Date
    let model: String
}

private struct RailMapCenter: Equatable {
    let lat: Double
    let lon: Double
}

private struct RailField: Identifiable {
    let key: String
    let value: String
    var id: String { key }
}

private struct RailNativeMapView: UIViewRepresentable {
    let trains: [RailTrainFix]
    let revision: Int
    let centerRequest: RailMapCenter?
    var onSelect: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView(frame: .zero)
        map.delegate = context.coordinator
        map.showsUserLocation = true
        map.pointOfInterestFilter = .excludingAll
        map.isRotateEnabled = false
        map.register(MKAnnotationView.self, forAnnotationViewWithReuseIdentifier: "RailTrain")
        // APRS-style close-in view instead of the old 200 km one-shot region.
        let center = ChinaGeo.wgs2gcj(CLLocationCoordinate2D(latitude: 35, longitude: 105))
        map.setRegion(MKCoordinateRegion(center: center, span: MKCoordinateSpan(latitudeDelta: 0.4, longitudeDelta: 0.4)), animated: false)
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        let ctx = context.coordinator
        ctx.parent = self

        // Train annotations: one per train, newest fix.
        let desired = Dictionary(grouping: trains, by: { $0.trainNo })
            .compactMap { (key, fixes) -> RailTrainAnnotation? in
                guard let newest = fixes.max(by: { $0.time < $1.time }) else { return nil }
                let c = ChinaGeo.wgs2gcj(newest.coordinate)
                return RailTrainAnnotation(
                    trainNo: key, coordinate: c,
                    subtitle: "\(newest.model) · \(Self.timeText(newest.time))"
                )
            }
        let desiredIds = Set(desired.map { $0.trainNo })
        let existing = Array(map.annotations.compactMap { $0 as? RailTrainAnnotation })
        let existingIds = Set(existing.map { $0.trainNo })

        var toRemove: [MKAnnotation] = []
        for a in existing where !desiredIds.contains(a.trainNo) { toRemove.append(a) }
        if !toRemove.isEmpty { map.removeAnnotations(toRemove) }

        for ann in desired where !existingIds.contains(ann.trainNo) {
            map.addAnnotation(ann)
        }
        for ann in desired {
            if let old = existing.first(where: { $0.trainNo == ann.trainNo }) {
                UIView.animate(withDuration: 0.25) { old.coordinate = ann.coordinate }
            }
        }

        // Trails: one polyline per train, oldest -> newest, GCJ-02.
        map.removeOverlays(map.overlays)
        for (trainNo, fixes) in desiredGroups(trains) {
            let sorted = fixes.sorted { $0.time < $1.time }
            guard sorted.count >= 2 else { continue }
            var coords = sorted.map { ChinaGeo.wgs2gcj($0.coordinate) }
            let poly = MKPolyline(coordinates: &coords, count: coords.count)
            poly.title = trainNo
            map.addOverlay(poly)
        }

        // Recenter on an explicit locate request, or on the phone / first
        // train while the user has not moved the map themselves.
        if let req = centerRequest, req != ctx.lastCenterRequest {
            ctx.lastCenterRequest = req
            ctx.userMoved = false
            let c = ChinaGeo.wgs2gcj(CLLocationCoordinate2D(latitude: req.lat, longitude: req.lon))
            ctx.programmatic = true
            map.setRegion(MKCoordinateRegion(center: c, span: Self.closeSpan), animated: false)
            ctx.programmatic = false
        } else if !ctx.userMoved {
            let target: CLLocationCoordinate2D? =
                map.userLocation.location.map { ChinaGeo.wgs2gcj($0.coordinate) }
                ?? desired.first?.coordinate
            if let c = target {
                ctx.programmatic = true
                map.setRegion(MKCoordinateRegion(center: c, span: Self.closeSpan), animated: false)
                ctx.programmatic = false
            }
        }
    }

    private static let closeSpan = MKCoordinateSpan(latitudeDelta: 0.4, longitudeDelta: 0.4)

    private func desiredGroups(_ fixes: [RailTrainFix]) -> [String: [RailTrainFix]] {
        Dictionary(grouping: fixes, by: { $0.trainNo })
    }

    static func timeText(_ d: Date) -> String {
        let f = DateFormatter()
        f.dateFormat = "yyyy/MM/dd HH:mm:ss"
        return f.string(from: d)
    }

    /// White rounded badge with the train number inside (no emoji).
    static func trainImage(trainNo: String) -> UIImage {
        let font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        let text = trainNo as NSString
        let textSize = text.size(withAttributes: [.font: font])
        let w = max(44, textSize.width + 16)
        let h: CGFloat = 24
        let size = CGSize(width: w, height: h)
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { _ in
            let rect = CGRect(origin: .zero, size: size).insetBy(dx: 1, dy: 1)
            let path = UIBezierPath(roundedRect: rect, cornerRadius: 8)
            UIColor.white.setFill()
            path.fill()
            UIColor.systemGray3.setStroke()
            path.lineWidth = 1
            path.stroke()
            text.draw(at: CGPoint(x: (w - textSize.width) / 2,
                                  y: (h - textSize.height) / 2),
                      withAttributes: [
                        .font: font,
                        .foregroundColor: UIColor.label,
                      ])
        }
    }

    final class Coordinator: NSObject, MKMapViewDelegate {
        var parent: RailNativeMapView
        var userMoved = false
        var programmatic = false
        var lastCenterRequest: RailMapCenter?

        init(parent: RailNativeMapView) { self.parent = parent }

        func mapView(_ mapView: MKMapView, regionWillChangeAnimated animated: Bool) {
            if !programmatic { userMoved = true }
        }

        func mapView(_ mapView: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
            guard let train = annotation as? RailTrainAnnotation else { return nil }
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: "RailTrain")
                ?? MKAnnotationView(annotation: annotation, reuseIdentifier: "RailTrain")
            v.annotation = annotation
            v.image = RailNativeMapView.trainImage(trainNo: train.trainNo)
            v.centerOffset = CGPoint(x: 0, y: -12)
            v.canShowCallout = true
            return v
        }

        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let poly = overlay as? MKPolyline {
                let r = MKPolylineRenderer(polyline: poly)
                r.strokeColor = UIColor.systemBlue.withAlphaComponent(0.7)
                r.lineWidth = 2
                return r
            }
            return MKOverlayRenderer(overlay: overlay)
        }

        func mapView(_ mapView: MKMapView, didSelect view: MKAnnotationView) {
            guard let train = view.annotation as? RailTrainAnnotation else { return }
            parent.onSelect(train.trainNo)
        }
    }
}

// MARK: - Main view

struct RailTabView: View {
    @EnvironmentObject var store: RadioStore
    @State private var subTab: String = "记录"
    @State private var selectedTrain: String? = nil
    @State private var mapCenterRequest: RailMapCenter? = nil
    private let tabs = ["记录", "地图"]

    private var trains: [RailTrainFix] {
        store.railRecords.compactMap { rec in
            guard rec.kind == .lbj, let lat = rec.latitude, let lon = rec.longitude else { return nil }
            return RailTrainFix(
                trainNo: rec.displayTrain,
                coordinate: CLLocationCoordinate2D(latitude: lat, longitude: lon),
                time: rec.time, model: rec.model
            )
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("Rail 子视图", selection: $subTab) {
                    ForEach(tabs, id: \.self) { Text(LocalizedStringKey($0)) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal)

                if subTab == "记录" {
                    railRecordsList
                } else {
                    railMap
                }
            }
            .navigationTitle("列车接近预警|车次号校核")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Text(store.railConnected ? "●" : "○")
                        .foregroundColor(store.railConnected ? .green : .secondary)
                }
            }
            .onAppear { store.startRailPolling() }
            .onDisappear { store.stopRailPolling() }
        }
    }

    private func jumpToMap(_ rec: RailRecord) {
        guard let lat = rec.latitude, let lon = rec.longitude else { return }
        mapCenterRequest = RailMapCenter(lat: lat, lon: lon)
        selectedTrain = rec.displayTrain
        subTab = "地图"
    }

    private var railRecordsList: some View {
        Group {
            if store.railRecords.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "train.side.front.car").font(.system(size: 44)).foregroundColor(.secondary)
                    Text("暂无列车接近预警/车次号校核记录").foregroundColor(.secondary)
                    Text("连接蓝牙后，解码的列车信息会实时出现").font(.caption).foregroundColor(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                List(store.railRecords) { rec in
                    if rec.kind == .lbj, rec.latitude != nil, rec.longitude != nil {
                        Button { jumpToMap(rec) } label: { railRow(rec) }
                            .buttonStyle(.plain)
                    } else {
                        railRow(rec)
                    }
                }
                .listStyle(.plain)
            }
        }
    }

    @ViewBuilder
    private func railRow(_ rec: RailRecord) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Label(rec.kind == .lbj ? "列车接近预警" : "车次号校核",
                      systemImage: rec.kind == .lbj ? "train.side.front.car" : "waveform.path.ecg")
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(rec.kind == .lbj ? .blue : .purple)
                if rec.quality == 1 {
                    Text("低质量").font(.caption2.weight(.semibold)).foregroundColor(.orange)
                } else if rec.quality == 2 {
                    Text("仅原始").font(.caption2.weight(.semibold)).foregroundColor(.orange)
                }
                Spacer(minLength: 4)
                Text(RailNativeMapView.timeText(rec.time))
                    .font(.caption2.monospacedDigit()).foregroundColor(.secondary)
                if rec.rssi > -128 {
                    Text("\(rec.rssi)dBm").font(.caption2).foregroundColor(.secondary)
                }
            }
            HStack(spacing: 6) {
                Text(rec.displayTrain)
                    .font(.subheadline.weight(.semibold).monospaced())
                if rec.kind == .lbj && rec.direction != "--" {
                    Text(rec.direction).font(.subheadline.weight(.semibold)).foregroundColor(.secondary)
                }
                if !rec.trainType.isEmpty {
                    Text(rec.trainType).font(.subheadline.weight(.semibold)).foregroundColor(.secondary)
                }
                if rec.speed != "-" {
                    Text("\(rec.speed) km/h").font(.subheadline.weight(.semibold)).foregroundColor(.secondary)
                }
                if rec.kind == .lbj && rec.latitude != nil && rec.longitude != nil {
                    Image(systemName: "location.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.green)
                }
                Spacer(minLength: 0)
            }
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())],
                      alignment: .leading, spacing: 3) {
                ForEach(railFields(rec)) { field in
                    HStack(spacing: 4) {
                        Text(field.key).font(.caption2).foregroundColor(.secondary)
                        Spacer(minLength: 2)
                        Text(field.value.isEmpty ? "--" : field.value)
                            .font(.caption.weight(.semibold))
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                }
            }
            if !rec.rawBlocks.isEmpty {
                VStack(alignment: .leading, spacing: 2) {
                    Text("原始").font(.caption2).foregroundColor(.secondary)
                    ForEach(rec.rawBlocks, id: \.self) { page in
                        Text(page)
                            .font(.caption2.monospaced())
                            .foregroundColor(.secondary)
                            .textSelection(.enabled)
                    }
                }
            }
        }
        .padding(.vertical, 4)
    }

    private func railFields(_ rec: RailRecord) -> [RailField] {
        if rec.kind == .tdcs {
            return [
                RailField(key: "信号", value: rec.sig), RailField(key: "信号类型", value: rec.sigType),
                RailField(key: "本务/补机", value: rec.crew), RailField(key: "车次种类", value: rec.trainClass.isEmpty ? "--" : rec.trainClass),
                RailField(key: "车次", value: rec.paddedTrainNumber), RailField(key: "车型", value: rec.locoType),
                RailField(key: "机车号", value: rec.locoNo > 0 ? String(rec.locoNo) : "--"),
                RailField(key: "公里标", value: rec.kmPost),
                RailField(key: "总重", value: rec.weight > 0 ? "\(rec.weight)t" : "--"),
                RailField(key: "计长", value: rec.length10 > 0 ? String(format: "%.1f", Double(rec.length10) / 10.0) : "--"),
                RailField(key: "辆数", value: rec.cars > 0 ? String(rec.cars) : "--"),
                RailField(key: "车站", value: "\(rec.station)\(rec.stationExt > 0 ? "/\(rec.stationExt)" : "")"),
                RailField(key: "区间", value: String(rec.section)), RailField(key: "线路", value: String(rec.routeCode)),
                RailField(key: "司机", value: rec.driver == "0" ? "--" : rec.driver),
                RailField(key: "状态", value: rec.testFrame ? "TEST/CRC ok" : "ok/CRC ok"),
            ]
        }
        return [
            RailField(key: "方向", value: rec.direction), RailField(key: "前缀", value: rec.trainPrefix.isEmpty ? "--" : rec.trainPrefix),
            RailField(key: "车型", value: rec.model), RailField(key: "车号", value: rec.registration.isEmpty ? "--" : rec.registration),
            RailField(key: "线路", value: rec.routeName.isEmpty ? "--" : rec.routeName),
            RailField(key: "公里标", value: rec.km),
            RailField(key: "报文", value: rec.hasDetail && rec.hasShort ? "短报文+详情" :
                        (rec.hasDetail ? "详情" : (rec.hasShort ? "短报文" : "--"))),
        ]
    }

    @ViewBuilder
    private var railMap: some View {
        // The banner is a sibling below the map, never an overlay on top of
        // the gesture area (the old ZStack hid it behind the map zoom).
        VStack(spacing: 0) {
            ZStack(alignment: .top) {
                RailNativeMapView(
                    trains: trains,
                    revision: store.railMapVersion,
                    centerRequest: mapCenterRequest,
                    onSelect: { selectedTrain = $0 }
                )
                if trains.isEmpty {
                    Text("暂无列车定位（仅列车接近预警详情含经纬度）")
                        .font(.caption).foregroundColor(.secondary)
                        .padding(8).background(.regularMaterial, in: Capsule())
                        .padding(.top, 12)
                }
            }
            if let sel = selectedTrain {
                HStack {
                    Text("已选：\(sel)").font(.caption)
                    Spacer()
                    Button("关闭") { selectedTrain = nil }.font(.caption)
                }
                .padding(12)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
                .padding(.horizontal)
                .padding(.bottom, 8)
            }
        }
    }
}
