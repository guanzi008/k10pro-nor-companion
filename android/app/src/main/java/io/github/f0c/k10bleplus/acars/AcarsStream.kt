package io.github.f0c.k10bleplus.acars

/** FFF3 is a byte stream. The CRC includes metadata and the parity-free block. */
data class AcarsBlock(val sequence:Int, val frequency:Int, val rssi:Int, val fixed:Int,
                      val raw:String, val received:Long=System.currentTimeMillis()) {
    val flight get()=if(raw.length>=24 && raw[11] in '0'..'9')raw.substring(17,23).trim() else ""
    val registration get()=raw.substring(1,8).trimStart('.').trim()
    val label get()=raw.substring(9,11)
    val printable get()=raw.dropLast(1).map {if(it.code in 32..126)it else ' '}.joinToString("")
}

class AcarsStream {
    private var part=ByteArray(0)
    private var last:AcarsBlock?=null
    var invalid=0
        private set
    var gaps=0
        private set
    @Synchronized fun reset(){
        part=ByteArray(0)
        last=null
        invalid=0
        gaps=0
    }
    @Synchronized fun append(data:ByteArray):List<AcarsBlock>{
        val b=part+data
        val result=mutableListOf<AcarsBlock>()
        fun u(i:Int)=b[i].toInt() and 255
        fun word(i:Int)=u(i)+(u(i+1) shl 8)
        var pos=0
        while(pos<b.size){
            if(u(pos)!=255){pos++;continue}
            if(b.size-pos<2)break
            if(u(pos+1)!=172){pos++;continue}
            if(b.size-pos<4)break
            val len=u(pos+3)
            if(u(pos+2)!=1 || len !in 13..240){invalid++;pos++;continue}
            val end=pos+12+len
            // A 7-bit ACARS body cannot contain a new sync marker.
            val nested=(pos+12 until minOf(end,b.size-1)).firstOrNull {word(it)==0xacff}
            if(nested!=null){invalid++;pos=nested;continue}
            if(end+2>b.size)break
            val hz=word(pos+8)+(u(pos+10) shl 16)
            val rssi=word(pos+6)
            if(crc(b,pos+2,end)!=word(end) || hz !in 11800000..13697500 || rssi>511 ||
                u(pos+11)>2 || u(end-1) !in listOf(3,23) || (len>13 && u(pos+24)!=2) ||
                (pos+12 until end).any{u(it)>127}){invalid++;pos++;continue}
            val frame=AcarsBlock(word(pos+4),hz,rssi/2-160,u(pos+11),
                String(b,pos+12,len,Charsets.US_ASCII))
            val prev=last
            val delta=if(prev==null)1 else (frame.sequence-prev.sequence) and 65535
            if(delta!=0 || prev?.raw!=frame.raw || prev.frequency!=hz){
                if(delta in 2..32767 && frame.sequence!=1)gaps+=delta-1
                result.add(frame)
                last=frame
            }
            pos=end+2
        }
        part=b.copyOfRange(pos,b.size)
        return result
    }
    companion object {
        fun crc(b:ByteArray,start:Int,end:Int):Int {
            var v=65535
            for(i in start until end){
                v=v xor (b[i].toInt() shl 8)
                repeat(8){v=(v shl 1) xor (if(v and 32768!=0)0x1021 else 0)}
            }
            return v and 65535
        }
    }
}
