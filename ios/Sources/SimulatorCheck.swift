// SPDX-License-Identifier: MIT
#if targetEnvironment(simulator)
import UIKit
import WebKit

extension PhoneBridge {
    // Included only in the Simulator target. Run the actual app under
    // simctl, collect visible WKWebView pages and check the layout bounds.
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard CommandLine.arguments.contains("--check-workbench") else { return }
        Task { @MainActor in
            let docs = FileManager.default.urls(for:.documentDirectory,in:.userDomainMask)[0]
            let base = docs.appendingPathComponent("UI",isDirectory:true)
            do {
                try FileManager.default.createDirectory(at:base, withIntermediateDirectories:true)
                for name in ["radio","mirror","media","channels","reports","satellite","settings"] {
                    let js = """
                    const b = document.querySelector('[data-page="'+name+'"]');
                    if (!b || typeof window.sstv?.PhoneDecoder !== 'function') throw Error('Missing bundle');
                    b.click();
                    await new Promise(resolve=>setTimeout(resolve,350));
                    const nodes = [...document.querySelectorAll('nav button')];
                    const bounds = nodes.map(el=>el.getBoundingClientRect());
                    return [document.body.dataset.page,document.documentElement.scrollWidth,innerWidth,
                            bounds.every(r=>r.width>0 && r.y===bounds[0].y && r.left>=0 && r.right<=innerWidth),
                            document.querySelectorAll('[data-view="'+name+'"]:not(.elsewhere)').length];
                    """
                    let result: Any = try await withCheckedThrowingContinuation { continuation in
                        webView.callAsyncJavaScript(js,arguments:["name":name],in:nil,in:.page) { response in
                            continuation.resume(with:response)
                        }
                    }
                    guard let fields=result as? [Any], fields.count==5, fields[0] as? String == name,
                          let total=fields[1] as? Int, let width=fields[2] as? Int, total<=width+1,
                          fields[3] as? Bool == true, (fields[4] as? Int ?? 0)>0
                    else {throw NSError(domain:"UI",code:1,userInfo:[NSLocalizedDescriptionKey:"\(name) \(String(describing:result))"])}
                    let image=try await webView.takeSnapshot(configuration:nil)
                    guard let png=image.pngData() else {throw CocoaError(.fileWriteUnknown)}
                    try png.write(to:base.appendingPathComponent(name+".png"))
                }
                try Data("OK".utf8).write(to:base.appendingPathComponent("result"),options:.atomic)
            } catch {
                try? Data(String(describing:error).utf8).write(to:base.appendingPathComponent("result"),options:.atomic)
            }
        }
    }
}
#endif
