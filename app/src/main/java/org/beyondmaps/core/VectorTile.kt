package org.beyondmaps.core

import java.io.IOException

/** A decoded Mapbox Vector Tile (MVT 2.1), the format of the four services, with the layers asked for. */
class VectorTile(val layers: Map<String, Layer>) {
    class Layer(/** The size of the tile in its own units, usually 4096. */ val extent: Int, val features: List<Feature>)

    enum class Shape { Unknown, Point, Line, Polygon }

    class Feature(val shape: Shape, private val properties: Map<String, Any>, /** Points, lines or rings: x and y in turn. */ val parts: List<IntArray>) {
        fun text(key: String): String? = (properties[key] as? String).clean()
        fun number(key: String): Double? = properties[key] as? Double
    }

    companion object {
        /** Reads a tile; throws [IOException] when it is not one. */
        fun read(bytes: ByteArray, wanted: Set<String>): VectorTile {
            val layers = HashMap<String, Layer>()
            val r = Reader(bytes, 0, bytes.size)
            while (!r.done) {
                val key = r.varint().toInt()
                if (key == (3 shl 3 or 2)) r.message().let { layer(it, wanted)?.let { (name, l) -> layers[name] = l } } else r.skip(key and 7)
            }
            return VectorTile(layers)
        }

        private fun layer(r: Reader, wanted: Set<String>): Pair<String, Layer>? {
            var name = ""
            var extent = 4096
            val keys = ArrayList<String>()
            val values = ArrayList<Any>()
            val raw = ArrayList<Reader>()
            while (!r.done) {
                val key = r.varint().toInt()
                when (key) {
                    1 shl 3 or 2 -> name = r.text().also { if (it !in wanted) return null }
                    2 shl 3 or 2 -> raw += r.message()
                    3 shl 3 or 2 -> keys += r.text()
                    4 shl 3 or 2 -> values += value(r.message())
                    5 shl 3 -> extent = r.varint().toInt().coerceAtLeast(1)
                    else -> r.skip(key and 7)
                }
            }
            return name to Layer(extent, raw.map { feature(it, keys, values) })
        }

        private fun feature(r: Reader, keys: List<String>, values: List<Any>): Feature {
            var shape = Shape.Unknown
            val properties = HashMap<String, Any>()
            var parts = emptyList<IntArray>()
            while (!r.done) {
                val key = r.varint().toInt()
                when (key) {
                    2 shl 3 or 2 -> {
                        val tags = r.message()
                        while (!tags.done) {
                            val k = keys.getOrNull(tags.varint().toInt())
                            val v = values.getOrNull(tags.varint().toInt())
                            if (k != null && v != null) properties[k] = v
                        }
                    }
                    3 shl 3 -> shape = Shape.entries.getOrElse(r.varint().toInt()) { Shape.Unknown }
                    4 shl 3 or 2 -> parts = geometry(r.message())
                    else -> r.skip(key and 7)
                }
            }
            return Feature(shape, properties, parts)
        }

        /** Numbers of every type are read as [Double]. */
        private fun value(r: Reader): Any {
            var value: Any = false
            while (!r.done) {
                val key = r.varint().toInt()
                value = when (key) {
                    1 shl 3 or 2 -> r.text()
                    2 shl 3 or 5 -> Float.fromBits(r.fixed(4).toInt()).toDouble()
                    3 shl 3 or 1 -> Double.fromBits(r.fixed(8))
                    4 shl 3, 5 shl 3 -> r.varint().toDouble()
                    6 shl 3 -> r.varint().let { (it ushr 1) xor -(it and 1) }.toDouble()
                    7 shl 3 -> r.varint() != 0L
                    else -> {
                        r.skip(key and 7)
                        continue
                    }
                }
            }
            return value
        }

        private fun geometry(r: Reader): List<IntArray> {
            val parts = ArrayList<IntArray>()
            var points = IntArray(16)
            var n = 0
            var x = 0
            var y = 0
            fun add(a: Int, b: Int) {
                if (n + 2 > points.size) points = points.copyOf(points.size * 2)
                points[n++] = a
                points[n++] = b
            }
            fun close() {
                if (n > 0) parts += points.copyOf(n)
                n = 0
            }
            while (!r.done) {
                val command = r.varint().toInt()
                val count = command ushr 3
                when (command and 7) {
                    1, 2 -> repeat(count) {
                        x += zigzag(r.varint())
                        y += zigzag(r.varint())
                        if (command and 7 == 1) close()
                        add(x, y)
                    }
                    7 -> if (n >= 2) add(points[0], points[1])
                    else -> throw IOException("unknown drawing command")
                }
            }
            close()
            return parts
        }

        private fun zigzag(n: Long): Int = ((n ushr 1) xor -(n and 1)).toInt()
    }

    /** The little of protocol buffers that tiles use. */
    private class Reader(private val bytes: ByteArray, private var at: Int, private val end: Int) {
        val done get() = at >= end

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (shift < 64) {
                if (at >= end) throw IOException("cut short")
                val b = bytes[at++].toLong()
                value = value or ((b and 0x7f) shl shift)
                if (b and 0x80 == 0L) return value
                shift += 7
            }
            throw IOException("number too long")
        }

        private fun take(size: Long): Int {
            if (size < 0 || size > end - at) throw IOException("cut short")
            return at.also { at += size.toInt() }
        }

        fun message(): Reader {
            val size = varint()
            val start = take(size)
            return Reader(bytes, start, at)
        }

        fun text(): String {
            val size = varint()
            val start = take(size)
            return String(bytes, start, size.toInt(), Charsets.UTF_8)
        }

        fun fixed(size: Int): Long {
            val start = take(size.toLong())
            var value = 0L
            for (i in size - 1 downTo 0) value = (value shl 8) or (bytes[start + i].toLong() and 0xff)
            return value
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> take(8)
                2 -> take(varint())
                5 -> take(4)
                else -> throw IOException("unknown field type")
            }
        }
    }
}
