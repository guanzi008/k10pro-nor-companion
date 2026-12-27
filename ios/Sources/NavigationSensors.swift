// SPDX-License-Identifier: MIT
import UIKit
import CoreLocation
import CoreMotion

final class NavigationSensors: NSObject, CLLocationManagerDelegate {
    private let motion = CMMotionManager()
    private lazy var location: CLLocationManager = {
        let value = CLLocationManager()
        value.desiredAccuracy = kCLLocationAccuracyHundredMeters
        value.delegate = self
        return value
    }()
    private var awaitingLocation = false
    var output: (([String: Any]) -> Void)?
    var orientation: (() -> UIInterfaceOrientation)?

    func locate() {
        awaitingLocation = true
        switch location.authorizationStatus {
        case .notDetermined: location.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways: location.requestLocation()
        default: fail("请在系统设置中允许定位，或手动输入经纬度。")
        }
    }
    private func fail(_ text: String) {
        awaitingLocation = false
        output?(["locationError":text])
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if awaitingLocation && manager.authorizationStatus != .notDetermined { locate() }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        fail("手机定位暂不可用，可选择手台定位。")
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let fix = locations.last, fix.horizontalAccuracy >= 0,
              abs(fix.timestamp.timeIntervalSinceNow)<120 else { fail("没有近期有效位置"); return }
        awaitingLocation = false
        output?(["lat":fix.coordinate.latitude, "lon":fix.coordinate.longitude,
                 "alt":fix.verticalAccuracy >= 0 ? fix.altitude : 0, "accuracy":fix.horizontalAccuracy])
    }
    func point(_ enabled: Bool, rear: Bool = false) {
        motion.stopDeviceMotionUpdates()
        guard enabled else { return }
        let frames = CMMotionManager.availableAttitudeReferenceFrames()
        guard motion.isDeviceMotionAvailable, frames.contains(.xMagneticNorthZVertical) else {
            output?(["motionError":"当前设备没有可用的方向传感器"]); return
        }
        let useTrueNorth = frames.contains(.xTrueNorthZVertical) &&
            [.authorizedWhenInUse,.authorizedAlways].contains(location.authorizationStatus)
        motion.deviceMotionUpdateInterval = 0.10
        motion.showsDeviceMovementDisplay = true
        motion.startDeviceMotionUpdates(using: useTrueNorth ? .xTrueNorthZVertical : .xMagneticNorthZVertical,
                                        to: .main) { [weak self] sample, error in
            guard let self, self.motion.isDeviceMotionActive else { return }
            guard let sample, error == nil else {
                self.motion.stopDeviceMotionUpdates()
                self.output?(["motionError":"无法获取方向，请检查运动与健身权限"]); return
            }
            // Rotate the top edge of the visible screen into north/west/up.
            let r = sample.attitude.rotationMatrix
            let n,w,z: Double
            if rear {
                (n,w,z) = (-r.m31,-r.m32,-r.m33)
            } else {
                switch self.orientation?() ?? .portrait {
                case .landscapeLeft: (n,w,z) = (-r.m11,-r.m12,-r.m13)
                case .landscapeRight: (n,w,z) = (r.m11,r.m12,r.m13)
                case .portraitUpsideDown: (n,w,z) = (-r.m21,-r.m22,-r.m23)
                default: (n,w,z) = (r.m21,r.m22,r.m23)
                }
            }
            let az = (atan2(-w,n) * 180 / .pi + 360).truncatingRemainder(dividingBy:360)
            let el = atan2(z,hypot(n,w)) * 180 / .pi
            self.output?(["azimuth":az,"elevation":el,"trueNorth":useTrueNorth,
                          "uncalibrated":sample.magneticField.accuracy == .uncalibrated])
        }
    }
    deinit { motion.stopDeviceMotionUpdates() }
}
