package ru.bruce.dispatcherinbox.assistant

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class ProjectionStartupTest {
    @Test fun startupBlackDoesNotConsumeConsentAndOnlyOneVisibleImageCanLeaveGate() {
        val startup = ProjectionStartup()
        var delivered = 0
        var recycled = 0
        val gate = OneFrameGate<Int> { recycled++ }
        gate.open("user-confirmed", { true }) { image, _ -> if (image != null) delivered++ }
        repeat(2) { assertFalse(startup.acceptsFrame(false)) }
        assertEquals(2, startup.emptyFrames)
        assertTrue(gate.live("user-confirmed"))
        assertTrue(startup.acceptsFrame(true))
        gate.finish("user-confirmed", 1, null)
        gate.finish("user-confirmed", 2, null)
        assertEquals(1, delivered)
        assertEquals(1, recycled)
        assertEquals(3_000L, ProjectionStartup.FRAME_TIMEOUT_MS)
    }

    @Test fun lostFocusNeverReturnsFrameEvenAfterTransientBlack() {
        val startup = ProjectionStartup()
        var focused = true
        var result: Int? = -1
        val recycled = mutableListOf<Int>()
        val gate = OneFrameGate<Int>(recycled::add)
        gate.open("approved", { focused }) { image, _ -> result = image }
        assertFalse(startup.acceptsFrame(false))
        focused = false
        assertFalse(gate.live("approved"))
        gate.finish("approved", 1, null)
        assertNull(result)
        assertEquals(listOf(1), recycled)
    }

    @Test fun blackRedactedBufferAndPaddingCannotPassButVisibleRgbCan() {
        val startup = ProjectionStartup()
        val w = 17
        val h = 17
        val start = 7
        val stride = w * 4 + 8
        val data = ByteBuffer.allocate(start + stride * (h - 1) + w * 4)
        data.position(start)
        for (y in 0 until h) for (x in 0 until w) data.put(start + y * stride + x * 4 + 3, 0xFF.toByte())
        // Цвет в выравнивании строки не является содержимым.
        data.put(start + w * 4 + 2, 0xFF.toByte())
        repeat(3) { assertFalse(startup.acceptsFrame(startup.hasVisibleRgb(data, w, h, stride, 4))) }
        // Даже ненулевой RGB в прозрачной точке не означает видимого изображения.
        val sample = start + 8 * stride + 9 * 4
        data.put(sample + 1, 0xF5.toByte())
        data.put(sample + 3, 0.toByte())
        assertFalse(startup.hasVisibleRgb(data, w, h, stride, 4))
        data.put(sample + 3, 0xFF.toByte())
        assertTrue(startup.hasVisibleRgb(data, w, h, stride, 4))
        assertEquals(start,data.position())
        assertEquals(3,startup.emptyFrames)
    }

    @Test fun invalidPlanesFailClosed() {
        val startup = ProjectionStartup()
        assertThrows(IllegalArgumentException::class.java) {
            startup.hasVisibleRgb(ByteBuffer.allocate(8), 11, 12, 44, 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            startup.hasVisibleRgb(ByteBuffer.allocate(500), 11, 12, 38, 4)
        }
    }
}
