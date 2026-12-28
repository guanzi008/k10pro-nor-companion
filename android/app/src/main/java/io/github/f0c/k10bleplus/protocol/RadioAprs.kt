// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.protocol

import java.util.Locale

/** The stock transmitter takes AX.25 UI bytes, including its own FCS. */
data class RadioAprs(val call:String,val destination:String,val path:String,val preamble:Int,
    val interval:Int,val autoReply:Int) {
    fun validate() {
        require(validCall(call) && call.substringBefore('-')!="N0CALL"){"请先设置手台 APRS 呼号"}
        require(validCall(destination)){"请检查手台 APRS 目的地址"}
        require(path.isEmpty() || (path.split(',').size<=8 && path.split(',').all { validCall(it) && !blocked(it) })){"手台 APRS 路径无效"}
        require(preamble in 100..1000){"请将手台 APRS 前导设为 100–1000 ms"}
    }

    fun message(to:String,text:String,id:String?):ByteArray {
        val recipient=to.trim().uppercase(Locale.US)
        require(validCall(recipient)){"请填写对方完整呼号和 SSID"}
        require(text.isNotBlank() && text.toByteArray().size<=67 && text.none { it.isISOControl() || it in "{|~" }){"正文限 67 字节，不能含控制字符或 { | ~"}
        require(id==null || id.matches(Regex("[A-Za-z0-9]{1,5}")))
        return build(Ax25Aprs.buildMessageInfo(recipient,text,id))
    }

    fun beacon(lat:Double,lon:Double):ByteArray {
        require(lat in -90.0..90.0 && lon in -180.0..180.0){"没有有效定位"}
        fun coordinate(x:Double,positive:Char,negative:Char,width:Int):String {
            val m=kotlin.math.round(kotlin.math.abs(x)*6000).toInt()
            return (m/6000).toString().padStart(width,'0')+"%02d.%02d".format(Locale.US,m/100%60,m%100)+
                (if(x<0)negative else positive)
        }
        return build("!"+coordinate(lat,'N','S',2)+"/"+coordinate(lon,'E','W',3)+"[")
    }

    private fun build(info:String):ByteArray {
        validate()
        return Ax25Aprs.encodeAX25(call,destination,path,info).also {
            require(it.size<=126){"报文过长，请缩短正文或中继路径"}
        }
    }

    companion object {
        fun validCall(call:String)=call.matches(Regex("[A-Z0-9]{1,6}(-([0-9]|1[0-5]))?"))
        fun blocked(hop:String)=hop.removeSuffix("*").substringBefore('-') in
            setOf("TCPIP","TCPXX","NOGATE","RFONLY") || hop.startsWith("qA",true)
        fun read(bytes:ByteArray):RadioAprs {
            require(bytes.size>=0x68)
            fun text(at:Int,n:Int)=bytes.copyOfRange(at,at+n).takeWhile { it.toInt()!=0 && it.toInt()!=-1 }
                .toByteArray().toString(Charsets.US_ASCII).trim().uppercase(Locale.US)
            fun station(at:Int,ssid:Int):String {
                val name=if(at==0x30 && bytes[at].toInt()==-1)"APQSK8" else text(at,6)
                val id=bytes[ssid].toInt() and 255
                return name+if(id==0)"" else "-$id"
            }
            return RadioAprs(station(0x28,14),station(0x30,15),text(0x38,48).replace(" ",""),
                bytes.readU16LE(12),bytes.readU16LE(34),bytes[37].toInt() and 255)
        }
    }
}

/** Never pass Internet packets, wrapped traffic or historical records here. */
class RadioRelay {
    private val recent=mutableMapOf<String,Long>()
    private var last=-10000L
    fun response(config:RadioAprs,frame:ByteArray,now:Long):ByteArray? {
        if(frame.size !in 16..126)return null
        val p=Ax25Aprs.decodeAX25(frame)?:return null
        val me=config.call
        if(!RadioAprs.validCall(p.source)||p.source==me || frame[0].toInt()==0)return null
        val hops=p.path.split(',').filter{it.isNotEmpty()}
        val offset=16+7*hops.size
        if(offset>=frame.size || frame[offset].toInt().toChar() in "}?")return null
        val first=hops.indexOfFirst{!it.endsWith("*")}
        if(!RadioAprs.validCall(p.destination) || hops.any{!RadioAprs.validCall(it.removeSuffix("*")) || RadioAprs.blocked(it) || it=="$me*"} || (first>=0 && hops.drop(first).any{it.endsWith('*')}))return null
        val info=p.rawInfo?:return null
        val key=p.source+">"+p.destination+":"+info.toString(Charsets.ISO_8859_1)
        recent.entries.removeAll{now-it.value>30000}
        if(key in recent || now-last<2000)return null
        val result=if(p.messageTo==me){
            val id=p.messageId?.takeIf{it.matches(Regex("[a-zA-Z0-9]{1,5}"))}?:return null
            if(config.autoReply!=0 || p.messageText.orEmpty().matches(Regex("(?i)(ack|rej)[A-Za-z0-9]{1,5}")))return null
            config.message(p.source,"ack$id",null)
        }else{
            if(first<0 || hops[first] !in setOf(me,"WIDE1-1"))return null
            val address=Ax25Aprs.encodeAX25(me,path="",info="").copyOfRange(7,14)
            frame.copyOf().apply {
                val start=14+7*first
                address.copyInto(this,start)
                this[start+6]=((address[6].toInt() and 0x7e) or 0x80 or (frame[start+6].toInt() and 1)).toByte()
            }
        }
        recent[key]=now
        last=now
        return result
    }
}
