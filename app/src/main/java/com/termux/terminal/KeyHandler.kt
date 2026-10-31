package com.termux.terminal

import android.view.KeyEvent.*

/** The bytes that a key sends to the program, as xterm sends them. */
object KeyHandler {
    const val KEYMOD_ALT = 0x80000000.toInt()
    const val KEYMOD_CTRL = 0x40000000
    const val KEYMOD_SHIFT = 0x20000000
    const val KEYMOD_NUM_LOCK = 0x10000000

    private const val ESC = "\u001b"

    /**
     * termcap names to an Android key code and modifiers. Programs ask for them with XTGETTCAP (DCS + q).
     * terminfo: http://pubs.opengroup.org/onlinepubs/7990989799/xcurses/terminfo.html
     * termcap: http://man7.org/linux/man-pages/man5/termcap.5.html
     */
    private val TERMCAP_TO_KEYCODE = hashMapOf(
        "%i" to (KEYMOD_SHIFT or KEYCODE_DPAD_RIGHT),
        "#2" to (KEYMOD_SHIFT or KEYCODE_MOVE_HOME),
        "#4" to (KEYMOD_SHIFT or KEYCODE_DPAD_LEFT),
        "*7" to (KEYMOD_SHIFT or KEYCODE_MOVE_END),

        "k1" to KEYCODE_F1,
        "k2" to KEYCODE_F2,
        "k3" to KEYCODE_F3,
        "k4" to KEYCODE_F4,
        "k5" to KEYCODE_F5,
        "k6" to KEYCODE_F6,
        "k7" to KEYCODE_F7,
        "k8" to KEYCODE_F8,
        "k9" to KEYCODE_F9,
        "k;" to KEYCODE_F10,
        "F1" to KEYCODE_F11,
        "F2" to KEYCODE_F12,
        "F3" to (KEYMOD_SHIFT or KEYCODE_F1),
        "F4" to (KEYMOD_SHIFT or KEYCODE_F2),
        "F5" to (KEYMOD_SHIFT or KEYCODE_F3),
        "F6" to (KEYMOD_SHIFT or KEYCODE_F4),
        "F7" to (KEYMOD_SHIFT or KEYCODE_F5),
        "F8" to (KEYMOD_SHIFT or KEYCODE_F6),
        "F9" to (KEYMOD_SHIFT or KEYCODE_F7),
        "FA" to (KEYMOD_SHIFT or KEYCODE_F8),
        "FB" to (KEYMOD_SHIFT or KEYCODE_F9),
        "FC" to (KEYMOD_SHIFT or KEYCODE_F10),
        "FD" to (KEYMOD_SHIFT or KEYCODE_F11),
        "FE" to (KEYMOD_SHIFT or KEYCODE_F12),

        "kb" to KEYCODE_DEL, // backspace

        "kd" to KEYCODE_DPAD_DOWN, // terminfo kcud1
        "kh" to KEYCODE_MOVE_HOME,
        "kl" to KEYCODE_DPAD_LEFT,
        "kr" to KEYCODE_DPAD_RIGHT,

        // The keypad: K1 home, K3 page up, K4 end, K5 page down.
        "K1" to KEYCODE_MOVE_HOME,
        "K3" to KEYCODE_PAGE_UP,
        "K4" to KEYCODE_MOVE_END,
        "K5" to KEYCODE_PAGE_DOWN,

        "ku" to KEYCODE_DPAD_UP,

        "kB" to (KEYMOD_SHIFT or KEYCODE_TAB), // terminfo kcbt: back tab
        "kD" to KEYCODE_FORWARD_DEL, // terminfo kdch1: delete character
        "kDN" to (KEYMOD_SHIFT or KEYCODE_DPAD_DOWN), // not standard: shift down
        "kF" to (KEYMOD_SHIFT or KEYCODE_DPAD_DOWN), // terminfo kind: scroll forward
        "kI" to KEYCODE_INSERT,
        "kN" to KEYCODE_PAGE_UP,
        "kP" to KEYCODE_PAGE_DOWN,
        "kR" to (KEYMOD_SHIFT or KEYCODE_DPAD_UP), // terminfo kri: scroll backward
        "kUP" to (KEYMOD_SHIFT or KEYCODE_DPAD_UP), // not standard: shift up

        "@7" to KEYCODE_MOVE_END,
        "@8" to KEYCODE_NUMPAD_ENTER,
    )

    @JvmStatic fun getCodeFromTermcap(termcap: String, cursorKeysApplication: Boolean, keypadApplication: Boolean): String? {
        val keyCodeAndMod = TERMCAP_TO_KEYCODE[termcap] ?: return null
        val mods = KEYMOD_SHIFT or KEYMOD_CTRL or KEYMOD_ALT or KEYMOD_NUM_LOCK
        return getCode(keyCodeAndMod and mods.inv(), keyCodeAndMod and mods, cursorKeysApplication, keypadApplication)
    }

    @JvmStatic fun getCode(keyCode: Int, keyModeIn: Int, cursorApp: Boolean, keypadApplication: Boolean): String? {
        val numLockOn = keyModeIn and KEYMOD_NUM_LOCK != 0
        val keyMode = keyModeIn and KEYMOD_NUM_LOCK.inv()

        // A cursor key: SS3 in cursor application mode, CSI in normal mode, CSI 1;mod with modifiers.
        fun cursor(c: Char) = if (keyMode == 0) (if (cursorApp) "${ESC}O$c" else "$ESC[$c") else transformForModifiers("$ESC[1", keyMode, c)
        // A keypad key: SS3 in keypad application mode, else its own text.
        fun keypad(c: Char, text: String) = if (keypadApplication) transformForModifiers("${ESC}O", keyMode, c) else text

        return when (keyCode) {
            KEYCODE_DPAD_CENTER -> "\r"

            KEYCODE_DPAD_UP -> cursor('A')
            KEYCODE_DPAD_DOWN -> cursor('B')
            KEYCODE_DPAD_RIGHT -> cursor('C')
            KEYCODE_DPAD_LEFT -> cursor('D')

            // Android sends KEYCODE_HOME only to the system. A Logitech k810 sends KEYCODE_MOVE_HOME for Fn+Left.
            KEYCODE_MOVE_HOME -> cursor('H')
            KEYCODE_MOVE_END -> cursor('F')

            // F1 to F4 send the vt100 form (ESC O P to ESC O S). Vim knows both forms.
            KEYCODE_F1 -> if (keyMode == 0) "${ESC}OP" else transformForModifiers("$ESC[1", keyMode, 'P')
            KEYCODE_F2 -> if (keyMode == 0) "${ESC}OQ" else transformForModifiers("$ESC[1", keyMode, 'Q')
            KEYCODE_F3 -> if (keyMode == 0) "${ESC}OR" else transformForModifiers("$ESC[1", keyMode, 'R')
            KEYCODE_F4 -> if (keyMode == 0) "${ESC}OS" else transformForModifiers("$ESC[1", keyMode, 'S')
            KEYCODE_F5 -> transformForModifiers("$ESC[15", keyMode, '~')
            KEYCODE_F6 -> transformForModifiers("$ESC[17", keyMode, '~')
            KEYCODE_F7 -> transformForModifiers("$ESC[18", keyMode, '~')
            KEYCODE_F8 -> transformForModifiers("$ESC[19", keyMode, '~')
            KEYCODE_F9 -> transformForModifiers("$ESC[20", keyMode, '~')
            KEYCODE_F10 -> transformForModifiers("$ESC[21", keyMode, '~')
            KEYCODE_F11 -> transformForModifiers("$ESC[23", keyMode, '~')
            KEYCODE_F12 -> transformForModifiers("$ESC[24", keyMode, '~')

            KEYCODE_SYSRQ -> "$ESC[32~" // Print
            KEYCODE_BREAK -> "$ESC[34~" // Pause

            KEYCODE_ESCAPE, KEYCODE_BACK -> ESC

            KEYCODE_INSERT -> transformForModifiers("$ESC[2", keyMode, '~')
            KEYCODE_FORWARD_DEL -> transformForModifiers("$ESC[3", keyMode, '~')

            KEYCODE_PAGE_UP -> "$ESC[5~"
            KEYCODE_PAGE_DOWN -> "$ESC[6~"
            // As xterm and gnome-terminal: DEL, or BS with Ctrl. Alt adds an escape.
            KEYCODE_DEL -> (if (keyMode and KEYMOD_ALT == 0) "" else ESC) + (if (keyMode and KEYMOD_CTRL == 0) "\u007F" else "\b")
            KEYCODE_NUM_LOCK -> if (keypadApplication) "${ESC}OP" else null
            // Without Ctrl, null: the key goes through normal input (for example a combining accent).
            KEYCODE_SPACE -> if (keyMode and KEYMOD_CTRL == 0) null else "\u0000"
            // Shift+Tab is back tab.
            KEYCODE_TAB -> if (keyMode and KEYMOD_SHIFT == 0) "\t" else "$ESC[Z"
            KEYCODE_ENTER -> if (keyMode and KEYMOD_ALT == 0) "\r" else "$ESC\r"

            KEYCODE_NUMPAD_ENTER -> keypad('M', "\n")
            KEYCODE_NUMPAD_MULTIPLY -> keypad('j', "*")
            KEYCODE_NUMPAD_ADD -> keypad('k', "+")
            KEYCODE_NUMPAD_COMMA -> ","
            KEYCODE_NUMPAD_DOT -> if (numLockOn) (if (keypadApplication) "${ESC}On" else ".") else transformForModifiers("$ESC[3", keyMode, '~')
            KEYCODE_NUMPAD_SUBTRACT -> keypad('m', "-")
            KEYCODE_NUMPAD_DIVIDE -> keypad('o', "/")
            // With Num Lock off, the digits are the navigation keys printed on them.
            KEYCODE_NUMPAD_0 -> if (numLockOn) keypad('p', "0") else transformForModifiers("$ESC[2", keyMode, '~')
            KEYCODE_NUMPAD_1 -> if (numLockOn) keypad('q', "1") else cursor('F')
            KEYCODE_NUMPAD_2 -> if (numLockOn) keypad('r', "2") else cursor('B')
            KEYCODE_NUMPAD_3 -> if (numLockOn) keypad('s', "3") else "$ESC[6~"
            KEYCODE_NUMPAD_4 -> if (numLockOn) keypad('t', "4") else cursor('D')
            KEYCODE_NUMPAD_5 -> keypad('u', "5")
            KEYCODE_NUMPAD_6 -> if (numLockOn) keypad('v', "6") else cursor('C')
            KEYCODE_NUMPAD_7 -> if (numLockOn) keypad('w', "7") else cursor('H')
            KEYCODE_NUMPAD_8 -> if (numLockOn) keypad('x', "8") else cursor('A')
            KEYCODE_NUMPAD_9 -> if (numLockOn) keypad('y', "9") else "$ESC[5~"
            KEYCODE_NUMPAD_EQUALS -> keypad('X', "=")
            else -> null
        }
    }

    /** Adds the xterm modifier number (2 to 8) before the last char. No known modifier: no number. */
    private fun transformForModifiers(start: String, keymod: Int, lastChar: Char): String {
        val modifier = when (keymod) {
            KEYMOD_SHIFT -> 2
            KEYMOD_ALT -> 3
            KEYMOD_SHIFT or KEYMOD_ALT -> 4
            KEYMOD_CTRL -> 5
            KEYMOD_SHIFT or KEYMOD_CTRL -> 6
            KEYMOD_ALT or KEYMOD_CTRL -> 7
            KEYMOD_SHIFT or KEYMOD_ALT or KEYMOD_CTRL -> 8
            else -> return start + lastChar
        }
        return "$start;$modifier$lastChar"
    }
}
