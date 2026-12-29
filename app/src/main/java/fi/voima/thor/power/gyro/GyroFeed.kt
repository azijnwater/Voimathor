package fi.voima.thor.power.gyro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import fi.voima.thor.core.Thor
import fi.voima.thor.core.helper.HelperClient

/** Reads the gyroscope while a game uses it and sends the stick's way to the root helper. The sensor is off otherwise. */
class GyroFeed(context: Context, private val client: HelperClient) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Thor.TOP_DISPLAY)
    private var thread: HandlerThread? = null
    private var stick = GyroStick(5)
    private val bias = GyroBiasTracker()
    private var hasGravity = false
    private var gx = 0f
    private var gy = 0f
    private var gz = 0f
    private var last = Deflection.NONE

    /** Why it can't, or null when it runs. [hold]: a button's code, or null for always. */
    @Synchronized fun start(speed: Int, flip: Boolean, hold: Int?): String? {
        stop()
        val gyro = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return "this Thor has no gyroscope"
        client.gyro(on = true, hold).onFailure { return it.message ?: "the root helper said no" }
        stick = GyroStick(speed, flip)
        bias.reset()
        hasGravity = false
        val t = HandlerThread("voima-gyro").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        sensors.registerListener(this, gyro, PERIOD_US, 0, handler)
        // Gravity projects horizontal yaw onto world-up so the clamshell base works accurately at any tilt angle.
        val grav = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (grav != null) {
            sensors.registerListener(this, grav, GRAVITY_PERIOD_US, 0, handler)
        }
        return null
    }

    @Synchronized fun stop() {
        val t = thread ?: return
        sensors?.unregisterListener(this)
        t.quitSafely()
        thread = null
        hasGravity = false
        last = Deflection.NONE
        client.gyro(on = false, null)
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                gx = e.values[0]
                gy = e.values[1]
                gz = e.values[2]
                hasGravity = true
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!hasGravity) {
                    gx = e.values[0]
                    gy = e.values[1]
                    gz = e.values[2]
                    hasGravity = true
                } else {
                    // Low-pass filter accelerometer fallback to isolate gravity.
                    gx += 0.15f * (e.values[0] - gx)
                    gy += 0.15f * (e.values[1] - gy)
                    gz += 0.15f * (e.values[2] - gz)
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                val c = bias.correct(e.values[0], e.values[1], e.values[2])
                val rot = display?.rotation ?: 0
                val to = if (hasGravity) {
                    stick.of(c[0], c[1], c[2], gx, gy, gz, rot)
                } else {
                    stick.of(c[0], c[1], c[2], rot)
                }
                // A Thor that is held still sends nothing.
                if (to == Deflection.NONE && last == Deflection.NONE) return
                last = to
                if (client.gyroTurn(to).isFailure) last = Deflection.NONE
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        /** 100 a second: more than any game's frames, and Android gives it without a permission. */
        const val PERIOD_US = 10_000
        const val GRAVITY_PERIOD_US = 20_000
    }
}
