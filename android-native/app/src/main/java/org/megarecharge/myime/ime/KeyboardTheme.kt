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
    val popupBorder: Int,
)

object KeyboardTheme {
    // 微信输入法风格：极简浅灰底 + 纯白键帽 + 标志微信绿
    private val LIGHT = KeyboardPalette(
        bg = Color.parseColor("#ECECEC"),
        toolbarBg = Color.parseColor("#F7F7F7"),
        keyBg = Color.parseColor("#FFFFFF"),
        keyPressedBg = Color.parseColor("#D9DCE0"),
        funcKeyBg = Color.parseColor("#D8DBE0"),
        funcKeyPressedBg = Color.parseColor("#C4C8CF"),
        accentBg = Color.parseColor("#07C160"),
        accentPressedBg = Color.parseColor("#06AD56"),
        keyText = Color.parseColor("#191919"),
        hintText = Color.parseColor("#8C8C8C"),
        funcText = Color.parseColor("#2E2E2E"),
        accentText = Color.WHITE,
        candidateText = Color.parseColor("#191919"),
        candidateFirstBg = Color.parseColor("#E6F8EE"),
        candidateFirstText = Color.parseColor("#06A853"),
        divider = Color.parseColor("#DFDFDF"),
        shadow = Color.parseColor("#24000000"),
        popupBg = Color.parseColor("#FFFFFF"),
        popupText = Color.parseColor("#191919"),
        popupBorder = Color.parseColor("#D8D8D8"),
    )

    // 微信输入法暗黑风格
    private val DARK = KeyboardPalette(
        bg = Color.parseColor("#141414"),
        toolbarBg = Color.parseColor("#1C1C1C"),
        keyBg = Color.parseColor("#2E2E2E"),
        keyPressedBg = Color.parseColor("#424242"),
        funcKeyBg = Color.parseColor("#232323"),
        funcKeyPressedBg = Color.parseColor("#353535"),
        accentBg = Color.parseColor("#07C160"),
        accentPressedBg = Color.parseColor("#06AD56"),
        keyText = Color.parseColor("#F2F2F2"),
        hintText = Color.parseColor("#8A8A8A"),
        funcText = Color.parseColor("#D6D6D6"),
        accentText = Color.WHITE,
        candidateText = Color.parseColor("#EAEAEA"),
        candidateFirstBg = Color.parseColor("#173624"),
        candidateFirstText = Color.parseColor("#2AD178"),
        divider = Color.parseColor("#2A2A2A"),
        shadow = Color.parseColor("#55000000"),
        popupBg = Color.parseColor("#3A3A3A"),
        popupText = Color.WHITE,
        popupBorder = Color.parseColor("#505050"),
    )

    private val MIST = KeyboardPalette(
        bg = Color.parseColor("#E5ECF5"),
        toolbarBg = Color.parseColor("#F2F6FB"),
        keyBg = Color.parseColor("#FFFFFF"),
        keyPressedBg = Color.parseColor("#D4E2F4"),
        funcKeyBg = Color.parseColor("#D2DEEE"),
        funcKeyPressedBg = Color.parseColor("#BFCFE6"),
        accentBg = Color.parseColor("#1677FF"),
        accentPressedBg = Color.parseColor("#0E62D9"),
        keyText = Color.parseColor("#142033"),
        hintText = Color.parseColor("#7A8BA3"),
        funcText = Color.parseColor("#283B57"),
        accentText = Color.WHITE,
        candidateText = Color.parseColor("#142033"),
        candidateFirstBg = Color.parseColor("#E0EEFF"),
        candidateFirstText = Color.parseColor("#1677FF"),
        divider = Color.parseColor("#D4DFEC"),
        shadow = Color.parseColor("#1F142033"),
        popupBg = Color.parseColor("#FFFFFF"),
        popupText = Color.parseColor("#142033"),
        popupBorder = Color.parseColor("#C7D6EA"),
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
