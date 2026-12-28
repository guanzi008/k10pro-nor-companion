package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.protocol.*
import org.junit.Assert.*
import org.junit.Test

class AprsControlTest {
    private val cfg=RadioAprs("N0TEST-7","APQSK8","WIDE1-1",300,0,0)
    @Test fun stockPacket() {
        val data=ByteArray(104)
        data[12]=44;data[13]=1;data[14]=7
        "N0TEST".toByteArray().copyInto(data,40)
        "APQSK8".toByteArray().copyInto(data,48)
        "WIDE1-1".toByteArray().copyInto(data,56)
        assertEquals(cfg,RadioAprs.read(data))
        val raw=cfg.message("N1ABC","你好","17")
        val wire=K10Protocol.makeSendAprs(raw)
        assertEquals(144,wire.size)
        assertEquals(0x02dd,wire.readU16LE(4))
        assertEquals(132,wire.readU16LE(6))
        assertEquals(raw.size+2,wire.readU16LE(8))
        assertEquals(K10Protocol.crc16_8408(raw),wire.readU16LE(12+raw.size))
        assertArrayEquals(raw,wire.copyOfRange(12,12+raw.size))
        assertEquals("你好",Ax25Aprs.decodeAX25(raw)?.messageText)
        assertTrue(runCatching { cfg.message("N1ABC","长".repeat(23),null) }.isFailure)
        assertTrue(runCatching { cfg.copy(call="N0CALL").validate() }.isFailure)
        assertTrue(runCatching { cfg.copy(path="TCPIP").validate() }.isFailure)
        assertEquals("!3954.00N/11624.00E[",Ax25Aprs.decodeAX25(cfg.beacon(39.9,116.4))?.info)
    }
    @Test fun automaticResponses() {
        val relay=RadioRelay()
        val raw=cfg.copy(call="N1ABC").message(cfg.call,"你好","123")
        assertNull(relay.response(cfg.copy(autoReply=1),raw,12000))
        val ack=relay.response(cfg,raw,12000)!!
        assertEquals(":N1ABC    :ack123",Ax25Aprs.decodeAX25(ack)?.info)
        assertNull(relay.response(cfg,raw,15000))
        assertNull(relay.response(cfg,ack,18000))
        fun packet(path:String,info:String=">Test")=Ax25Aprs.encodeAX25("N1ABC",path=path,info=info)
        for(path in listOf("RFONLY","TCPIP","WIDE2-2","WIDE1-1,NOGATE","N1ABC,WIDE1-1"))
            assertNull(relay.response(cfg,packet(path),20000))
        assertNull(relay.response(cfg,packet("WIDE1-1","}N0XXX>APRS:test"),21000))
        val repeated=relay.response(cfg,packet("WIDE1-1,WIDE2-1"),22000)!!
        assertEquals("N0TEST-7*,WIDE2-1",Ax25Aprs.decodeAX25(repeated)?.path)
        assertNull(relay.response(cfg,repeated,82000))
    }
    @Test fun tiles() {
        val (y,x)=MapCoords.project(39.9,116.4,true)
        assertEquals(39.9014,y,0.0002);assertEquals(116.4062,x,0.0002)
        val real=MapCoords.unproject(y,x,true)
        assertEquals(39.9,real.first,1e-7);assertEquals(116.4,real.second,1e-7)
        assertEquals(40.0 to -80.0,MapCoords.project(40.0,-80.0,true))
    }
    @Test fun sharedSlotFrames(){
        for(size in listOf(4,12,140,276,352)){
            val f=K10Protocol.packFrame(0x4b80,ByteArray(size){it.toByte()})
            val wire=UsbCps.encode(f)
            assertArrayEquals(f,UsbCps.installerRequest(wire))
            wire[11]=(wire[11].toInt() xor 1).toByte()
            assertTrue(runCatching { UsbCps.installerRequest(wire) }.isFailure)
        }
        assertTrue(runCatching { UsbCps.installerRequest(UsbCps.encode(K10Protocol.packFrame(0x7b1))) }.isFailure)
    }
}
