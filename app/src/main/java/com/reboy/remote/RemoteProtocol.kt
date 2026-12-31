package com.reboy.remote

import java.util.UUID

/**
 * Protocole ReBoy Remote, version 1 (voir docs/remote-protocol.md et remote-pc/src/protocol.rs).
 * Le téléphone fait tourner le jeu et envoie au PC l'image (RGB565, différence avec l'image
 * précédente, compressée zlib) et le son ; le PC renvoie les « pong » et les touches de son clavier.
 */
object RemoteProtocol {
    val MAGIC = byteArrayOf('R'.code.toByte(), 'B'.code.toByte(), 'R'.code.toByte(), 'M'.code.toByte())
    const val VERSION = 1

    const val TCP_PORT = 47700
    const val DISCOVERY_PORT = 47701
    val DISCOVERY_ASK = "RBRM?".toByteArray()
    val DISCOVERY_ANSWER = "RBRM!".toByteArray()

    val BT_SERVICE_UUID: UUID = UUID.fromString("7f3c2a10-5b8e-4d6a-9c1f-2e4b6d8a0c13")

    // Téléphone → PC
    const val MSG_SESSION = 0x01
    const val MSG_VIDEO = 0x02
    const val MSG_AUDIO = 0x03
    const val MSG_PING = 0x04
    const val MSG_END = 0x05

    // PC → téléphone
    const val MSG_BUTTONS = 0x81
    const val MSG_KEYFRAME = 0x82
    const val MSG_PONG = 0x84
    /** ReBoy PC : accepte [VIDEO_RGB24] et l'image du jeu seule pendant la diffusion. L'ancien logiciel ne l'envoie pas. */
    const val MSG_FULL_COLOR = 0x85

    /** Le PC sait lire [VIDEO_H264] : les jeux partent dans la définition du téléphone. */
    const val MSG_PLAYS_H264 = 0x86

    const val VIDEO_KEYFRAME = 0x01
    /** Trois octets par pixel (rouge, vert, bleu) au lieu de RGB565. */
    const val VIDEO_RGB24 = 0x02
    /** Vidéo H.264 (Annexe B) au lieu de pixels : voir [VideoEncoder]. */
    const val VIDEO_H264 = 0x04
}
