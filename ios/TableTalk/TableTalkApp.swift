import SwiftUI

@main
struct TableTalkApp: App {
    @StateObject private var viewModel = TableTalkViewModel()

    var body: some Scene {
        WindowGroup {
            ContentView(viewModel: viewModel)
        }
    }
}
