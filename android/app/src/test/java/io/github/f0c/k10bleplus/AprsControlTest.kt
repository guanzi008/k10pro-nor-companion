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
        fun RadioRelay.response(c:RadioAprs,raw:ByteArray,time:Long):ByteArray?{
            if(offer(c,raw,time)!=RadioRelay.Decision.QUEUED)return null
            val item=next(time+650)!!
            accepted(item,time+650)
            return item.packet.bytes
        }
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
    @Test fun burstAndAcknowledgementPriority(){
        val q=RadioRelay()
        val first=Ax25Aprs.encodeAX25("A1BCD",path="WIDE1-1",info=">1")
        val second=Ax25Aprs.encodeAX25("B2BCD",path="WIDE1-1",info=">2")
        val ack=cfg.copy(call="N1ABC").message(cfg.call,"测试","a5")
        assertEquals(RadioRelay.Decision.QUEUED,q.offer(cfg,first,0))
        assertEquals(RadioRelay.Decision.QUEUED,q.offer(cfg,second,15))
        assertEquals(RadioRelay.Decision.QUEUED,q.offer(cfg,ack,25))
        assertEquals(RadioRelay.Decision.DUPLICATE,q.offer(cfg,first,28))
        assertNull(q.next(649))
        val a=q.next(700)!!
        assertTrue(a.packet.ack)
        assertTrue(q.busy(a,710))
        assertNull(q.next(1909))
        assertSame(a,q.next(1910))
        q.accepted(a,2000)
        assertNull(q.next(3999))
        val f=q.next(4000)!!
        assertEquals("A1BCD",f.packet.source)
        q.accepted(f,4010)
        assertEquals("B2BCD",q.next(6200)!!.packet.source)
        assertEquals(RadioRelay.Decision.DUPLICATE,q.offer(cfg,first,32000))
        assertEquals(1,q.expire(32001))
        assertEquals(RadioRelay.Decision.QUEUED,q.offer(cfg,first,34011))
        q.clear()
        assertNull(q.next(36000))
    }
    @Test fun failedAttemptsDoNotCountAsSent(){
        val q=RadioRelay()
        val raw=Ax25Aprs.encodeAX25("A1BCD",path="WIDE1-1",info=">a")
        q.offer(cfg,raw,0)
        val i=q.next(700)!!
        assertTrue(q.busy(i,750))
        assertTrue(q.busy(i,2000))
        assertFalse(q.busy(i,3300))
        assertEquals(0,q.size)
        assertEquals(RadioRelay.Decision.QUEUED,q.offer(cfg,raw,3500))
        q.clear()
        val forbidden=listOf("WIDE1-1,N0TEST-7","RFONLY","TCPIP","WIDE2-2","WIDE1-1,NOGATE")
        for(path in forbidden)assertEquals(RadioRelay.Decision.INELIGIBLE,q.offer(cfg,
            Ax25Aprs.encodeAX25("A1BCD",path=path,info=">b"),3600))
        val wrapped=Ax25Aprs.encodeAX25("A1BCD",path="WIDE1-1",info="}Z1ABC>APRS,WIDE1-1::N0TEST-7 :hi{1")
        assertEquals(RadioRelay.Decision.INELIGIBLE,q.offer(cfg,wrapped,4000))
        assertEquals(0,q.size)
    }
    @Test fun automaticTxRequiresSameFrequency(){
        val main=K10Channel(index=1,rxFreq10Hz=14464000L)
        val other=main.copy(index=2,rxFreq10Hz=43500000L)
        val status=Stock53.LiveStatus(0,0,1,0,0,0,0,0,false,false,null,listOf(main,other))
        val channel=RadioRelay.Channel.from(status)
        assertNotNull(channel)
        assertNull(RadioRelay.Channel.from(status.copy(receiveSide=1)))
        assertNull(RadioRelay.Channel.from(status.copy(activeSide=1)))
        assertEquals(channel,RadioRelay.Channel.from(status.copy(receiveSide=1,sides=listOf(main,main.copy(index=3)))))
        val split=main.copy(txOffset10Hz=60000L,offsetDir=K10OffsetDirection.PLUS)
        assertNull(RadioRelay.Channel.from(status.copy(sides=listOf(split,other))))
        assertNull(RadioRelay.Channel.from(status.copy(control=1)))
        assertNull(RadioRelay.Channel.from(status.copy(audio=true)))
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
