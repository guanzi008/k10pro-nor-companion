// SPDX-License-Identifier: MIT
import SwiftUI
import WebKit

@main
struct K10ProCompanion: App {
    var body: some Scene {
        WindowGroup { Workbench().background(Color(red: 0.09, green: 0.15, blue: 0.14)) }
    }
}

private struct Workbench: UIViewRepresentable {
    func makeCoordinator() -> PhoneBridge { PhoneBridge() }

    func makeUIView(context: Context) -> WKWebView {
        let controller = WKUserContentController()
        controller.add(context.coordinator, name: "k10Ble")
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.userContentController = controller
        config.setURLSchemeHandler(WorkbenchAssets(), forURLScheme: "k10app")
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = context.coordinator
        view.uiDelegate = context.coordinator
        context.coordinator.web = view
        context.coordinator.observeBackground()
        view.load(URLRequest(url: URL(string: "k10app://workbench/index.html")!))
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {}

    static func dismantleUIView(_ view: WKWebView, coordinator: PhoneBridge) {
        coordinator.disconnect()
        coordinator.cancelOrbitRequest()
        view.configuration.userContentController.removeScriptMessageHandler(forName: "k10Ble")
    }
}

private final class WorkbenchAssets: NSObject, WKURLSchemeHandler {
    private let types = ["/index.html": "text/html", "/app.js": "text/javascript", "/sstv.js": "text/javascript", "/style.css": "text/css"]

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url, url.host == "workbench",
              !url.pathComponents.contains(".."),
              let root = Bundle.main.resourceURL?.appendingPathComponent("Site", isDirectory: true),
              let type = types[url.path],
              let contents = try? Data(contentsOf: root.appendingPathComponent(String(url.path.dropFirst()))) else {
            task.didFailWithError(URLError(.fileDoesNotExist))
            return
        }
        task.didReceive(URLResponse(url: url, mimeType: type, expectedContentLength: contents.count, textEncodingName: type.hasPrefix("text/") ? "utf-8" : nil))
        task.didReceive(contents)
        task.didFinish()
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {}
}
