// SPDX-License-Identifier: MIT
import CoreBluetooth
import UIKit
import WebKit

final class PhoneBridge: NSObject, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate,
                        CBCentralManagerDelegate, CBPeripheralDelegate {
    private let service = CBUUID(string: "FF12")
    private let writeUUID = CBUUID(string: "FFF2")
    private let notifyUUID = CBUUID(string: "FFF3")
    private lazy var central = CBCentralManager(delegate: self, queue: .main)
    private let sensors = NavigationSensors()
    private let mic = WiredMic()
    private let stations = Stations()
    private var usb: USBLink?
    private var lastRadio: CBPeripheral?
    private var session: String?
    private var connectId: Int?
    private var pendingWrite: Int?
    private var unsent = Data()
    private var radio: CBPeripheral?
    private var tx: CBCharacteristic?
    private var rx: CBCharacteristic?
    private var choices = [UUID: (CBPeripheral, String)]()
    private var startedScan = false
    private var chooser: UIAlertController?
    private var mediaFile: PendingMedia?
    private var orbitTask: URLSessionDataTask?
    private var backgroundObserver: NSObjectProtocol?
    weak var web: WKWebView?

    private struct PendingMedia {
        let id: Int
        let url: URL
        let length: Int
        let archive: Bool
        var data = Data()
    }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, message.frameInfo.request.url?.scheme == "k10app",
              message.frameInfo.request.url?.host == "workbench",
              let request = message.body as? [String: Any], let action = request["action"] as? String else { return }
        if action == "aprs-connect" { stations.connect(request); return }
        if action == "aprs-close" { stations.close("已停止订阅"); return }
        if action == "map" {
            if let web, let pins=request["stations"] as? [[String:Any]] {stations.present(pins,from:web)}
            return
        }
        if action == "phone-fix" { sensors.locate(); return }
        if action == "pointing" { sensors.point(request["enabled"] as? Bool == true, rear:request["rear"] as? Bool == true); return }
        if action.hasPrefix("file-") { acceptMedia(action, request); return }
        if action == "orbit-fetch" { requestOrbit(request); return }
        guard let token = request["session"] as? String, !token.isEmpty, token.count <= 64 else { return }
        if action == "disconnect", session == token { disconnect(); return }
        guard let id = request["id"] as? Int, id > 0 else { return }
        switch action {
        case "connect" where session == nil:
            session = token
            connectId = id
            if request["transport"] as? String == "serial" {
                let link = USBLink()
                usb = link
                link.start { [weak self] event in
                    guard let self, self.session == token, self.usb === link else { return }
                    switch event {
                    case .ready:
                        self.connectId = nil
                        self.emit(["id": id])
                    case .data(let bytes): self.emit(["data": bytes.base64EncodedString()])
                    case .failed(let reason): self.fail(reason)
                    }
                }
                return
            }
            if request["reconnect"] as? Bool == true {
                guard let lastRadio, central.state == .poweredOn else { fail("上次连接的手台不可用");return }
                radio=lastRadio
                lastRadio.delegate=self
                central.connect(lastRadio)
            } else if central.state == .poweredOn { scan() }
            else if central.state != .unknown && central.state != .resetting { fail("请开启蓝牙并允许工作台访问") }
        case "mic-authorize" where session == token && connectId == nil:
            mic.authorize { [weak self] reason in
                guard let self, self.session == token else { return }
                if let reason { self.emit(["id":id,"error":reason]) }
                else { self.emit(["id":id]) }
            }
        case "mic-start" where session == token && connectId == nil:
            if let error = mic.start() { emit(["id":id,"error":error]) }
            else { emit(["id":id]) }
        case "mic-gate" where session == token && connectId == nil:
            if mic.gate() { emit(["id":id]) }
            else { mic.stop(); emit(["id":id,"error":"送话线路已断开"]) }
        case "mic-stop" where session == token:
            mic.stop()
            emit(["id":id])
        case "write" where session == token && connectId == nil:
            if let usb {
                guard let value = request["data"] as? String, let chunk = Data(base64Encoded: value),
                      (1...64).contains(chunk.count) else { fail("USB 分段长度错误"); return }
                usb.write(chunk) { [weak self] ok in
                    guard let self, self.session == token else { return }
                    if ok { self.emit(["id": id]) } else { self.fail("USB 写入失败，已停止操作") }
                }
                return
            }
            guard let value = request["data"] as? String, let data = Data(base64Encoded: value),
                  radio != nil, tx != nil, pendingWrite == nil, (12...199).contains(data.count) else {
                emit(["id": id, "error": "蓝牙未连接或写入长度不符"])
                return
            }
            pendingWrite = id
            unsent = data
            writeNext()
        default: break
        }
    }

    // A long ATT write can require a prepare/execute operation the UART
    // bridge doesn't support. Bound each part by the single-write capacity.
    private func writeNext() {
        guard let radio, let tx, pendingWrite != nil else { return }
        let response = tx.properties.contains(.write)
        let capacity = min(radio.maximumWriteValueLength(for: .withoutResponse),
                           radio.maximumWriteValueLength(for: .withResponse))
        guard capacity > 0 else { fail("蓝牙写入长度无效"); return }
        while !unsent.isEmpty {
            if !response && !radio.canSendWriteWithoutResponse { return }
            let part = Data(unsent.prefix(capacity))
            unsent.removeFirst(part.count)
            radio.writeValue(part, for: tx, type: response ? .withResponse : .withoutResponse)
            if response { return }
        }
        finishWrite()
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        guard peripheral === radio, tx?.properties.contains(.write) == false, !unsent.isEmpty else { return }
        writeNext()
    }

    private func requestOrbit(_ request: [String: Any]) {
        guard let id = request["id"] as? Int, id > 0, let catalog = request["catalog"] as? Int,
              (1...999_999_999).contains(catalog),
              let url = URL(string: "https://celestrak.org/NORAD/elements/gp.php?CATNR=\(catalog)&FORMAT=JSON") else { return }
        orbitTask?.cancel()
        let input = URLRequest(url: url, cachePolicy: .reloadRevalidatingCacheData, timeoutInterval: 8)
        let task = URLSession.shared.dataTask(with: input) { [weak self] data, response, error in
            let reply: [String: Any]
            if error == nil, let http = response as? HTTPURLResponse, http.statusCode == 200,
               http.url?.host == "celestrak.org", let data, data.count <= 24_000,
               let content = String(data: data, encoding: .utf8) {
                reply = ["id": id, "orbit": content]
            } else {
                reply = ["id": id, "error": "无法获取 CelesTrak 轨道数据"]
            }
            DispatchQueue.main.async { [weak self] in
                self?.web?.callAsyncJavaScript("dispatchEvent(new CustomEvent('k10-orbit', { detail }))",
                                             arguments: ["detail": reply], in: nil, in: .page) { _ in }
            }
        }
        orbitTask = task
        task.resume()
    }

    private func acceptMedia(_ action: String, _ request: [String: Any]) {
        guard let id = request["fileId"] as? Int, id > 0 else { return }
        func failed(_ message: String) {
            mediaFile = nil
            emitMedia(["fileId": id, "error": message])
        }
        switch action {
        case "file-begin":
            guard let operation = request["operation"] as? String,
                  ["save-media","archive-wav","archive-png"].contains(operation),
                  let name = request["name"] as? String,
                  name.range(of: "^[A-Za-z0-9][A-Za-z0-9_.-]{0,79}$", options: .regularExpression) != nil,
                  ["wav", "png", "csv", "bin"].contains((name as NSString).pathExtension),
                  let length = request["length"] as? Int, (1...10_000_000).contains(length) else {
                failed("文件名称、类型或长度不符")
                return
            }
            let archive = operation != "save-media"
            let png = operation == "archive-png"
            let folder: URL
            if archive {
                guard name.hasPrefix("K10-"), name.hasSuffix(png ? ".png" : ".wav"),
                      let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else {
                    failed("录音文件名无效"); return
                }
                folder = docs.appendingPathComponent(png ? "SSTV" : "录音", isDirectory: true)
            } else {
                folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
            }
            mediaFile = PendingMedia(id: id, url: folder.appendingPathComponent(name), length: length, archive: archive)
        case "file-chunk":
            guard mediaFile?.id == id, let value = request["data"] as? String,
                  value.utf8.count <= 65536, let bytes = Data(base64Encoded: value),
                  let length = mediaFile?.length, let used = mediaFile?.data.count, used + bytes.count <= length else {
                failed("媒体分段长度不符")
                return
            }
            mediaFile?.data.append(bytes)
        case "file-end":
            guard let file = mediaFile, file.id == id, file.data.count == file.length,
                  let web, var presenter = web.window?.rootViewController else { failed("媒体传输未完成"); return }
            mediaFile = nil
            let folder = file.url.deletingLastPathComponent()
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                if file.archive {
                    let picture = file.url.pathExtension == "png"
                    let wav = file.data.starts(with: "RIFF".utf8) && file.data.dropFirst(8).starts(with: "WAVE".utf8)
                    guard picture ? file.data.starts(with: [137,80,78,71,13,10,26,10]) : wav else {
                        failed("媒体文件格式无效"); return
                    }
                    try file.data.write(to: file.url, options: .withoutOverwriting)
                    emitMedia(["fileId": id])
                    return
                }
                try file.data.write(to: file.url, options: .atomic)
                while let visible = presenter.presentedViewController { presenter = visible }
                let share = UIActivityViewController(activityItems: [file.url], applicationActivities: nil)
                share.popoverPresentationController?.sourceView = web
                share.popoverPresentationController?.sourceRect = CGRect(
                    x: web.bounds.midX, y: web.bounds.midY, width: 1, height: 1)
                share.completionWithItemsHandler = { _, _, _, _ in try? FileManager.default.removeItem(at: folder) }
                presenter.present(share, animated: true)
                emitMedia(["fileId": id])
            } catch {
                try? FileManager.default.removeItem(at: folder)
                failed("无法保存媒体文件")
            }
        default: break
        }
    }

    private func emitMedia(_ detail: [String: Any]) {
        web?.callAsyncJavaScript("dispatchEvent(new CustomEvent('k10-media', { detail }))",
                                arguments: ["detail": detail], in: nil, in: .page) { _ in }
    }

    private func signal(_ event: String, _ detail: [String:Any]) {
        web?.callAsyncJavaScript("dispatchEvent(new CustomEvent(eventName, {detail}))",
                                 arguments:["eventName":event, "detail":detail], in:nil, in:.page) { _ in }
    }

    func observeBackground() {
        mic.lost = { [weak self] in self?.signal("k10-mic-lost", [:]) }
        stations.output = { [weak self] event in self?.signal("k10-aprs",event) }
        sensors.output = { [weak self] event in self?.signal("k10-sensors", event) }
        sensors.orientation = { [weak self] in self?.web?.window?.windowScene?.interfaceOrientation ?? .portrait }
        backgroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
                self?.sensors.point(false)
                self?.web?.evaluateJavaScript("dispatchEvent(new Event('k10-background'))")
            }
    }

    func cancelOrbitRequest() {
        sensors.point(false)
        stations.close()
        orbitTask?.cancel()
        orbitTask = nil
        if let observer = backgroundObserver { NotificationCenter.default.removeObserver(observer) }
        backgroundObserver = nil
    }

    private func scan() {
        guard !startedScan, radio == nil else { return }
        choices.removeAll()
        startedScan = true
        central.scanForPeripherals(withServices: nil)
        // Collect advertisements before opening the native device chooser.
        let token = session
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) { [weak self] in
            guard let self, self.session == token, self.startedScan else { return }
            self.central.stopScan()
            self.startedScan = false
            self.choose()
        }
    }

    private func choose() {
        guard let presenter = web?.window?.rootViewController else { fail("无法打开手台列表"); return }
        let dialog = UIAlertController(title: "选择 K10 Pro", message: choices.isEmpty ? "未发现手台。请确认手台已开启蓝牙。" : nil, preferredStyle: .alert)
        chooser = dialog
        for (peripheral, name) in choices.values.sorted(by: { $0.1 < $1.1 }) {
            dialog.addAction(UIAlertAction(title: name, style: .default) { [weak self] _ in
                guard let self, self.session != nil else { return }
                self.chooser = nil
                self.radio = peripheral
                peripheral.delegate = self
                self.central.connect(peripheral)
            })
        }
        if choices.isEmpty {
            dialog.addAction(UIAlertAction(title: "重新扫描", style: .default) { [weak self] _ in self?.scan() })
        }
        dialog.addAction(UIAlertAction(title: "取消", style: .cancel) { [weak self] _ in self?.fail("已取消连接") })
        presenter.present(dialog, animated: true)
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard session != nil, usb == nil else { return }
        if central.state == .poweredOn, connectId != nil { scan() }
        else if central.state != .poweredOn && central.state != .unknown && central.state != .resetting { fail("蓝牙不可用") }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard startedScan else { return }
        let name = (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? peripheral.name ?? ""
        guard name.uppercased().contains("K10") || name.uppercased().contains("K8_") || name.uppercased().contains("QUANSHENG") else { return }
        choices[peripheral.identifier] = (peripheral, name)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        if peripheral === radio { peripheral.discoverServices([service]) }
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if peripheral === radio { fail("蓝牙连接失败") }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if peripheral === radio { fail("蓝牙连接已断开") }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard peripheral === radio else { return }
        guard error == nil, let target = peripheral.services?.first(where: { $0.uuid == service }) else {
            fail("找不到手台的 FF12 服务"); return
        }
        peripheral.discoverCharacteristics([writeUUID, notifyUUID], for: target)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === radio else { return }
        tx = service.characteristics?.first {
            $0.uuid == writeUUID && ($0.properties.contains(.write) || $0.properties.contains(.writeWithoutResponse))
        }
        rx = service.characteristics?.first { $0.uuid == notifyUUID && $0.properties.contains(.notify) }
        guard error == nil, tx != nil, let rx else { fail("找不到 FFF2 写入或 FFF3 通知"); return }
        peripheral.setNotifyValue(true, for: rx)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === radio, characteristic === rx, let id = connectId else { return }
        guard error == nil, characteristic.isNotifying else { fail("无法启用 FFF3 通知"); return }
        connectId = nil
        lastRadio=peripheral
        emit(["id": id,"payloadSize": peripheral.maximumWriteValueLength(for:.withoutResponse)])
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        if peripheral === radio, characteristic === rx, error == nil, let bytes = characteristic.value {
            emit(["data": bytes.base64EncodedString()])
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === radio, characteristic === tx, pendingWrite != nil else { return }
        if error != nil { fail("写入 FFF2 失败"); return }
        writeNext()
    }

    private func finishWrite() {
        guard let id = pendingWrite else { return }
        let token = session
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { [weak self] in
            guard let self, self.session == token, self.pendingWrite == id else { return }
            self.pendingWrite = nil
            self.emit(["id": id])
        }
    }

    private func emit(_ data: [String: Any]) {
        guard let session, let web else { return }
        var detail = data
        detail["session"] = session
        web.callAsyncJavaScript("dispatchEvent(new CustomEvent('k10-ble', { detail }))",
                                arguments: ["detail": detail], in: nil, in: .page) { _ in }
    }

    private func fail(_ message: String) {
        guard session != nil else { return }
        if let id = connectId { emit(["id": id, "error": message]) }
        else { emit(["disconnected": true, "error": message]) }
        disconnect()
    }

    func disconnect() {
        mic.stop()
        guard session != nil else { return }
        session = nil
        connectId = nil
        pendingWrite = nil
        unsent.removeAll()
        startedScan = false
        if let usb { usb.close(); self.usb = nil }
        else { central.stopScan() }
        if let radio { central.cancelPeripheralConnection(radio) }
        radio = nil
        tx = nil
        rx = nil
        chooser?.dismiss(animated: true)
        chooser = nil
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        let url = navigationAction.request.url
        if url?.scheme == "k10app", url?.host == "workbench" { decisionHandler(.allow) }
        else {
            if let url, url.scheme == "https", navigationAction.navigationType == .linkActivated { UIApplication.shared.open(url) }
            decisionHandler(.cancel)
        }
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = navigationAction.request.url, url.scheme == "https" { UIApplication.shared.open(url) }
        return nil
    }
}
