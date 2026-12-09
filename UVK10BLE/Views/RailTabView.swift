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

private struct RailNativeMapView: UIViewRepresentable {
    let trains: [RailTrainFix]
    let revision: Int
    var onSelect: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView(frame: .zero)
        map.delegate = context.coordinator
        map.showsUserLocation = true
        map.pointOfInterestFilter = .excludingAll
        map.isRotateEnabled = false
        map.register(MKMarkerAnnotationView.self, forAnnotationViewWithReuseIdentifier: "RailTrain")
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

        if revision == 1, let first = desired.first {
            let region = MKCoordinateRegion(
                center: first.coordinate, latitudinalMeters: 200_000, longitudinalMeters: 200_000
            )
            map.setRegion(region, animated: false)
        }
    }

    private func desiredGroups(_ fixes: [RailTrainFix]) -> [String: [RailTrainFix]] {
        Dictionary(grouping: fixes, by: { $0.trainNo })
    }

    static func timeText(_ d: Date) -> String {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss"
        return f.string(from: d)
    }

    final class Coordinator: NSObject, MKMapViewDelegate {
        var parent: RailNativeMapView
        init(parent: RailNativeMapView) { self.parent = parent }

        func mapView(_ mapView: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
            guard let train = annotation as? RailTrainAnnotation else { return nil }
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: "RailTrain") as? MKMarkerAnnotationView
                ?? MKMarkerAnnotationView(annotation: annotation, reuseIdentifier: "RailTrain")
            v.annotation = annotation
            v.markerTintColor = .systemRed
            v.glyphText = "列"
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
    private let tabs = ["记录", "RAILMAP"]

    private var trains: [RailTrainFix] {
        store.railRecords.compactMap { rec in
            guard rec.kind == .lbj, let lat = rec.latitude, let lon = rec.longitude else { return nil }
            return RailTrainFix(
                trainNo: rec.trainNo, coordinate: CLLocationCoordinate2D(latitude: lat, longitude: lon),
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
            .navigationTitle("RAIL")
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

    private var railRecordsList: some View {
        Group {
            if store.railRecords.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "train.side.front.car").font(.system(size: 44)).foregroundColor(.secondary)
                    Text("暂无 LBJ/TDCS 记录").foregroundColor(.secondary)
                    Text("连接蓝牙后，解码的列车信息会实时出现").font(.caption).foregroundColor(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                List(store.railRecords) { rec in
                    railRow(rec)
                }
                .listStyle(.plain)
            }
        }
    }

    @ViewBuilder
    private func railRow(_ rec: RailRecord) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Label(rec.kind == .lbj ? "LBJ" : "TDCS", systemImage: rec.kind == .lbj ? "train.side.front.car" : "waveform.path.ecg")
                    .font(.caption.weight(.bold))
                    .foregroundColor(rec.kind == .lbj ? .blue : .purple)
                Spacer()
                Text(RailNativeMapView.timeText(rec.time)).font(.caption2).foregroundColor(.secondary)
                if rec.rssi > -128 { Text("\(rec.rssi)dBm").font(.caption2).foregroundColor(.secondary) }
            }
            HStack(alignment: .firstTextBaseline) {
                Text(rec.trainNo).font(.headline)
                Text(rec.direction).font(.subheadline).foregroundColor(.secondary)
                Spacer()
                if rec.speed != "-" { Text("\(rec.speed) km/h").font(.subheadline) }
            }
            if !rec.routeName.isEmpty || rec.model != "--" {
                HStack(spacing: 8) {
                    if rec.model != "--" { Text(rec.model).font(.caption) }
                    if !rec.routeName.isEmpty { Text(rec.routeName).font(.caption).foregroundColor(.secondary) }
                }
            }
            HStack(spacing: 12) {
                if rec.km != "-" { Text("公里 \(rec.km)").font(.caption2).foregroundColor(.secondary) }
                if !rec.registration.isEmpty { Text("注册 \(rec.registration)").font(.caption2).foregroundColor(.secondary) }
                if rec.latitude != nil { Text("有定位").font(.caption2).foregroundColor(.green) }
            }
        }
        .padding(.vertical, 2)
    }

    @ViewBuilder
    private var railMap: some View {
        ZStack(alignment: .top) {
            RailNativeMapView(trains: trains, revision: store.railMapVersion, onSelect: { selectedTrain = $0 })
                .ignoresSafeArea(edges: .bottom)
            if trains.isEmpty {
                VStack {
                    Text("暂无列车定位（仅 LBJ 详情含经纬度）")
                        .font(.caption).foregroundColor(.secondary)
                        .padding(8).background(.regularMaterial, in: Capsule())
                    Spacer()
                }
                .padding(.top, 12)
            }
            if let sel = selectedTrain {
                VStack {
                    Spacer()
                    HStack {
                        Text("已选：\(sel)").font(.caption)
                        Spacer()
                        Button("关闭") { selectedTrain = nil }.font(.caption)
                    }
                    .padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
                    .padding()
                }
            }
        }
    }
}
