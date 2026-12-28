package io.github.f0c.k10bleplus.protocol

import kotlin.math.*

object MapCoords {
    fun project(lat:Double,lon:Double,domestic:Boolean):Pair<Double,Double>{
        if(!domestic || lon !in 72.004..137.8347 || lat !in 0.8293..55.8271)return lat to lon
        val x=lon-105
        val y=lat-35
        val common=(20*sin(6*x*PI)+20*sin(2*x*PI))*2/3
        val dy=-100+2*x+3*y+0.2*y*y+0.1*x*y+0.2*sqrt(abs(x))+common+
            (20*sin(y*PI)+40*sin(y*PI/3)+160*sin(y*PI/12)+320*sin(y*PI/30))*2/3
        val dx=300+x+2*y+0.1*x*x+0.1*x*y+0.1*sqrt(abs(x))+common+
            (20*sin(x*PI)+40*sin(x*PI/3)+150*sin(x*PI/12)+300*sin(x*PI/30))*2/3
        val a=6378245.0
        val e=0.006693421622965943
        val r=lat*PI/180
        val m=1-e*sin(r)*sin(r)
        return lat+dy*m*sqrt(m)*180/(PI*a*(1-e)) to lon+dx*sqrt(m)*180/(PI*a*cos(r))
    }
    fun unproject(lat:Double,lon:Double,domestic:Boolean):Pair<Double,Double>{
        var y=lat;var x=lon
        repeat(4){val p=project(y,x,domestic);y+=lat-p.first;x+=lon-p.second}
        return y to x
    }
}
