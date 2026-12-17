package com.reboy.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.StringRes
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.data.BackgroundStyle
import com.reboy.data.BiosMode
import com.reboy.data.NdsLanguage
import com.reboy.data.NdsLayout
import com.reboy.data.ScaleMode
import com.reboy.data.StartInterface
import com.reboy.data.VideoFilter

@StringRes fun ScaleMode.label() = when (this) {
    ScaleMode.FIT -> R.string.scale_fit
    ScaleMode.STRETCH -> R.string.scale_stretch
    ScaleMode.INTEGER -> R.string.scale_integer
}

@StringRes fun VideoFilter.label() = when (this) {
    VideoFilter.SHARP -> R.string.filter_sharp
    VideoFilter.SMOOTH -> R.string.filter_smooth
    VideoFilter.HQ -> R.string.filter_hq
    VideoFilter.LCD -> R.string.filter_lcd
    VideoFilter.CRT -> R.string.filter_crt
}

@StringRes fun NdsLanguage.label() = when (this) {
    NdsLanguage.AUTO -> R.string.language_auto
    NdsLanguage.FRENCH -> R.string.lang_fr
    NdsLanguage.ENGLISH -> R.string.lang_en
    NdsLanguage.SPANISH -> R.string.lang_es
    NdsLanguage.GERMAN -> R.string.lang_de
    NdsLanguage.ITALIAN -> R.string.lang_it
    NdsLanguage.JAPANESE -> R.string.lang_ja
}

@StringRes fun NdsLayout.label() = when (this) {
    NdsLayout.VERTICAL -> R.string.layout_vertical
    NdsLayout.SIDE_BY_SIDE -> R.string.layout_side
    NdsLayout.LARGE_SMALL -> R.string.layout_large_small
    NdsLayout.TOP_FOCUS -> R.string.layout_top
    NdsLayout.BOTTOM_FOCUS -> R.string.layout_bottom
}

@StringRes fun StartInterface.label() = when (this) {
    StartInterface.SIMPLE -> R.string.interface_simple
    StartInterface.REBOY -> R.string.interface_reboy
}

@StringRes fun BiosMode.label() = when (this) {
    BiosMode.BUILT_IN -> R.string.bios_builtin
    BiosMode.CUSTOM -> R.string.bios_custom
}

@StringRes fun BackgroundStyle.label() = when (this) {
    BackgroundStyle.CUBES -> R.string.bg_cubes
    BackgroundStyle.GRID -> R.string.bg_grid
    BackgroundStyle.STARS -> R.string.bg_stars
    BackgroundStyle.CUSTOM_IMAGE -> R.string.bg_custom
    BackgroundStyle.NONE -> R.string.bg_none
}

fun EmuButton.label(): String = when (this) {
    EmuButton.UP -> "↑"
    EmuButton.DOWN -> "↓"
    EmuButton.LEFT -> "←"
    EmuButton.RIGHT -> "→"
    EmuButton.START -> "Start"
    EmuButton.SELECT -> "Select"
    else -> name
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun formatPlayTime(ms: Long): String {
    val minutes = ms / 60000
    return if (minutes < 60) "${minutes} min" else "${minutes / 60} h ${minutes % 60} min"
}
