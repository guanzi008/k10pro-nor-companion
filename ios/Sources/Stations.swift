// SPDX-License-Identifier: MIT
import Foundation
import MapKit
import Network
import WebKit

/// APRS-IS is a separate, user-initiated station subscription. The radio
/// transport always stays on the device. No USB data is sent over IP.
final class Stations {
    private var socket: NWConnection?
    private var pending = Data()
    private var timeout: DispatchWorkItem?
    var output: (([String:Any]) -> Void)?

    func close(_ reason: String? = nil) {
        timeout?.cancel()
        timeout = nil
        socket?.stateUpdateHandler = nil
        socket?.cancel()
        socket = nil
        pending.removeAll()
        if let reason { output?(["state":reason, "online":false]) }
    }

    func connect(_ req: [String:Any]) {
        close()
        guard let call = req["call"] as? String,
              call.range(of:"^[A-Z0-9]{1,6}(-([0-9]|1[0-5]))?$",options:.regularExpression) != nil,
              let host = req["host"] as? String,
              ["rotate.aprs2.net","asia.aprs2.net","euro.aprs2.net","noam.aprs2.net"].contains(host),
              let lat = req["lat"] as? Double, abs(lat) <= 90,
              let lon = req["lon"] as? Double, abs(lon) <= 180,
              let radius = req["radius"] as? Int, (1...500).contains(radius)
        else { close("呼号、中心点或半径无效"); return }
        let client = NWConnection(host:NWEndpoint.Host(host),port:14580,using:.tcp)
        socket = client
        let login = "user \(call) pass -1 vers K10Pro-iOS 0.5 filter r/\(lat)/\(lon)/\(radius)\r\n"
        let wait = DispatchWorkItem { [weak self,weak client] in
            if let self, let client, self.socket === client { self.close("连接超时，请检查网络") }
        }
        timeout = wait
        DispatchQueue.main.asyncAfter(deadline:.now()+15,execute:wait)
        client.stateUpdateHandler = { [weak self, weak client] state in
            guard let self, let client, self.socket === client else {return}
            switch state {
            case .ready:
                client.send(content: Data(login.utf8),completion:.contentProcessed { [weak self, weak client] error in
                    guard let self, let client, self.socket === client else { return }
                    if error != nil {self.close("订阅失败");return}
                    self.receive(client)
                })
            case .failed, .cancelled: self.close("已断开 APRS-IS")
            default: break
            }
        }
        client.start(queue:.main)
    }

    private func receive(_ client: NWConnection) {
        client.receive(minimumIncompleteLength:1,maximumLength:8192) { [weak self,weak client] data,_,done,error in
            guard let self, let client, self.socket === client else {return}
            if let data {
                self.pending.append(data)
                while let end = self.pending.firstIndex(of:10) {
                    let line = String(decoding:self.pending[..<end],as:UTF8.self)
                        .trimmingCharacters(in:.newlines)
                    self.pending.removeSubrange(...end)
                    if line.hasPrefix("# logresp") {
                        self.timeout?.cancel()
                        self.output?(["online":true,"state":"已连接 APRS-IS · 只接收"])
                    } else if !line.hasPrefix("#") && !line.isEmpty && line.utf8.count <= 1024 {
                        self.output?(["line":line])
                    }
                }
                if self.pending.count>2048 { self.close("上报数据格式无效");return }
            }
            if done || error != nil {self.close("已断开 APRS-IS");return}
            self.receive(client)
        }
    }

    func present(_ entries:[[String:Any]], from web: WKWebView) {
        guard let root=web.window?.rootViewController, root.presentedViewController==nil else {return}
        let pins:[MKPointAnnotation]=entries.prefix(300).compactMap{ entry in
            guard let lat=entry["lat"] as? Double, let lon=entry["lon"] as? Double,
                  let name=entry["name"] as? String, abs(lat)<=90,abs(lon)<=180 else { return nil }
            let pin=MKPointAnnotation()
            pin.title=name
            pin.subtitle=entry["note"] as? String
            pin.coordinate=CLLocationCoordinate2D(latitude:lat,longitude:lon)
            return pin
        }
        guard !pins.isEmpty else {return}
        let vc=StationMap()
        vc.pins=pins
        root.present(UINavigationController(rootViewController:vc),animated:true)
    }
}

private final class StationMap: UIViewController {
    var pins=[MKPointAnnotation]()
    private let map=MKMapView()
    override func loadView() {view=map}
    override func viewDidLoad() {
        super.viewDidLoad()
        title="台站地图 · \(pins.count)"
        navigationItem.rightBarButtonItem=UIBarButtonItem(barButtonSystemItem:.done,target:self,action:#selector(finish))
        navigationItem.leftBarButtonItem=UIBarButtonItem(title:"全部",style:.plain,target:self,action:#selector(fit))
        map.addAnnotations(pins)
    }
    override func viewDidAppear(_ animated:Bool) {super.viewDidAppear(animated);fit()}
    @objc private func fit() {
        if pins.count==1 {
            map.setRegion(MKCoordinateRegion(center:pins[0].coordinate,latitudinalMeters:20000,longitudinalMeters:20000),animated:false)
        } else {map.showAnnotations(pins,animated:false)}
    }
    @objc private func finish() {dismiss(animated:true)}
}
