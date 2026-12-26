import Foundation
import UIKit

/// Advertises PrismCam via Bonjour/mDNS (`_droidcam._tcp` & `_droidcamobs._tcp`)
/// for instant zero-IP auto-discovery on Wi-Fi LAN.
final class BonjourPublisher: NSObject, NetServiceDelegate {
    private var services: [NetService] = []

    func start(port: Int) {
        stop()
        let rawName = "PrismCam_\(UIDevice.current.name)"
            .replacingOccurrences(of: " ", with: "_")
        let cleanName = String(rawName.prefix(40))
        let types = ["_droidcamobs._tcp.", "_droidcam._tcp."]

        for type in types {
            let svc = NetService(domain: "local.", type: type, name: cleanName, port: Int32(port))
            svc.delegate = self
            let txt: [String: Data] = ["name": Data(cleanName.utf8)]
            svc.setTXTRecord(NetService.data(fromTXTRecord: txt))
            svc.publish()
            services.append(svc)
        }
        WireDiagnostics.shared.log("mDNS", "Published Bonjour '\(cleanName)' on port \(port)")
    }

    func stop() {
        for svc in services {
            svc.stop()
        }
        services.removeAll()
    }
}
