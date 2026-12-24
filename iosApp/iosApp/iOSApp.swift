import SwiftUI

@main
struct iOSApp: App {
	init() {
		AppCheckSetup.configure()
	}

	var body: some Scene {
		WindowGroup {
			ContentView()
		}
	}
}
