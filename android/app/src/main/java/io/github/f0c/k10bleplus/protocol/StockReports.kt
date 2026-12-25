// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.protocol

/** Receives data already emitted by the workbench's installed report mode. */
internal class StockReports {
    private val kiss = ByteArray(254)
    private var size = 0
    private var open = false
    private var escaping = false
    private var invalid = false
    private val sentence = StringBuilder(100)
    private var lastGga: Stock53.Gps? = null
    private var lastGgaTime = 0L

    @Synchronized
    fun reset() {
        size = 0
        open = false
        escaping = false
        invalid = false
        sentence.clear()
        lastGga = null
    }

    @Synchronized
    fun receiveKiss(bytes: ByteArray, receive: (ByteArray) -> Unit) {
        for (byte in bytes) {
            val value = byte.toInt() and 255
            if (value == 0xc0) {
                if (open && !invalid && !escaping && size in 17..254 && kiss[0].toInt() == 0)
                    receive(kiss.copyOfRange(1, size))
                open = true
                size = 0
                escaping = false
                invalid = false
            } else if (open && !invalid) {
                val octet = if (escaping) {
                    escaping = false
                    when (value) { 0xdc -> 0xc0; 0xdd -> 0xdb; else -> -1 }
                } else {
                    if (value == 0xdb) { escaping = true; continue }
                    value
                }
                if (octet < 0 || size == kiss.size) invalid = true
                else kiss[size++] = octet.toByte()
            }
        }
    }

    @Synchronized
    fun receiveNmea(bytes: ByteArray, receive: (Stock53.Gps) -> Unit) {
        for (byte in bytes) {
            val value = byte.toInt() and 255
            when {
                value == 36 -> { sentence.clear(); sentence.append('$') }
                value == 10 || value == 13 -> {
                    if (sentence.isNotEmpty()) nmea(sentence.toString())?.let(receive)
                    sentence.clear()
                }
                value in 32..126 && sentence.isNotEmpty() && sentence.length < 120 ->
                    sentence.append(value.toChar())
                else -> sentence.clear()
            }
        }
    }

    private fun nmea(line: String): Stock53.Gps? {
        val star = line.lastIndexOf('*')
        if (star < 7 || star != line.length - 3) return null
        val expected = line.substring(star + 1).toIntOrNull(16) ?: return null
        val body = line.substring(1, star)
        if (body.fold(0) { checksum, character -> checksum xor character.code } != expected) return null
        val fields = body.split(',')
        val gga = fields[0].length == 5 && fields[0].endsWith("GGA")
        val rmc = fields[0].length == 5 && fields[0].endsWith("RMC")
        if (!gga && !rmc) return null
        if (gga && (fields.getOrNull(6)?.toIntOrNull() ?: 0) <= 0) {
            lastGga = null
            return null
        }
        if (rmc && fields.getOrNull(2) != "A") return null
        val at = if (gga) 2 else 3
        val lat = coordinate(fields.getOrNull(at), fields.getOrNull(at + 1), false) ?: return null
        val lon = coordinate(fields.getOrNull(at + 2), fields.getOrNull(at + 3), true) ?: return null
        if (!gga) {
            val previous = lastGga
            if (previous != null && System.currentTimeMillis() - lastGgaTime < 5000 &&
                kotlin.math.abs(previous.latitude - lat) < 0.0003 && kotlin.math.abs(previous.longitude - lon) < 0.0003) {
                return Stock53.Gps(lat, lon, previous.altitude)
            }
            return Stock53.Gps(lat, lon, null)
        }
        val altitude = fields.getOrNull(9)?.toDoubleOrNull()?.takeIf { it.isFinite() &&
            it in -20000.0..100000.0 && fields.getOrNull(10) == "M" }?.toInt()
        return Stock53.Gps(lat, lon, altitude).also { lastGga = it; lastGgaTime = System.currentTimeMillis() }
    }

    private fun coordinate(number: String?, direction: String?, longitude: Boolean): Double? {
        val digits = if (longitude) 3 else 2
        val sign = when (direction) {
            if (longitude) "E" else "N" -> 1
            if (longitude) "W" else "S" -> -1
            else -> return null
        }
        if (number == null || number.length < digits + 2) return null
        val degrees = number.take(digits).toIntOrNull() ?: return null
        val minutes = number.drop(digits).toDoubleOrNull() ?: return null
        val limit = if (longitude) 180 else 90
        if (degrees !in 0..limit || !(minutes >= 0.0 && minutes < 60.0) ||
            degrees == limit && minutes != 0.0) return null
        return sign * (degrees + minutes / 60.0)
    }
}
