import SwiftUI

/// 独立管理 BLE 连接弹窗的开关，避免 RadioStore 高频日志/遥测刷新干扰 TabView 上的 sheet 关闭
@MainActor
final class BleSheetRouter: ObservableObject {
    @Published var isPresented: Bool = false
}

@main
struct UVK10BLEApp: App {
    @StateObject private var store = RadioStore()
    @StateObject private var loc = LocalizationManager.shared

    var body: some Scene {
        WindowGroup {
            MainTabView(store: store, bleRouter: store.bleSheetRouter, loc: loc)
                .environmentObject(store)
                .environmentObject(loc)
                .environment(\.locale, loc.locale)
        }
    }
}

enum AppTab: Int, Hashable {
    case map = 0
    case satellite = 1
    case radio = 2
    case channels = 3
    case settings = 4
    case rail = 5
}

struct MainTabView: View {
    let store: RadioStore
    @ObservedObject var bleRouter: BleSheetRouter
    @ObservedObject var loc: LocalizationManager
    @State private var selectedTab: AppTab = .radio

    var body: some View {
        ZStack {
            TabView(selection: $selectedTab) {
                // 1. 地图 (APRS：地图 / Monitor / 消息 / TNC)
                MapAprsTabView()
                    .tabItem {
                        Label("地图", systemImage: "map.fill")
                    }
                    .tag(AppTab.map)

                // 2. 卫星
                SatelliteTabView()
                    .tabItem {
                        Label {
                            Text("卫星")
                        } icon: {
                            Image("TabSatellite")
                        }
                    }
                    .tag(AppTab.satellite)

                // 3. 电台主页（手台图标，不包含频谱显示）
                RadioHomeTabView()
                    .tabItem {
                        Label {
                            Text("电台")
                        } icon: {
                            Image("TabRadio")
                        }
                    }
                    .tag(AppTab.radio)

                // 4. 频道设置（独立写频标签）
                ChannelsTabView()
                    .tabItem {
                        Label("频道", systemImage: "list.number")
                    }
                    .tag(AppTab.channels)

                // 5. 电台设置页（独立写设置标签 + BLE 连接设置入口）
                SettingsTabView()
                    .tabItem {
                        Label("设置", systemImage: "gearshape.fill")
                    }
                    .tag(AppTab.settings)

                // 6. 列车接近预警 / 车次号校核（LBJ/TDCS 解码 + 列车位置地图）
                RailTabView()
                    .tabItem {
                        Label("列车接近预警|车次号校核", systemImage: "train.side.front.car")
                    }
                    .tag(AppTab.rail)
            }
            .id(loc.language)
        }
        .task {
            store.startUp()
        }
        .sheet(isPresented: $bleRouter.isPresented) {
            BleConnectSheet(
                ble: store.ble,
                onHandshake: {
                    Task { await store.performHandshakeAndSync() }
                },
                onClose: {
                    bleRouter.isPresented = false
                }
            )
            .environment(\.locale, loc.locale)
        }
    }
}
