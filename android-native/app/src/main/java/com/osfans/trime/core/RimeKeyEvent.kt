package com.osfans.trime.core

data class RimeKeyEvent(
    val value: Int,
    val modifiers: Int,
    val repr: String,
) {
    override fun toString(): String = repr

    companion object {
        @JvmStatic
        external fun parse(repr: String): RimeKeyEvent

        @JvmStatic
        external fun getKeycodeByName(name: String): Int

        @JvmStatic
        external fun getModifierByName(name: String): Int
    }
}
