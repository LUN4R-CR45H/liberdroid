// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.view.KeyEvent

/** X11 keysyms used by RFB (RFC 6143) for the keys Windows understands. */
object Keysym {
    const val BACKSPACE = 0xFF08
    const val TAB = 0xFF09
    const val RETURN = 0xFF0D
    const val ESCAPE = 0xFF1B
    const val DELETE = 0xFFFF
    const val HOME = 0xFF50
    const val LEFT = 0xFF51
    const val UP = 0xFF52
    const val RIGHT = 0xFF53
    const val DOWN = 0xFF54
    const val PAGE_UP = 0xFF55
    const val PAGE_DOWN = 0xFF56
    const val END = 0xFF57
    const val INSERT = 0xFF63
    const val SHIFT_L = 0xFFE1
    const val SHIFT_R = 0xFFE2
    const val CONTROL_L = 0xFFE3
    const val CONTROL_R = 0xFFE4
    const val ALT_L = 0xFFE9
    const val ALT_R = 0xFFEA
    const val MENU = 0xFF67

    /** Keysym for a typed character; Latin-1 is identity, other Unicode is 0x01000000 | code point. */
    fun fromChar(c: Char): Int = when (c) {
        '\n', '\r' -> RETURN
        '\t' -> TAB
        '\b' -> BACKSPACE
        '\u001b' -> ESCAPE
        '\u007f' -> DELETE
        else -> if (c.code in 0x20..0x7e || c.code in 0xa0..0xff) c.code else 0x01000000 or c.code
    }

    /** Sends one typed character, including Shift where a US keyboard needs it. */
    fun typeChar(client: VncClient, c: Char) {
        val shifted = SHIFTED[c]
        when {
            c == '\n' || c == '\r' -> client.tapKey(RETURN)
            c == '\t' -> client.tapKey(TAB)
            c == '\b' -> client.tapKey(BACKSPACE)
            c == '\u001b' -> client.tapKey(ESCAPE)
            c == '\u007f' -> client.tapKey(DELETE)
            shifted != null -> {
                client.key(SHIFT_L, true)
                client.tapKey(shifted.code)
                client.key(SHIFT_L, false)
            }
            c in 'A'..'Z' -> {
                client.key(SHIFT_L, true)
                client.tapKey(c.lowercaseChar().code)
                client.key(SHIFT_L, false)
            }
            c.code in 0x20..0x7e -> client.tapKey(c.code)
            c.code >= 0xa0 -> client.tapKey(0x01000000 or c.code)
        }
    }

    private val SHIFTED: Map<Char, Char> = mapOf(
        '!' to '1', '@' to '2', '#' to '3', '$' to '4', '%' to '5', '^' to '6',
        '&' to '7', '*' to '8', '(' to '9', ')' to '0', '_' to '-', '+' to '=',
        '{' to '[', '}' to ']', '|' to '\\', ':' to ';', '"' to '\'', '<' to ',',
        '>' to '.', '?' to '/', '~' to '`',
    )

    fun fromKeyEvent(event: KeyEvent): Int? {
        val keyCode = event.keyCode
        val special = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RETURN
            KeyEvent.KEYCODE_DEL -> BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> DELETE
            KeyEvent.KEYCODE_TAB -> TAB
            KeyEvent.KEYCODE_ESCAPE -> ESCAPE
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_MOVE_HOME -> HOME
            KeyEvent.KEYCODE_MOVE_END -> END
            KeyEvent.KEYCODE_PAGE_UP -> PAGE_UP
            KeyEvent.KEYCODE_PAGE_DOWN -> PAGE_DOWN
            KeyEvent.KEYCODE_INSERT -> INSERT
            KeyEvent.KEYCODE_SHIFT_LEFT -> SHIFT_L
            KeyEvent.KEYCODE_SHIFT_RIGHT -> SHIFT_R
            KeyEvent.KEYCODE_CTRL_LEFT -> CONTROL_L
            KeyEvent.KEYCODE_CTRL_RIGHT -> CONTROL_R
            KeyEvent.KEYCODE_ALT_LEFT -> ALT_L
            KeyEvent.KEYCODE_ALT_RIGHT -> ALT_R
            KeyEvent.KEYCODE_MENU -> MENU
            KeyEvent.KEYCODE_F1 -> 0xFFBE
            KeyEvent.KEYCODE_F2 -> 0xFFBF
            KeyEvent.KEYCODE_F3 -> 0xFFC0
            KeyEvent.KEYCODE_F4 -> 0xFFC1
            KeyEvent.KEYCODE_F5 -> 0xFFC2
            KeyEvent.KEYCODE_F6 -> 0xFFC3
            KeyEvent.KEYCODE_F7 -> 0xFFC4
            KeyEvent.KEYCODE_F8 -> 0xFFC5
            KeyEvent.KEYCODE_F9 -> 0xFFC6
            KeyEvent.KEYCODE_F10 -> 0xFFC7
            KeyEvent.KEYCODE_F11 -> 0xFFC8
            KeyEvent.KEYCODE_F12 -> 0xFFC9
            KeyEvent.KEYCODE_SPACE -> 0x20
            KeyEvent.KEYCODE_COMMA -> ','.code
            KeyEvent.KEYCODE_PERIOD -> '.'.code
            KeyEvent.KEYCODE_MINUS -> '-'.code
            KeyEvent.KEYCODE_EQUALS -> '='.code
            KeyEvent.KEYCODE_LEFT_BRACKET -> '['.code
            KeyEvent.KEYCODE_RIGHT_BRACKET -> ']'.code
            KeyEvent.KEYCODE_BACKSLASH -> '\\'.code
            KeyEvent.KEYCODE_SEMICOLON -> ';'.code
            KeyEvent.KEYCODE_APOSTROPHE -> '\''.code
            KeyEvent.KEYCODE_SLASH -> '/'.code
            KeyEvent.KEYCODE_GRAVE -> '`'.code
            KeyEvent.KEYCODE_AT -> '@'.code
            KeyEvent.KEYCODE_POUND -> '#'.code
            KeyEvent.KEYCODE_STAR -> '*'.code
            KeyEvent.KEYCODE_PLUS -> '+'.code
            else -> null
        }
        if (special != null) return special
        if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            return 'a'.code + (keyCode - KeyEvent.KEYCODE_A)
        }
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            return '0'.code + (keyCode - KeyEvent.KEYCODE_0)
        }
        val ch = event.unicodeChar
        if (ch != 0) {
            val c = ch.toChar()
            if (!c.isISOControl()) return fromChar(c)
        }
        return null
    }
}
