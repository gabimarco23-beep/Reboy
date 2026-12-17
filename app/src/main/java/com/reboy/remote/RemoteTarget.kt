package com.reboy.remote

/**
 * Un PC ReBoy Remote auquel se connecter. Sérialisé dans les réglages pour se reconnecter tout seul
 * au lancement du jeu suivant.
 */
sealed interface RemoteTarget {
    val label: String

    /** PC sur le réseau : Wi-Fi, ou câble USB avec le partage de connexion USB du téléphone. */
    data class Network(val host: String, val port: Int, val pcName: String, val viaUsb: Boolean = false) : RemoteTarget {
        override val label get() = pcName
    }

    /** Câble USB avec adb : le PC relie le port 47700 du téléphone au sien (« adb reverse »). */
    data object UsbAdb : RemoteTarget {
        override val label get() = "USB (adb)"
    }

    /** PC jumelé en Bluetooth. */
    data class Bluetooth(val address: String, val name: String) : RemoteTarget {
        override val label get() = name
    }

    fun serialize(): String = when (this) {
        is Network -> listOf("net", host, port.toString(), pcName, if (viaUsb) "usb" else "").joinToString("|")
        UsbAdb -> "adb"
        is Bluetooth -> listOf("bt", address, name).joinToString("|")
    }

    companion object {
        fun parse(s: String?): RemoteTarget? {
            if (s.isNullOrBlank()) return null
            val p = s.split('|')
            return when (p[0]) {
                "net" -> if (p.size >= 4) Network(p[1], p[2].toIntOrNull() ?: RemoteProtocol.TCP_PORT, p[3], p.getOrNull(4) == "usb") else null
                "adb" -> UsbAdb
                "bt" -> if (p.size >= 3) Bluetooth(p[1], p[2]) else null
                else -> null
            }
        }
    }
}
