package com.reboy.util

import java.security.MessageDigest

/** Empreinte courte et stable d'un texte (sert de clé de stockage pour un jeu). */
fun String.shortHash(): String =
    MessageDigest.getInstance("MD5").digest(toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

/** Rend un texte utilisable comme nom de fichier sous Android et Windows. */
fun String.safeFileName(): String =
    replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "ReBoy" }.take(120)
