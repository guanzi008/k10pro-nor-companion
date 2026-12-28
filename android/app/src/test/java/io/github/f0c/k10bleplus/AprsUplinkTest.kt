// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.aprs.*
import io.github.f0c.k10bleplus.protocol.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import org.junit.Test
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

class AprsUplinkTest {
    private val call="N0TEST-7"

    @Test fun checkLogin(){
        assertNull(AprsIsClient.loginResult("# logresp N0TEST-2 verified, server mock",call))
        assertNull(AprsIsClient.loginResult("# logresp N0TEST-7 verifiedSomething",call))
        assertEquals(false,AprsIsClient.loginResult("# logresp N0TEST-7 unverified, server mock",call))
        assertEquals(true,AprsIsClient.loginResult("# logresp N0TEST-7 verified, server mock",call))
    }

    @Test(timeout=10000) fun uploadIsOrderedVerifiedAndDeduplicated(){
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { server->
            server.soTimeout=3000
            val client=AprsIsClient(server.localPort)
            try{
                fun rx(info:String,path:String="WIDE1-1")=Ax25Aprs.decodeAX25(
                    Ax25Aprs.encodeAX25("N1ABC","APRS",path,info))!!
                client.connect("127.0.0.1",call,31.0,120.0,30,"123")
                server.accept().use { link->
                    link.soTimeout=2000
                    val reader=link.getInputStream().bufferedReader()
                    val reply=link.getOutputStream().bufferedWriter()
                    assertTrue(reader.readLine().startsWith("user N0TEST-7 pass 123 "))
                    client.gateRfPacket(rx(">before"),call)
                    assertEquals(AprsIsState.CONNECTING,client.state.value)
                    reply.write("# logresp N0TEST-7 verified, server mock\r\n")
                    reply.flush()
                    runBlocking{ withTimeout(2000){client.verified.first{it}} }
                    client.gateRfPacket(rx(">一"),call)
                    client.gateRfPacket(rx(">一","WIDE2-1"),call)
                    client.gateRfPacket(rx(">BAD","NOGATE"),call)
                    client.gateRfPacket(rx(">LOOP","WIDE1-1,QAR,N1ABC"),call)
                    client.gateRfPacket(rx(">two").copy(direction=AprsDirection.NET),call)
                    client.gateRfPacket(rx(">2"),call)
                    assertEquals("N1ABC>APRS,WIDE1-1,qAO,N0TEST-7:>一",reader.readLine())
                    assertEquals("N1ABC>APRS,WIDE1-1,qAO,N0TEST-7:>2",reader.readLine())
                    link.soTimeout=150
                    assertTrue(runCatching{reader.readLine()}.exceptionOrNull() is SocketTimeoutException)
                    assertEquals(2,client.gatedCount.value)
                }
            }finally{client.disconnect()}
        }
    }
}
