package com.prismcam.app.engine

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * Raw mDNS responder for DroidCam OBS Plugin / DroidCam PC Client automatic discovery.
 *
 * Adapted from HandyCam (GPL-3.0, https://github.com/TomOdellSheetMusic/HandyCam).
 * The DroidCam OBS plugin sends a DNS PTR query with a non-zero query ID and filters
 * responses by that ID. Android NsdManager always replies with ID=0, which gets ignored;
 * replying directly on 224.0.0.251:5353 echoing the query ID enables instant discovery.
 */
class MdnsResponder(private val context: Context, private val streamPort: Int) {

    private val deviceName = "PrismCam_${Build.MODEL.replace(" ", "_")}"
        .replace(Regex("[^A-Za-z0-9_-]"), "")
        .take(40)
        .ifEmpty { "PrismCam" }

    @Volatile
    private var socket: MulticastSocket? = null
    private var thread: Thread? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start() {
        if (thread?.isAlive == true) return
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("prismcam_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            val mdnsGroup = InetAddress.getByName(MDNS_ADDR)
            val sock = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(MDNS_PORT))
                timeToLive = 255
                val wifiIface = getWifiInterface()
                if (wifiIface != null) {
                    joinGroup(InetSocketAddress(mdnsGroup, MDNS_PORT), wifiIface)
                    Log.i(TAG, "Joined mDNS multicast on ${wifiIface.name}")
                } else {
                    @Suppress("DEPRECATION")
                    joinGroup(mdnsGroup)
                    Log.w(TAG, "Joined mDNS multicast on default interface")
                }
            }
            socket = sock
            thread = Thread(::listen, "PrismCam-mDNS").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "Started mDNS responder '$deviceName' on port $streamPort")
            WireDiagnostics.log("mDNS", "Active as '$deviceName.$SERVICE_TYPE' port=$streamPort")
        } catch (e: Exception) {
            Log.w(TAG, "mDNS responder unavailable: ${e.message}")
            stop()
        }
    }

    @Suppress("DEPRECATION")
    private fun getWifiInterface(): NetworkInterface? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val ip = wm.connectionInfo?.ipAddress ?: 0
            if (ip == 0) return null
            val ipBytes = byteArrayOf(
                (ip and 0xFF).toByte(),
                ((ip shr 8) and 0xFF).toByte(),
                ((ip shr 16) and 0xFF).toByte(),
                ((ip shr 24) and 0xFF).toByte()
            )
            NetworkInterface.getByInetAddress(InetAddress.getByAddress(ipBytes))
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        thread?.interrupt()
        thread = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun listen() {
        val buf = ByteArray(4096)
        val sock = socket ?: return
        while (!Thread.currentThread().isInterrupted && !sock.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                handlePacket(packet, sock)
            } catch (_: Exception) {
                if (!Thread.currentThread().isInterrupted && !sock.isClosed) {
                    continue
                }
                break
            }
        }
    }

    private fun handlePacket(packet: DatagramPacket, sock: MulticastSocket) {
        val data = packet.data
        val len = packet.length
        if (len < 12) return
        val id = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        if ((flags and 0x8000) != 0) return // skip responses
        val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        if (qdCount == 0) return

        var offset = 12
        for (i in 0 until qdCount) {
            val (name, newOffset) = parseName(data, len, offset)
            if (newOffset + 4 > len) return
            val qtype = ((data[newOffset].toInt() and 0xFF) shl 8) or (data[newOffset + 1].toInt() and 0xFF)
            offset = newOffset + 4
            if ((qtype == 12 || qtype == 255) && name.equals(SERVICE_TYPE, ignoreCase = true)) {
                WireDiagnostics.log("mDNS", "Query id=$id from ${packet.address.hostAddress}")
                sendResponse(id, sock, packet)
                return
            }
        }
    }

    private fun parseName(data: ByteArray, len: Int, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = start
        var safety = 0
        while (i < len && safety++ < 64) {
            val labelLen = data[i].toInt() and 0xFF
            if (labelLen == 0) {
                i++
                break
            }
            if ((labelLen and 0xC0) == 0xC0) {
                if (i + 1 >= len) break
                val ptr = ((labelLen and 0x3F) shl 8) or (data[i + 1].toInt() and 0xFF)
                val (name, _) = parseName(data, len, ptr)
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(name)
                i += 2
                break
            }
            if (i + 1 + labelLen > len) break
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(data, i + 1, labelLen, Charsets.UTF_8))
            i += labelLen + 1
        }
        if (sb.isNotEmpty() && sb.last() != '.') sb.append('.')
        return sb.toString() to i
    }

    private fun sendResponse(queryId: Int, sock: MulticastSocket, replyTo: DatagramPacket) {
        val fullName = "$deviceName.$SERVICE_TYPE"
        val hostName = "$deviceName.local."
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)

        // Echo back exact query ID, QR=1 AA=1
        dos.writeShort(queryId)
        dos.writeShort(0x8400)
        dos.writeShort(0) // QDCOUNT
        dos.writeShort(1) // ANCOUNT
        dos.writeShort(0) // NSCOUNT
        dos.writeShort(2) // ARCOUNT

        // PTR answer
        dos.write(buildName(SERVICE_TYPE))
        dos.writeShort(12)
        dos.writeShort(1)
        dos.writeInt(120)
        val ptrRdata = buildName(fullName)
        dos.writeShort(ptrRdata.size)
        dos.write(ptrRdata)

        // TXT additional
        dos.write(buildName(fullName))
        dos.writeShort(16)
        dos.writeShort(1)
        dos.writeInt(120)
        val txtEntry = "name=$deviceName".toByteArray(Charsets.UTF_8)
        dos.writeShort(txtEntry.size + 1)
        dos.writeByte(txtEntry.size)
        dos.write(txtEntry)

        // SRV additional
        dos.write(buildName(fullName))
        dos.writeShort(33)
        dos.writeShort(1)
        dos.writeInt(120)
        val hostBytes = buildName(hostName)
        dos.writeShort(6 + hostBytes.size)
        dos.writeShort(0) // priority
        dos.writeShort(0) // weight
        dos.writeShort(streamPort)
        dos.write(hostBytes)

        val bytes = out.toByteArray()
        sock.send(DatagramPacket(bytes, bytes.size, replyTo.address, replyTo.port))
    }

    private fun buildName(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (label in name.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.UTF_8)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        return out.toByteArray()
    }

    companion object {
        private const val TAG = "MdnsResponder"
        private const val MDNS_ADDR = "224.0.0.251"
        private const val MDNS_PORT = 5353
        private const val SERVICE_TYPE = "_droidcamobs._tcp.local."
    }
}
