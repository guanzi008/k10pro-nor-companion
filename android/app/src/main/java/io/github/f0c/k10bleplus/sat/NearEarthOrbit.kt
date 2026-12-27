// SPDX-License-Identifier: MIT
// Near-Earth SGP4 adapted from this project's web/vendor/satellite.mjs.
// Copyright (C) 2013 Shashwat Kandadai, UCSC Jack Baskin School of Engineering.
// See android/NOTICE for the full satellite.js license.
package io.github.f0c.k10bleplus.sat

import kotlin.math.*

/** Immutable WGS-72 SGP4 coefficients. The catalogue contains LEO spacecraft only.
 * Positions are TEME kilometres. Time since epoch is in minutes. */
internal class NearEarthOrbit(
    val epochJd: Double, private val i: Double, private val node: Double,
    private val e: Double, private val arg: Double, private val m: Double,
    meanMotion: Double, private val drag: Double
) {
    private companion object {
        const val R = 6378.135
        const val J2 = 0.001082616
        const val J3_J2 = -0.00000253881 / J2
        const val J4 = -0.00000165597
        val xke = 60 / sqrt(R * R * R / 398600.8)
    }
    private val c = cos(i)
    private val s = sin(i)
    private val c2 = c*c
    private val c4 = c2*c2
    private val con41 = 3*c2 - 1
    private val beta2 = 1 - e*e
    private val beta = sqrt(beta2)

    // Un-Kozai the mean motion before applying the secular rates.
    private val n: Double
    private val a: Double
    private val simple: Boolean
    private val mDot: Double
    private val argDot: Double
    private val nodeDot: Double
    private val nodeCf: Double
    private val eta: Double
    private val c1: Double
    private val c4Drag: Double
    private val c5: Double
    private val argCf: Double
    private val mCf: Double
    private val d2: Double
    private val d3: Double
    private val d4: Double
    private val t3: Double
    private val t4: Double
    private val t5: Double
    private val ay = -0.5*J3_J2*s
    private val xl = -0.25*J3_J2*s*(3+5*c)/max(1+c,1.5e-12)

    init {
        val ak = (xke/meanMotion).pow(2.0/3)
        val correction = 0.75*J2*con41/(beta*beta2)
        val delta = correction/(ak*ak)
        val corrected = ak*(1 - delta*delta - delta*(1.0/3 + 134*delta*delta/81))
        n = meanMotion/(1 + correction/(corrected*corrected))
        require(n > 2*PI/225)
        a = (xke/n).pow(2.0/3)
        val perigee = R*(a*(1-e)-1)
        simple = perigee < 220
        val height = (perigee-78).coerceIn(20.0,78.0)
        val sf = 1 + height/R
        val tsi = 1/(a-sf)
        eta = a*e*tsi
        val eta2 = eta*eta
        val ee = e*eta
        val psi = abs(1-eta2)
        val coef = ((120-height)*tsi/R).pow(4)
        val coeff = coef/psi.pow(3.5)
        c1 = drag*coeff*n*(a*(1 + 1.5*eta2 + ee*(4 + eta2)) +
            0.375*J2*tsi/psi*con41*(8 + 3*eta2*(8+eta2)))
        c4Drag = 2*n*coeff*a*beta2*(eta*(2+0.5*eta2) + e*(0.5+2*eta2) -
            J2*tsi/(a*psi)*(-3*con41*(1-2*ee+eta2*(1.5-0.5*ee)) +
            0.75*(1-c2)*(2*eta2-ee*(1+eta2))*cos(2*arg)))
        c5 = 2*coeff*a*beta2*(1+2.75*(eta2+ee)+ee*eta2)
        val invP2 = 1/(a*beta2).pow(2)
        val k1 = 1.5*J2*invP2*n
        val k2 = 0.5*k1*J2*invP2
        val k3 = -0.46875*J4*invP2*invP2*n
        mDot = n + 0.5*k1*beta*con41 + k2*beta*(13-78*c2+137*c4)/16
        argDot = -0.5*k1*(1-5*c2) + k2*(7-114*c2+395*c4)/16 + k3*(3-36*c2+49*c4)
        nodeDot = (-k1 + 0.5*k2*(4-19*c2) + 2*k3*(3-7*c2))*c
        nodeCf = -3.5*beta2*k1*c*c1
        argCf = if (e > 1e-4) -2*drag*coef*tsi*J3_J2*n*s*cos(arg)/e else 0.0
        mCf = if (e > 1e-4) -2*coef*drag/(3*ee) else 0.0
        val square = c1*c1
        d2 = 4*a*tsi*square
        val temp = d2*tsi*c1/3
        d3 = (17*a+sf)*temp
        d4 = 0.5*temp*a*tsi*(221*a+31*sf)*c1
        t3 = d2 + 2*square
        t4 = (3*d3 + c1*(12*d2+10*square))/4
        t5 = (3*d4 + 12*c1*d3 + 6*d2*d2 + 15*square*(2*d2+square))/5
    }

    fun position(jd: Double): DoubleArray? {
        val t = (jd-epochJd)*1440
        val t2 = t*t
        val mean = m + mDot*t
        val d = if (simple) 0.0 else argCf*t + mCf*((1+eta*cos(mean)).pow(3)-(1+eta*cos(m)).pow(3))
        val scale = 1-c1*t - if (simple) 0.0 else t2*(d2+t*(d3+t*d4))
        val radius = a*scale*scale
        val ecc = e - drag*(c4Drag*t + if (simple) 0.0 else c5*(sin(mean+d)-sin(m)))
        if (ecc !in -0.001..<1.0 || scale <= 0) return null
        val em = max(ecc,1e-6)
        val omega = arg + argDot*t - d
        val drift = t2*(1.5*c1 + if (simple) 0.0 else t*(t3+t*(t4+t*t5)))
        val nodeM = node + nodeDot*t + nodeCf*t2
        val inv = 1/(radius*(1-em*em))
        val ax = em*cos(omega)
        val by = em*sin(omega) + inv*ay
        val u = (mean + d + n*drift + omega + inv*xl*ax) % (2*PI)
        var anomaly = u
        for (step in 0..9) {
            val sn = sin(anomaly)
            val cs = cos(anomaly)
            val change = ((u-by*cs+ax*sn-anomaly)/(1-cs*ax-sn*by)).coerceIn(-0.95,0.95)
            anomaly += change
            if (abs(change) < 1e-12) break
        }
        val cs = cos(anomaly)
        val sn = sin(anomaly)
        val p = 1-ax*ax-by*by
        if (p <= 0) return null
        val r = 1-ax*cs-by*sn
        val f = (ax*sn-by*cs)/(1+sqrt(p))
        val sinU = (sn-by-ax*f)/r
        val cosU = (cs-ax+by*f)/r
        val sin2u = 2*sinU*cosU
        val cos2u = 1-2*sinU*sinU
        val k = 0.5*J2/(radius*p)
        val h = k/(radius*p)
        val distance = radius*r*(1-1.5*h*sqrt(p)*con41) + 0.5*k*(1-c2)*cos2u
        if (!distance.isFinite() || distance < 1) return null
        val angle = atan2(sinU,cosU) - 0.25*h*(7*c2-1)*sin2u
        val asc = nodeM + 1.5*h*c*sin2u
        val inc = i + 1.5*h*c*s*cos2u
        val x = R*distance*cos(angle)
        val y = R*distance*sin(angle)
        return doubleArrayOf(x*cos(asc)-y*cos(inc)*sin(asc),
            x*sin(asc)+y*cos(inc)*cos(asc), y*sin(inc))
    }
}
