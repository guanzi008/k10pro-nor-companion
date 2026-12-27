// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.sat

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import kotlin.math.sqrt

internal enum class CompassHealth { STARTING, READY, CALIBRATE, UNAVAILABLE }
internal data class PhoneDirection(val point: SkyPoint? = null, val health: CompassHealth = CompassHealth.STARTING)

/** Register only while the pass screen is resumed. No GPS bearing or
 * game rotation vector can replace an absolute magnetic heading. */
internal class DirectionSensor(
    private val view: View,
    private val mount: Mount,
    observer: Observer,
    private val receive: (PhoneDirection) -> Unit
) : SensorEventListener {
    private val manager = view.context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val declination = GeomagneticField(observer.lat.toFloat(),observer.lon.toFloat(),
        observer.altitude.toFloat(),System.currentTimeMillis()).declination.toDouble()
    private val handler = Handler(Looper.getMainLooper())
    private val filter = DirectionFilter()
    private val rotation = FloatArray(9)
    private val gravity = FloatArray(3)
    private val magnetic = FloatArray(3)
    private var haveGravity = false
    private var haveMagnetic = false
    private var fieldUnreliable = false
    private var lastSample = 0L
    private var published = 0L
    private var active = false
    private val watchdog = object : Runnable {
        override fun run() {
            if (!active) return
            if (SystemClock.elapsedRealtime() - lastSample > 2200)
                receive(PhoneDirection(health=CompassHealth.UNAVAILABLE))
            handler.postDelayed(this,1000)
        }
    }

    fun start() {
        if (active) return
        active = true
        lastSample = SystemClock.elapsedRealtime()
        receive(PhoneDirection())
        fun register(type: Int): Boolean {
            val sensor = manager.getDefaultSensor(type) ?: return false
            return manager.registerListener(this,sensor,SensorManager.SENSOR_DELAY_GAME)
        }
        if (!register(Sensor.TYPE_ROTATION_VECTOR) && !register(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) &&
            !(register(Sensor.TYPE_ACCELEROMETER) && register(Sensor.TYPE_MAGNETIC_FIELD))) {
            stop()
            receive(PhoneDirection(health=CompassHealth.UNAVAILABLE))
            return
        }
        handler.postDelayed(watchdog,2500)
    }

    fun stop() {
        active = false
        handler.removeCallbacks(watchdog)
        manager.unregisterListener(this)
        haveGravity = false
        haveMagnetic = false
        fieldUnreliable = false
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || event.values.size < 3) return
        var uncertain = false
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotation,event.values)
                uncertain = event.accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW ||
                    (event.values.getOrNull(4) ?: -1f) > 0.35f
            }
            Sensor.TYPE_ACCELEROMETER -> {
                event.values.copyInto(gravity,0,0,3)
                haveGravity = true
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                event.values.copyInto(magnetic,0,0,3)
                haveMagnetic = true
                val field = sqrt(magnetic.sumOf { it.toDouble()*it })
                fieldUnreliable = field !in 20.0..75.0 || event.accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
            }
            else -> return
        }
        if (haveGravity || haveMagnetic) {
            if (!haveGravity || !haveMagnetic || !SensorManager.getRotationMatrix(rotation,null,gravity,magnetic)) return
            uncertain = fieldUnreliable
        }
        val point = filter.sample(rotation,view.display?.rotation ?: 0,mount,declination,event.timestamp) ?: return
        lastSample = SystemClock.elapsedRealtime()
        if (lastSample-published < 32) return
        published = lastSample
        receive(PhoneDirection(point,if (uncertain) CompassHealth.CALIBRATE else CompassHealth.READY))
    }
}
