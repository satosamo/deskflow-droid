package com.itesaurabh.deskflowclient

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi

// Windows can send Ctrl+Alt alongside AltGr for a printable character.
internal fun editorModifiers(mask: Int): Int =
    if (mask and KeyModifier.ALT_GR != 0) mask and (KeyModifier.CONTROL or KeyModifier.ALT).inv()
    else mask

internal fun shortcutLetter(id: Int): Int = when (id) {
    in 1..26 -> 'a'.code + id - 1
    in 'A'.code..'Z'.code -> id + ('a' - 'A')
    else -> id
}

internal sealed interface EditorCommand {
    data class Text(val text: String) : EditorCommand
    data class Press(val code: Int, val meta: Int) : EditorCommand
    data class Menu(val item: Int) : EditorCommand
    data class Action(val action: Int) : EditorCommand
}

internal fun editorCommand(id: Int, mask: Int, options: Int): EditorCommand? {
    if (mask and (KeyModifier.ALT or KeyModifier.SUPER or KeyModifier.META) != 0) return null
    val ctrl = mask and KeyModifier.CONTROL != 0
    val shift = mask and KeyModifier.SHIFT != 0
    if (ctrl) {
        when (shortcutLetter(id)) {
            'a'.code -> return EditorCommand.Menu(android.R.id.selectAll)
            'c'.code -> return EditorCommand.Menu(android.R.id.copy)
            'x'.code -> return EditorCommand.Menu(android.R.id.cut)
            'v'.code -> return EditorCommand.Menu(android.R.id.paste)
            'z'.code -> return EditorCommand.Menu(if (shift) android.R.id.redo else android.R.id.undo)
            'y'.code -> return EditorCommand.Menu(android.R.id.redo)
        }
    }

    val code = when (id) {
        KeyId.BACKSPACE -> KeyEvent.KEYCODE_DEL
        KeyId.DELETE -> KeyEvent.KEYCODE_FORWARD_DEL
        KeyId.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
        KeyId.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
        KeyId.UP -> KeyEvent.KEYCODE_DPAD_UP
        KeyId.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
        KeyId.HOME -> KeyEvent.KEYCODE_MOVE_HOME
        KeyId.END -> KeyEvent.KEYCODE_MOVE_END
        KeyId.TAB -> KeyEvent.KEYCODE_TAB
        KeyId.RETURN, 0xEF8D -> {
            val action = options and EditorInfo.IME_MASK_ACTION
            if (!shift && !ctrl && options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
                action in EditorInfo.IME_ACTION_GO..EditorInfo.IME_ACTION_PREVIOUS
            ) return EditorCommand.Action(action)
            KeyEvent.KEYCODE_ENTER
        }
        else -> {
            if (ctrl || !KeyId.isPrintable(id) || id in 0xD800..0xDFFF) return null
            // Deskflow already applied the desktop keyboard layout and Shift.
            return EditorCommand.Text(String(Character.toChars(id)))
        }
    }
    val meta = (if (shift) KeyEvent.META_SHIFT_ON else 0) or
        (if (ctrl) KeyEvent.META_CTRL_ON else 0)
    return EditorCommand.Press(code, meta)
}

/** Use the active editor even when it exposes no editable accessibility node (e.g. Notes).
 * Never read the surrounding text or replay a command via both input paths. */
@RequiresApi(33)
internal fun AccessibilityService.sendToEditor(id: Int, mask: Int): Boolean {
    val ime = inputMethod ?: return false
    if (!ime.currentInputStarted) return false
    val info = ime.currentInputEditorInfo ?: return false
    val connection = ime.currentInputConnection ?: return false
    when (val command = editorCommand(id, mask, info.imeOptions) ?: return false) {
        is EditorCommand.Text -> connection.commitText(command.text, 1, null)
        is EditorCommand.Menu -> connection.performContextMenuAction(command.item)
        is EditorCommand.Action -> connection.performEditorAction(command.action)
        is EditorCommand.Press -> {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, command.code, 0, command.meta)
            connection.sendKeyEvent(down)
            connection.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
        }
    }
    return true
}
