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
    private var session: String?
    private var connectId: Int?
    private var pendingWrite: Int?
    private var radio: CBPeripheral?
    private var tx: CBCharacteristic?
    private var rx: CBCharacteristic?
    private var choices = [UUID: (CBPeripheral, String)]()
    private var startedScan = false
    private var chooser: UIAlertController?
    weak var web: WKWebView?

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, message.frameInfo.request.url?.scheme == "k10app",
              message.frameInfo.request.url?.host == "workbench",
              let request = message.body as? [String: Any], let action = request["action"] as? String,
              let token = request["session"] as? String, !token.isEmpty, token.count <= 64 else { return }
        if action == "disconnect", session == token { disconnect(); return }
        guard let id = request["id"] as? Int, id > 0 else { return }
        switch action {
        case "connect" where session == nil:
            session = token
            connectId = id
            if central.state == .poweredOn { scan() }
            else if central.state != .unknown && central.state != .resetting { fail("请开启蓝牙并允许工作台访问") }
        case "write" where session == token && connectId == nil:
            guard let value = request["data"] as? String, let data = Data(base64Encoded: value),
                  let radio, let tx, pendingWrite == nil,
                  data.count >= 12, data.count <= min(199, radio.maximumWriteValueLength(for: .withResponse)) else {
                emit(["id": id, "error": "蓝牙未连接或写入长度不符"])
                return
            }
            pendingWrite = id
            radio.writeValue(data, for: tx, type: .withResponse)
        default: break
        }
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
        guard session != nil else { return }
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
        tx = service.characteristics?.first { $0.uuid == writeUUID && $0.properties.contains(.write) }
        rx = service.characteristics?.first { $0.uuid == notifyUUID && $0.properties.contains(.notify) }
        guard error == nil, tx != nil, let rx else { fail("找不到 FFF2 写入或 FFF3 通知"); return }
        peripheral.setNotifyValue(true, for: rx)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === radio, characteristic === rx, let id = connectId else { return }
        guard error == nil, characteristic.isNotifying else { fail("无法启用 FFF3 通知"); return }
        connectId = nil
        emit(["id": id])
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        if peripheral === radio, characteristic === rx, error == nil, let bytes = characteristic.value {
            emit(["data": bytes.base64EncodedString()])
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === radio, characteristic === tx, let id = pendingWrite else { return }
        let token = session
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { [weak self] in
            guard let self, self.session == token, self.pendingWrite == id else { return }
            self.pendingWrite = nil
            if error == nil { self.emit(["id": id]) }
            else { self.emit(["id": id, "error": "写入 FFF2 失败"]) }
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
        guard session != nil else { return }
        session = nil
        connectId = nil
        pendingWrite = nil
        startedScan = false
        central.stopScan()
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
