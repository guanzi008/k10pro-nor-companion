package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.acars.AcarsStream
import org.junit.Test
import org.junit.Assert.*

class AcarsStreamTest {
    private fun packet(seq:Int,n:Int=240):ByteArray{
        val raw="2.B12345\u0015111\u0002M01AMU1234".padEnd(n-1,'X')+"\u0003"
        val b=byteArrayOf(-1,-84,1,n.toByte(),seq.toByte(),(seq shr 8).toByte(),-110,0,-88,-109,-56,1)+raw.toByteArray()
        val crc=AcarsStream.crc(b,2,b.size)
        return b+byteArrayOf(crc.toByte(),(crc shr 8).toByte())
    }
    @Test fun everyBoundaryAndResync(){
        assertEquals(0x29b1,AcarsStream.crc("123456789".toByteArray(),0,9))
        val a=packet(65535)
        for(n in 1..a.size){
            val s=AcarsStream()
            val decoded=(a+packet(0)+packet(0)+packet(2)).toList().chunked(n).flatMap{s.append(it.toByteArray())}
            assertEquals(listOf(65535,0,2),decoded.map{it.sequence})
            assertEquals("MU1234",decoded[0].flight)
            assertEquals("11",decoded[0].label)
            assertEquals(13145000,decoded[0].frequency)
            assertEquals(-87,decoded[0].rssi)
            assertEquals(1,s.gaps)
            assertEquals(0,s.invalid)
        }
        val s=AcarsStream()
        val bad=a.copyOf().also{it[113]=0}
        assertEquals(4,s.append(a.copyOf(72)+bad+packet(4,45)).single().sequence)
        assertTrue(s.invalid>=2)
        s.append(a.copyOf(14))
        s.reset()
        assertTrue(s.append(a.copyOfRange(14,a.size)).isEmpty())
    }
}
