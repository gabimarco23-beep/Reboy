package com.reboy.emulator

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.delay

/**
 * Donne au moteur le gyroscope et l'accéléromètre du téléphone (3DS, cartouches GBA / GBC à capteur).
 *
 * Les capteurs ne sont allumés que pendant que le jeu les lit, pour ménager la batterie.
 */
class MotionSensors(context: Context, private val core: EmulatorCore) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)

    // L'écran du téléphone lui-même : en diffusion, l'interface du jeu est sur un autre écran.
    private val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    private var listening = false

    /** Suit les besoins du jeu jusqu'à l'annulation de la coroutine (pause, fin de partie). */
    suspend fun run() {
        var idle = 0
        try {
            while (true) {
                if (core.takeMotionUse()) {
                    idle = 0
                    start()
                } else if (listening && ++idle >= IDLE_CHECKS) {
                    stop()
                }
                delay(CHECK_MS)
            }
        } finally {
            stop()
        }
    }

    private fun start() {
        if (listening) return
        listening = true
        for (type in intArrayOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
            manager?.getDefaultSensor(type)?.let { manager.registerListener(this, it, PERIOD_US) }
        }
    }

    private fun stop() {
        if (!listening) return
        listening = false
        manager?.unregisterListener(this)
        core.setGyroscope(0f, 0f, 0f) // sinon le jeu continuerait de tourner tout seul
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (dx, dy, z) = event.values
        // Android mesure par rapport au téléphone tenu debout : on suit le sens actuel de l'écran.
        val x: Float
        val y: Float
        when (display?.rotation) {
            Surface.ROTATION_90 -> { x = -dy; y = dx }
            Surface.ROTATION_180 -> { x = -dx; y = -dy }
            Surface.ROTATION_270 -> { x = dy; y = -dx }
            else -> { x = dx; y = dy }
        }
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            core.setGyroscope(x, y, z)
        } else {
            val g = SensorManager.STANDARD_GRAVITY
            core.setAccelerometer(x / g, y / g, z / g)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val CHECK_MS = 200L
        private const val IDLE_CHECKS = 15 // 3 secondes
        private const val PERIOD_US = 8_000 // 125 mesures par seconde

        fun hasAccelerometer(context: Context) = has(context, Sensor.TYPE_ACCELEROMETER)
        fun hasGyroscope(context: Context) = has(context, Sensor.TYPE_GYROSCOPE)

        private fun has(context: Context, type: Int) =
            context.getSystemService(SensorManager::class.java)?.getDefaultSensor(type) != null
    }
}
