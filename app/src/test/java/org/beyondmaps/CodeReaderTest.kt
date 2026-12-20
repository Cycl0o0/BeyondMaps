package org.beyondmaps

import org.beyondmaps.data.Http
import org.beyondmaps.data.get
import org.beyondmaps.data.list
import org.beyondmaps.data.str
import org.beyondmaps.live.CodeReader
import org.beyondmaps.live.PairCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * The codes the site draws (web/shared/qr.ts) are the ones the phone reads: testdata/qr.json holds some as the site
 * writes them, square by square, and the tests of the web version hold the same file against what it draws. Here each
 * becomes a picture as a camera gives one, and is read back.
 */
class CodeReaderTest {
    private val drawn = Http.JSON.parseToJsonElement(File("../testdata/qr.json").readText()).list.map { it["text"].str!! to it["rows"].list.map { r -> r.str!! } }

    /** A picture of a code: [scale] points a square, a quiet edge around, rows [extra] bytes longer than the picture is wide. */
    private class Picture(val light: ByteArray, val stride: Int, val width: Int, val height: Int)

    private fun picture(rows: List<String>, scale: Int, extra: Int = 0, turned: Boolean = false, paper: Int = 235, ink: Int = 30): Picture {
        val edge = 4
        val side = (rows.size + 2 * edge) * scale
        val stride = side + extra
        val light = ByteArray(stride * side) { 0x55 }
        for (y in 0 until side) for (x in 0 until side) {
            val row = y / scale - edge
            val column = x / scale - edge
            val dark = row in rows.indices && column in rows.indices && (if (turned) rows[rows.size - 1 - column][row] else rows[row][column]) == '1'
            // A screen seen by a camera is not even: lighter on one side than on the other.
            light[y * stride + x] = ((if (dark) ink else paper) - x * 20 / side).toByte()
        }
        return Picture(light, stride, side, side)
    }

    private fun read(p: Picture) = CodeReader.read(p.light, p.stride, p.width, p.height)

    @Test
    fun readsWhatTheSiteDraws() {
        assertEquals(5, drawn.size)
        for ((text, rows) in drawn) {
            assertEquals(text, read(picture(rows, 6)))
            // Rows longer than the picture is wide, as cameras give them.
            assertEquals(text, read(picture(rows, 5, extra = 24)))
            // The phone held on its side.
            assertEquals(text, read(picture(rows, 7, turned = true)))
            // Small in the picture, and dim.
            assertEquals(text, read(picture(rows, 3, paper = 170, ink = 60)))
        }
    }

    @Test
    fun theCodeOfAPairingIsOneOfThem() {
        val link = drawn.first { "#pair:" in it.first }
        assertNotNull(PairCode.parse(read(picture(link.second, 4))!!))
    }

    @Test
    fun readsNothingWhereThereIsNoCode() {
        assertNull(CodeReader.read(ByteArray(320 * 240) { 0x70 }, 320, 320, 240))
        assertNull(CodeReader.read(ByteArray(320 * 240) { (it * 31 % 251).toByte() }, 320, 320, 240))
        val p = picture(drawn[0].second, 6)
        // A picture that is not what its sizes say is not looked at.
        assertNull(CodeReader.read(p.light, p.stride, p.width, p.height + 1))
        assertNull(CodeReader.read(p.light, p.width - 1, p.width, p.height))
        assertNull(CodeReader.read(ByteArray(0), 0, 0, 0))
        // Only its top half: no code to read.
        assertNull(CodeReader.read(p.light, p.stride, p.width, p.height / 2))
    }
}
