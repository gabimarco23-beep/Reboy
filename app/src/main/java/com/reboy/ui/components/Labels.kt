package com.reboy.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.StringRes
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.BackgroundStyle
import com.reboy.data.BiosMode
import com.reboy.data.N3dsAudioEmulation
import com.reboy.data.N3dsGraphicsApi
import com.reboy.data.N3dsPreset
import com.reboy.data.N3dsRegion
import com.reboy.data.N3dsRightAnalog
import com.reboy.data.N3dsStereoMode
import com.reboy.data.N3dsTextureFilter
import com.reboy.data.N3dsTextureSampling
import com.reboy.data.NdsLanguage
import com.reboy.data.NdsLayout
import com.reboy.data.PadSkin
import com.reboy.data.ScaleMode
import com.reboy.data.StartInterface
import com.reboy.data.VibrationStrength
import com.reboy.data.VideoFilter

@StringRes fun ScaleMode.label() = when (this) {
    ScaleMode.FIT -> R.string.scale_fit
    ScaleMode.STRETCH -> R.string.scale_stretch
    ScaleMode.INTEGER -> R.string.scale_integer
}

@StringRes fun VideoFilter.label() = when (this) {
    VideoFilter.SHARP -> R.string.filter_sharp
    VideoFilter.SMOOTH -> R.string.filter_smooth
    VideoFilter.ANIME4K -> R.string.filter_anime4k
    VideoFilter.HQ -> R.string.filter_hq
    VideoFilter.LCD -> R.string.filter_lcd
    VideoFilter.CRT -> R.string.filter_crt
}

@StringRes fun VibrationStrength.label() = when (this) {
    VibrationStrength.LIGHT -> R.string.vibration_light
    VibrationStrength.MEDIUM -> R.string.vibration_medium
    VibrationStrength.STRONG -> R.string.vibration_strong
}

@StringRes fun PadSkin.label() = when (this) {
    PadSkin.AZAHAR -> R.string.pad_skin_azahar
    PadSkin.GLASS -> R.string.pad_skin_glass
    PadSkin.CLASSIC_RETRO -> R.string.pad_skin_retro
    PadSkin.NEON -> R.string.pad_skin_neon
    PadSkin.MINIMAL -> R.string.pad_skin_minimal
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

@StringRes fun N3dsGraphicsApi.label() = when (this) {
    N3dsGraphicsApi.OPENGL -> R.string.n3ds_api_opengl
    N3dsGraphicsApi.VULKAN -> R.string.n3ds_api_vulkan
    N3dsGraphicsApi.SOFTWARE -> R.string.n3ds_api_software
}

@StringRes fun N3dsPreset.label() = when (this) {
    N3dsPreset.SMOOTH -> R.string.n3ds_preset_smooth
    N3dsPreset.BALANCED -> R.string.n3ds_preset_balanced
    N3dsPreset.BEAUTIFUL -> R.string.n3ds_preset_beautiful
    N3dsPreset.MAXIMUM -> R.string.n3ds_preset_maximum
}

@StringRes fun N3dsTextureFilter.label() = when (this) {
    N3dsTextureFilter.NONE -> R.string.n3ds_tex_filter_none
    N3dsTextureFilter.ANIME4K -> R.string.n3ds_tex_filter_anime4k
    N3dsTextureFilter.BICUBIC -> R.string.n3ds_tex_filter_bicubic
    N3dsTextureFilter.SCALE_FORCE -> R.string.n3ds_tex_filter_scaleforce
    N3dsTextureFilter.XBRZ -> R.string.n3ds_tex_filter_xbrz
    N3dsTextureFilter.MMPX -> R.string.n3ds_tex_filter_mmpx
}

@StringRes fun N3dsTextureSampling.label() = when (this) {
    N3dsTextureSampling.GAME_CONTROLLED -> R.string.n3ds_tex_sampling_game
    N3dsTextureSampling.NEAREST -> R.string.n3ds_tex_sampling_nearest
    N3dsTextureSampling.LINEAR -> R.string.n3ds_tex_sampling_linear
}

@StringRes fun N3dsAudioEmulation.label() = when (this) {
    N3dsAudioEmulation.HLE -> R.string.n3ds_audio_hle
    N3dsAudioEmulation.LLE -> R.string.n3ds_audio_lle
    N3dsAudioEmulation.LLE_MULTITHREAD -> R.string.n3ds_audio_lle_mt
}

@StringRes fun N3dsRegion.label() = when (this) {
    N3dsRegion.AUTO -> R.string.language_auto
    N3dsRegion.EUROPE -> R.string.n3ds_region_europe
    N3dsRegion.USA -> R.string.n3ds_region_usa
    N3dsRegion.JAPAN -> R.string.n3ds_region_japan
    N3dsRegion.AUSTRALIA -> R.string.n3ds_region_australia
    N3dsRegion.CHINA -> R.string.n3ds_region_china
    N3dsRegion.KOREA -> R.string.n3ds_region_korea
    N3dsRegion.TAIWAN -> R.string.n3ds_region_taiwan
}

@StringRes fun N3dsStereoMode.label() = when (this) {
    N3dsStereoMode.OFF -> R.string.n3ds_stereo_off
    N3dsStereoMode.SIDE_BY_SIDE -> R.string.n3ds_stereo_sbs
    N3dsStereoMode.SIDE_BY_SIDE_FULL -> R.string.n3ds_stereo_sbs_full
    N3dsStereoMode.ANAGLYPH -> R.string.n3ds_stereo_anaglyph
    N3dsStereoMode.INTERLACED -> R.string.n3ds_stereo_interlaced
    N3dsStereoMode.REVERSE_INTERLACED -> R.string.n3ds_stereo_rev_interlaced
    N3dsStereoMode.CARDBOARD -> R.string.n3ds_stereo_cardboard
}

@StringRes fun N3dsRightAnalog.label() = when (this) {
    N3dsRightAnalog.C_STICK_AND_TOUCH -> R.string.n3ds_analog_both
    N3dsRightAnalog.C_STICK -> R.string.n3ds_analog_cstick
    N3dsRightAnalog.TOUCH -> R.string.n3ds_analog_touch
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

fun EmuButton.label(platform: Platform): String = when (this) {
    EmuButton.UP -> "↑"
    EmuButton.DOWN -> "↓"
    EmuButton.LEFT -> "←"
    EmuButton.RIGHT -> "→"
    EmuButton.START -> "Start"
    EmuButton.SELECT -> "Select"
    EmuButton.ZL -> if (platform == Platform.N64) "Z" else name
    EmuButton.C_UP -> "C ↑"
    EmuButton.C_DOWN -> "C ↓"
    EmuButton.C_LEFT -> "C ←"
    EmuButton.C_RIGHT -> "C →"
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
