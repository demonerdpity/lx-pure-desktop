package com.lxpure.desktop

import kotlin.test.*
class ChordsTest {
    @Test fun parsesModifiersAndNativeWindowsKeys() {
        assertEquals(KeyChord(0x4003,0x79),Chords.parse("Ctrl+Alt+F10"))
        assertEquals(null,Chords.parse(" "))
        assertEquals(KeyChord(0x4002,0x25),Chords.parse("Ctrl+Left"))
        assertEquals(KeyChord(0x4002,0x7B),Chords.parse("Ctrl+F12"))
        assertEquals(KeyChord(0x4002,0x21),Chords.parse("Ctrl+PageUp"))
        assertEquals(KeyChord(0x4002,0x2E),Chords.parse("Ctrl+Delete"))
    }
    @Test fun refusesCollisionsOrOverbroadBindings() {
        assertFails { Chords.parse("P") }
        assertFails { Chords.parse("Shift+P") }
        assertFails { Chords.parse("Alt+F13") }
        assertFails { Chords.parse("Ctrl+Control+A") }
        assertFails { Chords.normalize(mapOf(MediaKey.NEXT to "Ctrl+Alt+J",MediaKey.TOGGLE to "Alt+Ctrl+J")) }
    }
}
