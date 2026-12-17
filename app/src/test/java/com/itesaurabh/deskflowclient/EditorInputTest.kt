package com.itesaurabh.deskflowclient

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorInputTest {
    @Test fun commitsDesktopCharactersUnchanged() {
        for (c in "Ahoj Žilina! čťšô €") {
            assertEquals(EditorCommand.Text(c.toString()), editorCommand(c.code, KeyModifier.SHIFT, 0))
        }
        val mask = KeyModifier.CONTROL or KeyModifier.ALT or KeyModifier.ALT_GR
        assertEquals(EditorCommand.Text("@"), editorCommand('@'.code, editorModifiers(mask), 0))
    }

    @Test fun handlesEditingKeysAndSelection() {
        assertEquals(EditorCommand.Press(KeyEvent.KEYCODE_DEL, 0), editorCommand(KeyId.BACKSPACE, 0, 0))
        assertEquals(EditorCommand.Press(KeyEvent.KEYCODE_FORWARD_DEL, 0), editorCommand(KeyId.DELETE, 0, 0))
        assertEquals(EditorCommand.Press(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_SHIFT_ON),
            editorCommand(KeyId.LEFT, KeyModifier.SHIFT, 0))
    }

    @Test fun respectsEditorEnterPolicy() {
        val search = EditorInfo.IME_ACTION_SEARCH
        val enter = EditorCommand.Press(KeyEvent.KEYCODE_ENTER, 0)
        assertEquals(EditorCommand.Action(search), editorCommand(KeyId.RETURN, 0, search))
        assertEquals(enter, editorCommand(KeyId.RETURN, 0, EditorInfo.IME_FLAG_NO_ENTER_ACTION or search))
        assertEquals(enter, editorCommand(KeyId.RETURN, 0, EditorInfo.IME_ACTION_NONE))
    }

    @Test fun shortcutsAreNeverCommittedAsText() {
        for (id in listOf(1, 'a'.code, 'A'.code)) {
            assertEquals(EditorCommand.Menu(android.R.id.selectAll), editorCommand(id, KeyModifier.CONTROL, 0))
        }
        assertNull(editorCommand(KeyId.TAB, KeyModifier.ALT, 0))
        assertNull(editorCommand('h'.code, KeyModifier.SUPER, 0))
        assertNull(editorCommand('q'.code, KeyModifier.CONTROL, 0))
    }
}
