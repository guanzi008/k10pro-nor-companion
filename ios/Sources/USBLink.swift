// SPDX-License-Identifier: MIT
import Foundation

/// Own the handle on one serial queue. Each short read yields to the
/// next write or close, including when the receiver has no traffic.
final class USBLink {
    enum Event { case ready, data(Data), failed(String) }
    private let io = DispatchQueue(label: "k10.usb", qos: .userInitiated)
    private var handle: OpaquePointer?

    func start(_ notify: @escaping (Event) -> Void) {
        io.async {
            var reason: Int32 = 0
            guard let device = k10_open(&reason) else {
                let message: String
                switch reason {
                case -2: message = "没有找到 K10 Pro，请检查 USB 数据线和手台电源"
                case -3: message = "系统未授权访问 USB 接口或接口被占用"
                case -4: message = "USB 端点与 K10 Pro 不匹配"
                default: message = "系统未提供可访问的 USB 接口"
                }
                DispatchQueue.main.async { notify(.failed(message)) }
                return
            }
            self.handle = device
            DispatchQueue.main.async { notify(.ready) }
            self.read(notify)
        }
    }

    private func read(_ notify: @escaping (Event) -> Void) {
        io.async {
            guard let device = self.handle else { return }
            var bytes = [UInt8](repeating: 0, count: 64)
            let count = k10_read(device, &bytes)
            if count < 0 {
                self.release()
                DispatchQueue.main.async { notify(.failed("USB 已断开")) }
                return
            }
            if count > 0 {
                let packet = Data(bytes.prefix(Int(count)))
                DispatchQueue.main.async { notify(.data(packet)) }
            }
            self.read(notify)
        }
    }

    func write(_ packet: Data, completion: @escaping (Bool) -> Void) {
        io.async {
            guard let device = self.handle else {
                DispatchQueue.main.async { completion(false) }
                return
            }
            let ok = packet.withUnsafeBytes {
                k10_write(device, $0.bindMemory(to: UInt8.self).baseAddress, Int32(packet.count)) == 0
            }
            DispatchQueue.main.async { completion(ok) }
        }
    }

    private func release() {
        if let device = handle { k10_close(device); handle = nil }
    }
    func close() { io.async { self.release() } }
}
