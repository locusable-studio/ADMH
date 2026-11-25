import SwiftUI

@main
struct ADMHApp: App {
    @UIApplicationDelegateAdaptor(Recovery.self) private var recovery
    @AppStorage("memorySetupComplete") private var setupComplete = false
    var body: some Scene { WindowGroup { Group { if setupComplete { Home() } else { SetupFlow() } } } }
}
