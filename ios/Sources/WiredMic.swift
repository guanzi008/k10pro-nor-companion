// SPDX-License-Identifier: MIT
import AVFoundation
import UIKit

// PTT travels over the control connection. Voice uses a separate physical
// adapter from the phone's external output to the radio's microphone input.
final class WiredMic {
    private let session = AVAudioSession.sharedInstance()
    private var engine: AVAudioEngine?
    private var observers = [NSObjectProtocol]()
    private var output: String?
    var lost: (() -> Void)?

    private var external: String? {
        let outputs = session.currentRoute.outputs
        guard outputs.count == 1, let device = outputs.first,
              [.headphones, .usbAudio, .lineOut].contains(device.portType) else { return nil }
        return device.uid
    }

    func authorize(_ reply: @escaping (String?) -> Void) {
        guard external != nil else { reply("请先连接手台专用音频适配线"); return }
        session.requestRecordPermission { ok in
            DispatchQueue.main.async { reply(ok ? nil : "请在系统设置中允许麦克风权限") }
        }
    }

    func start() -> String? {
        guard UIApplication.shared.applicationState == .active,
              session.recordPermission == .granted, let uid = external else {
            return "请检查麦克风权限和外接音频适配线"
        }
        stop()
        let audio = AVAudioEngine()
        engine = audio
        do {
            try session.setCategory(.playAndRecord, mode:.measurement, options:[])
            try session.setActive(true)
            guard let mic = session.availableInputs?.first(where: { $0.portType == .builtInMic }) else {
                stop(); return "手机麦克风不可用"
            }
            try session.setPreferredInput(mic)
            guard external == uid, session.currentRoute.inputs.first?.portType == .builtInMic else {
                stop(); return "请检查外接音频输出和手机麦克风"
            }
            output = uid
            let input = audio.inputNode
            let format = input.outputFormat(forBus:0)
            guard format.sampleRate > 0, format.channelCount > 0 else {
                stop(); return "手机麦克风不可用"
            }
            audio.mainMixerNode.outputVolume = 0
            audio.connect(input, to:audio.mainMixerNode, format:format)
            audio.prepare()
            try audio.start()
            for name in [AVAudioSession.routeChangeNotification, AVAudioSession.interruptionNotification,
                         UIApplication.willResignActiveNotification] {
                observers.append(NotificationCenter.default.addObserver(forName:name, object:nil, queue:.main) {
                    [weak self, weak audio] notice in
                    guard let self, let audio, self.engine === audio else { return }
                    if notice.name != AVAudioSession.routeChangeNotification || self.external != uid ||
                        self.session.currentRoute.inputs.first?.portType != .builtInMic {
                        self.stop()
                        self.lost?()
                    }
                })
            }
            return nil
        } catch {
            stop()
            return "无法打开有线送话，请检查音频适配线"
        }
    }

    func gate() -> Bool {
        guard let engine, engine.isRunning, let output, output == external,
              session.currentRoute.inputs.first?.portType == .builtInMic else { return false }
        engine.mainMixerNode.outputVolume = 0.12
        return true
    }

    func stop() {
        guard let audio = engine else { return }
        engine = nil
        output = nil
        for observer in observers { NotificationCenter.default.removeObserver(observer) }
        observers.removeAll()
        audio.mainMixerNode.outputVolume = 0
        audio.stop()
        try? session.setActive(false,options:.notifyOthersOnDeactivation)
        try? session.setCategory(.playback)
    }
}
