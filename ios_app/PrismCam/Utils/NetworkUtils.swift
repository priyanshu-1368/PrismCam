import Foundation
import Darwin

enum NetworkUtils {
    /// Returns the best IPv4 LAN address (Wi-Fi en0 preferred, then hotspot bridge/other IPv4).
    static func getLocalIPv4() -> String {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else {
            return "0.0.0.0"
        }
        defer { freeifaddrs(ifaddr) }

        var wifiAddress: String?
        var fallbackAddress: String?
        var ptr: UnsafeMutablePointer<ifaddrs>? = first

        while let current = ptr {
            let flags = Int32(current.pointee.ifa_flags)
            let isUp = (flags & (IFF_UP | IFF_RUNNING)) == (IFF_UP | IFF_RUNNING)
            let isLoopback = (flags & IFF_LOOPBACK) != 0

            if isUp && !isLoopback, let addr = current.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: hostname)
                    let name = String(cString: current.pointee.ifa_name)
                    if ip != "127.0.0.1" && !ip.hasPrefix("169.254.") {
                        if name == "en0" {
                            wifiAddress = ip
                            break
                        } else if name.hasPrefix("bridge") || name.hasPrefix("en") || name.hasPrefix("ap") {
                            fallbackAddress = ip
                        } else if fallbackAddress == nil {
                            fallbackAddress = ip
                        }
                    }
                }
            }
            ptr = current.pointee.ifa_next
        }
        return wifiAddress ?? fallbackAddress ?? "0.0.0.0"
    }
}
