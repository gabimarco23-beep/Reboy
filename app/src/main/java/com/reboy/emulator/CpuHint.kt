package com.reboy.emulator

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import androidx.annotation.RequiresApi

/**
 * Dit à Android combien de temps prend chaque image et combien de temps elle a le droit de prendre.
 * Le téléphone garde alors le processeur juste assez rapide, au lieu de le ralentir entre deux images
 * puis de réagir trop tard quand le jeu devient lourd. Sans effet avant Android 12 ou si le téléphone ne sait pas faire.
 *
 * Toutes les méthodes s'appellent depuis le fil d'émulation.
 */
class CpuHint(context: Context) {
    private val app = context.applicationContext
    private var session: Session? = null

    fun open() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        session = runCatching { Session.create(app) }.getOrNull()
    }

    /** Une image a demandé [workNanos] de calcul, sur les [targetNanos] disponibles. */
    fun report(workNanos: Long, targetNanos: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching { session?.report(workNanos, targetNanos) }
    }

    fun close() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching { session?.close() }
        session = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class Session(private val hints: PerformanceHintManager.Session, private var target: Long) {
        fun report(work: Long, wanted: Long) {
            if (work <= 0) return
            if (wanted != target) {
                hints.updateTargetWorkDuration(wanted)
                target = wanted
            }
            hints.reportActualWorkDuration(work)
        }

        fun close() = hints.close()

        companion object {
            fun create(context: Context): Session? {
                val first = 1_000_000_000L / 60
                return context.getSystemService(PerformanceHintManager::class.java)
                    ?.createHintSession(intArrayOf(Process.myTid()), first)
                    ?.let { Session(it, first) }
            }
        }
    }
}
