package com.lxpure.desktop

import kotlin.test.*
class ChordsTest {
    @Test fun parsesModifiersAndNativeWindowsKeys() {
        assertEquals(KeyChord(0x4003,0x79),Chords.parse("Ctrl+Alt+F10"))
        assertEquals(null,Chords.parse(" "))
        assertEquals(KeyChord(0x4002,0x25),Chords.parse("Ctrl+Left"))
    }
    @Test fun refusesCollisionsOrOverbroadBindings() {
        assertFails { Chords.parse("P") }
        assertFails { Chords.parse("Shift+P") }
        assertFails { Chords.parse("Alt+F12") }
        assertFails { Chords.parse("Ctrl+Control+A") }
        assertFails { Chords.normalize(mapOf(MediaKey.NEXT to "Ctrl+Alt+J",MediaKey.TOGGLE to "Alt+Ctrl+J")) }
    }
}
