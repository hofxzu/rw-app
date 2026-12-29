package dev.rw.console

import org.junit.Assert.*
import org.junit.Test

class DockBackdropGateTest {
    @Test fun standardUsesTranslucentMaterialWithoutLiveCapture() {
        val standard=DockRenderMode.STANDARD
        assertTrue(standard.glass)
        assertFalse(standard.capture)
        assertFalse(standard.liftedLens)
    }
    @Test fun onlyMaximumUsesCaptureAndLiftedGlass() {
        assertTrue(DockRenderMode.MAXIMUM.glass)
        assertTrue(DockRenderMode.MAXIMUM.capture)
        assertTrue(DockRenderMode.MAXIMUM.liftedLens)
        assertFalse(DockRenderMode.OFF.glass)
        assertFalse(DockRenderMode.OFF.capture)
        assertFalse(DockRenderMode.OFF.liftedLens)
    }
    @Test fun persistedChoiceOrDefault() {
        DockRenderMode.entries.forEach {assertEquals(it,DockRenderMode.fromWire(it.wire))}
        assertEquals(DockRenderMode.STANDARD,DockRenderMode.fromWire(null))
        assertEquals(DockRenderMode.STANDARD,DockRenderMode.fromWire("unknown"))
    }
}
