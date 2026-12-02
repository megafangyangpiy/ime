package org.megarecharge.myime.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import org.megarecharge.myime.data.KeyboardThemeId

data class KeyboardPalette(
    val bg: Int,
    val toolbarBg: Int,
    val keyBg: Int,
    val keyPressedBg: Int,
    val funcKeyBg: Int,
    val funcKeyPressedBg: Int,
    val accentBg: Int,
    val accentPressedBg: Int,
    val keyText: Int,
    val hintText: Int,
    val funcText: Int,
    val accentText: Int,
    val candidateText: Int,
    val candidateFirstBg: Int,
    val candidateFirstText: Int,
    val divider: Int,
    val shadow: Int,
    val popupBg: Int,
    val popupText: Int,
)

object KeyboardTheme {
    private val LIGHT = KeyboardPalette(
        bg = Color.parseColor("#ECEFF5"),
        toolbarBg = Color.parseColor("#F5F7FB"),
        keyBg = Color.parseColor("#FFFFFF"),
        keyPressedBg = Color.parseColor("#DCE6F8"),
        funcKeyBg = Color.parseColor("#D8E0EE"),
        funcKeyPressedBg = Color.parseColor("#C5D1E6"),
        accentBg = Color.parseColor("#2563EB"),
        accentPressedBg = Color.parseColor("#1D4ED8"),
        keyText = Color.parseColor("#111827"),
        hintText = Color.parseColor("#8A94A6"),
        funcText = Color.parseColor("#334155"),
        accentText = Color.WHITE,
        candidateText = Color.parseColor("#1F2937"),
        candidateFirstBg = Color.parseColor("#DBEAFE"),
        candidateFirstText = Color.parseColor("#1D4ED8"),
        divider = Color.parseColor("#DDE3EE"),
        shadow = Color.parseColor("#180F172A"),
        popupBg = Color.parseColor("#1E293B"),
        popupText = Color.WHITE,
    )

    private val DARK = KeyboardPalette(
        bg = Color.parseColor("#0D1117"),
        toolbarBg = Color.parseColor("#121824"),
        keyBg = Color.parseColor("#212836"),
        keyPressedBg = Color.parseColor("#334155"),
        funcKeyBg = Color.parseColor("#171D29"),
        funcKeyPressedBg = Color.parseColor("#283244"),
        accentBg = Color.parseColor("#3B82F6"),
        accentPressedBg = Color.parseColor("#2563EB"),
        keyText = Color.parseColor("#F3F4F6"),
        hintText = Color.parseColor("#7C889C"),
        funcText = Color.parseColor("#CBD5E1"),
        accentText = Color.WHITE,
        candidateText = Color.parseColor("#E5E7EB"),
        candidateFirstBg = Color.parseColor("#1D3557"),
        candidateFirstText = Color.parseColor("#93C5FD"),
        divider = Color.parseColor("#1F2937"),
        shadow = Color.parseColor("#44000000"),
        popupBg = Color.parseColor("#3B82F6"),
        popupText = Color.WHITE,
    )

    private val MIST = KeyboardPalette(
        bg = Color.parseColor("#E2EAF6"),
        toolbarBg = Color.parseColor("#EDF2FB"),
        keyBg = Color.parseColor("#FAFBFD"),
        keyPressedBg = Color.parseColor("#CFE0FA"),
        funcKeyBg = Color.parseColor("#CCD8EC"),
        funcKeyPressedBg = Color.parseColor("#B8C8E3"),
        accentBg = Color.parseColor("#1D4ED8"),
        accentPressedBg = Color.parseColor("#1E40AF"),
        keyText = Color.parseColor("#0F172A"),
        hintText = Color.parseColor("#64748B"),
        funcText = Color.parseColor("#1E3A5F"),
        accentText = Color.WHITE,
        candidateText = Color.parseColor("#0F172A"),
        candidateFirstBg = Color.parseColor("#BFDBFE"),
        candidateFirstText = Color.parseColor("#1E40AF"),
        divider = Color.parseColor("#CBD5E1"),
        shadow = Color.parseColor("#1A1E3A5F"),
        popupBg = Color.parseColor("#1E3A8A"),
        popupText = Color.WHITE,
    )

    fun resolve(context: Context, themeId: KeyboardThemeId): KeyboardPalette = when (themeId) {
        KeyboardThemeId.LIGHT -> LIGHT
        KeyboardThemeId.DARK -> DARK
        KeyboardThemeId.MIST -> MIST
        KeyboardThemeId.AUTO -> {
            val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            if (night) DARK else LIGHT
        }
    }
}
