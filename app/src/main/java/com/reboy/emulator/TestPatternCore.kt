package com.reboy.emulator

import android.content.Context
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.EffectiveSettings
import java.io.File

/**
 * Faux moteur : affiche une mire animée en noir et blanc et réagit aux touches.
 * Il sert à développer et tester l'écran de jeu, le menu en jeu, les sauvegardes et les réglages
 * avant l'arrivée des vrais moteurs.
 */
class TestPatternCore(override val platform: Platform) : EmulatorCore {
    override val info = CoreInfo(
        name = "Moteur de test (${platform.plannedEngine} à venir)",
        version = "0.1",
        license = "GPL-3.0",
        isPlaceholder = true,
    )

    private var frameCount = 0L
    private val pressed = mutableSetOf<EmuButton>()
    private var cursorX = platform.frameWidth / 2
    private var cursorY = platform.frameHeight / 4
    private var touchX = -1
    private var touchY = -1
    private var saveFile: File? = null

    override fun load(context: Context, request: LaunchRequest): Result<Unit> {
        saveFile = request.saveFile
        request.saveFile.takeIf { it.exists() }?.readText()?.toLongOrNull()?.let { frameCount = it }
        return Result.success(Unit)
    }

    override fun applySettings(settings: EffectiveSettings) = Unit

    override fun runFrame(frame: FrameBuffer) {
        frameCount++
        if (EmuButton.LEFT in pressed) cursorX -= 2
        if (EmuButton.RIGHT in pressed) cursorX += 2
        if (EmuButton.UP in pressed) cursorY -= 2
        if (EmuButton.DOWN in pressed) cursorY += 2
        cursorX = cursorX.coerceIn(4, frame.width - 5)
        cursorY = cursorY.coerceIn(4, frame.height - 5)

        val w = frame.width
        val h = frame.height
        val shift = (frameCount / 2).toInt()
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Damier qui défile en diagonale
                val checker = (((x + shift) / 16) + ((y + shift) / 16)) % 2 == 0
                frame.pixels[y * w + x] = if (checker) 0xFF1A1A1A.toInt() else 0xFF0A0A0A.toInt()
            }
        }
        // Barre de progression animée
        val barWidth = ((frameCount % 120) * w / 120).toInt()
        fill(frame, 0, h - 4, barWidth, 4, 0xFFFFFFFF.toInt())
        // Curseur déplacé par la croix directionnelle
        fill(frame, cursorX - 4, cursorY - 4, 9, 9, 0xFFFFFFFF.toInt())
        // Témoins des boutons appuyés
        EmuButton.entries.filter { it in platform.buttons }.forEachIndexed { i, b ->
            val color = if (b in pressed) 0xFFFFFFFF.toInt() else 0xFF3A3A3A.toInt()
            fill(frame, 6 + i * 10, 6, 7, 7, color)
        }
        // NDS : point du stylet sur l'écran du bas
        if (platform.isDualScreen && touchX >= 0) {
            fill(frame, touchX - 3, h / 2 + touchY - 3, 7, 7, 0xFFFFFFFF.toInt())
        }
    }

    private fun fill(frame: FrameBuffer, x0: Int, y0: Int, w: Int, h: Int, color: Int) {
        for (y in y0.coerceAtLeast(0) until (y0 + h).coerceAtMost(frame.height)) {
            for (x in x0.coerceAtLeast(0) until (x0 + w).coerceAtMost(frame.width)) {
                frame.pixels[y * frame.width + x] = color
            }
        }
    }

    override fun setButton(button: EmuButton, pressed: Boolean) {
        if (pressed) this.pressed += button else this.pressed -= button
    }

    override fun touch(x: Int, y: Int, pressed: Boolean) {
        touchX = if (pressed) x else -1
        touchY = if (pressed) y else -1
    }

    override fun saveState(file: File): Boolean = runCatching {
        file.writeText("$frameCount;$cursorX;$cursorY"); true
    }.getOrDefault(false)

    override fun loadState(file: File): Boolean = runCatching {
        val parts = file.readText().split(';')
        frameCount = parts[0].toLong(); cursorX = parts[1].toInt(); cursorY = parts[2].toInt(); true
    }.getOrDefault(false)

    override fun flushSave() {
        runCatching { saveFile?.writeText(frameCount.toString()) }
    }

    override fun reset() {
        frameCount = 0
        cursorX = platform.frameWidth / 2
        cursorY = platform.frameHeight / 4
    }

    override fun release() {
        pressed.clear()
    }
}
