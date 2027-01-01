package fi.voima.thor.panel.root

import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.MessageQueue
import android.os.Parcel
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.Choreographer
import android.view.InputChannel
import android.view.InputDevice
import android.view.InputEvent
import android.view.InputEventReceiver
import android.view.MotionEvent
import fi.voima.thor.core.Thor
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import kotlin.math.abs

/** The top screen as Android has it turned now. */
internal data class TopScreen(val width: Int, val height: Int, val rotation: Int, val density: Float) {
    /** From the touchscreen's own upright measures, which are one larger than the pixels. */
    fun sample(at: Long, rawX: Int, rawY: Int): TouchSample {
        val sideways = rotation % 2 == 1
        val across = (if (sideways) height else width).toFloat()
        val along = (if (sideways) width else height).toFloat()
        val x = rawX * across / (across + 1)
        val y = rawY * along / (along + 1)
        return when (rotation) {
            1 -> TouchSample(at, y, across - x)
            2 -> TouchSample(at, across - x, along - y)
            3 -> TouchSample(at, along - y, x)
            else -> TouchSample(at, x, y)
        }
    }

    fun rawX(x: Float, y: Float) = when (rotation) { 1 -> height - y; 2 -> width - x; 3 -> y; else -> x }.toInt()
    fun rawY(x: Float, y: Float) = when (rotation) { 1 -> x; 2 -> height - y; 3 -> width - x; else -> y }.toInt()
}

/**
 * Watches swipes up from the bottom edge of the top screen, in the root helper. It never takes a touch: Android's own gesture stays in
 * charge of going home, switching sideways, a swipe that is taken back and everything in games. That Android accepted a swipe
 * shows when it takes the touch from everyone, this monitor included. From there the finger is read from the touchscreen itself.
 *
 * Android removes the monitor by itself when the helper is gone, and its own recent apps opens when nobody answers.
 */
internal object GestureMonitor {
    private const val TAG = "VoimaGestureMon"
    private const val MONITOR_NAME = "voima-swipe-up"
    const val DESCRIPTOR = "fi.voima.thor.IGestureCallback"
    const val TX_GESTURE = IBinder.FIRST_CALL_TRANSACTION
    /** Android follows a swipe up. Says [OVER_HOME] when that is where it started, and it doesn't go sideways to the next app. */
    const val TAKEN = 1
    const val OVER_HOME = "home"
    /** We claimed the first swipe up over the home app while its bars were hidden, so Android's swipe never started. */
    const val SELF_HOME = "self-home"
    /** Android's recent apps would come up now. */
    const val PAUSED = 2
    /** The finger left, and Android opens its recent apps, goes home or goes back to the app. */
    const val ENDS_RECENTS = 3
    const val ENDS_HOME = 4
    const val ENDS_BACK = 5
    /** A swipe home that Android left to the app, because the app hides the bars. */
    const val LEFT_ALONE = 6
    /** As [ENDS_HOME] or [ENDS_BACK], but it went so far sideways that Android may go to the next app. */
    const val ENDS_SIDEWAYS = 7
    /** The finger went on, before the pause. */
    const val MOVED = 8
    /** A bottom-edge swipe that didn't trigger ours (e.g. immersive first swipe, or no touch device). */
    const val IGNORED = 9

    private val lock = Any()
    private var running: Running? = null

    fun set(enabled: Boolean, cb: IBinder?): Boolean = synchronized(lock) {
        running?.stop()
        running = null
        if (!enabled || cb == null) return true
        runCatching { running = Running(cb) }.onFailure { Log.w(TAG, "no gesture monitor", it) }.isSuccess
    }

    private fun gone(which: Running) = synchronized(lock) {
        if (running === which) {
            running = null
            which.stop()
        }
    }

    private class Running(private val callback: IBinder) {
        private val thread = HandlerThread("voima-gesture-mon", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { isDaemon = true; start() }
        private val handler = Handler(thread.looper)
        private val death = IBinder.DeathRecipient { gone(this) }
        private val monitor: Any
        private var receiver: InputEventReceiver? = null
        private var follow: Follow? = null

        init {
            try {
                val input = service("input", "android.hardware.input.IInputManager")
                val make = input.javaClass.methods.first { it.name == "monitorGestureInput" }
                monitor = when (make.parameterCount) {
                    3 -> make.invoke(input, Binder(), MONITOR_NAME, Thor.TOP_DISPLAY)
                    else -> make.invoke(input, MONITOR_NAME, Thor.TOP_DISPLAY)
                } ?: error("no monitor")
                val channel = monitor.javaClass.getMethod("getInputChannel").invoke(monitor) as InputChannel
                receiver = object : InputEventReceiver(channel, thread.looper) {
                    override fun onInputEvent(event: InputEvent) = finishThenSee(event, { finishInputEvent(event, false) }, ::seen)
                }
                callback.linkToDeath(death, 0)
            } catch (t: Throwable) {
                thread.quit()
                throw t
            }
        }

        private fun seen(event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    follow?.stop()
                    follow = null
                    // The top screen is 1080 pixels at its narrowest, so most touches cost no more than this.
                    if (event.y < SHORT_SIDE - EDGE_DP * MAX_DENSITY) return
                    val screen = screen()
                    if (event.y < screen.height - EDGE_DP * screen.density) return
                    // Android's own gesture and recent apps serve this finger: once Android takes it, no touchscreen file here shows it.
                    if (event.device?.let { isTouchMode(it.vendorId, it.productId) } == true) return
                    follow = Follow(screen, handler, event, ::tell) {
                        runCatching { monitor.javaClass.getMethod("pilferPointers").invoke(monitor) }
                    }
                }
                MotionEvent.ACTION_MOVE -> follow?.motion(event)
                MotionEvent.ACTION_CANCEL -> follow?.taken()
                MotionEvent.ACTION_UP -> follow?.leftAlone()
            }
        }

        /** [up]: how far the finger is above where it began, on a screen 1080 high. */
        private fun tell(what: Int, more: String, up: Float) {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeInt(what)
                data.writeString(more)
                data.writeFloat(up)
                callback.transact(TX_GESTURE, data, null, IBinder.FLAG_ONEWAY)
            } catch (t: Throwable) {
                Log.w(TAG, "nobody hears", t)
            } finally {
                data.recycle()
            }
        }

        fun stop() {
            runCatching { callback.unlinkToDeath(death, 0) }
            OverviewSwitch.android.release()
            handler.post {
                follow?.stop()
                runCatching { receiver?.dispose() }
                runCatching { monitor.javaClass.getMethod("dispose").invoke(monitor) }
                thread.quitSafely()
            }
        }
    }

    /** One finger, from the edge until it leaves. On the monitor's thread. */
    private class Follow(
        private val screen: TopScreen,
        private val handler: Handler,
        down: MotionEvent,
        private val say: (Int, String, Float) -> Unit,
        private val pilfer: () -> Unit = {},
    ) : Choreographer.FrameCallback {
        private val swipe = AndroidsSwipe(screen.density)
        private val slot = down.getPointerId(0)
        private val downAt = down.eventTime * 1_000_000
        private var rawX = screen.rawX(down.x, down.y)
        private var rawY = screen.rawY(down.x, down.y)
        private var nowSlot = slot
        private var lastMotionAt = downAt
        private var liftedAt = -1L
        private var changed = false
        private var taken = false
        private var selfTaken = false
        private var told = false
        private var framed = false
        private var toldUp = 0f
        private var overHome = false
        private var fd: FileDescriptor? = null
        private val buffer = ByteBuffer.allocateDirect(EVENT_BYTES * 64).order(ByteOrder.nativeOrder())
        /** The touchscreen's file counts from 1970, and Android's touches and frames from the start of the Thor. */
        private val offset = Instant.now().let { it.epochSecond * 1_000_000_000 + it.nano } - System.nanoTime()
        private val stillCheck = Runnable {
            swipe.still(System.nanoTime())
            act()
        }
        private val staleCheck = Runnable {
            if (fd != null) {
                if (taken) tell(IGNORED, "timed out waiting for lift")
                stop()
            }
        }

        private fun tell(what: Int, more: String) = say(what, more, swipe.up * STAGE_HIGH / screen.height)

        init {
            // Asked before it is needed: Android takes the touch a moment later, and then every millisecond shows.
            handler.post {
                if (fd == null) return@post
                overHome = runCatching { RecentTasks.android.homeInFront() }.getOrDefault(false)
                // Capture the front app's snapshot as soon as the finger touches the swipe zone (60-100 ms before TAKEN).
                if (!overHome) {
                    runCatching { RecentTasks.android.pictureSoon() }
                    handler.postDelayed({ RecentTasks.android.forgetPicture() }, PICTURE_KEPT_MS)
                }
            }
            swipe.down(TouchSample(downAt, down.x, down.y))
            val file = TopFinger.device()
            if (file != null) {
                fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0).also {
                    handler.looper.queue.addOnFileDescriptorEventListener(it, MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT) { _, _ ->
                        read()
                        if (fd == null) 0 else MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT
                    }
                }
                handler.postDelayed(staleCheck, STALE_MS)
            }
        }

        /** Feeds pre-cancel MotionEvents so early moves are never lost while the evdev fd opens under CPU load. */
        fun motion(event: MotionEvent) {
            if (taken) return
            val idx = event.findPointerIndex(slot)
            if (idx < 0) return
            for (h in 0 until event.historySize) {
                val at = event.getHistoricalEventTime(h) * 1_000_000
                if (at > lastMotionAt) {
                    val x = event.getHistoricalX(idx, h)
                    val y = event.getHistoricalY(idx, h)
                    lastMotionAt = at
                    rawX = screen.rawX(x, y)
                    rawY = screen.rawY(x, y)
                    swipe.move(TouchSample(at, x, y))
                }
            }
            val at = event.eventTime * 1_000_000
            if (at > lastMotionAt) {
                val x = event.getX(idx)
                val y = event.getY(idx)
                lastMotionAt = at
                rawX = screen.rawX(x, y)
                rawY = screen.rawY(x, y)
                swipe.move(TouchSample(at, x, y))
            }
            // Over the home app, the first swipe up counts even when it hides the bars (IMMERSIVE_STICKY).
            // Games and other apps keep Android's bar-reveal first swipe so nobody leaves a game by accident.
            if (!taken && overHome && fd != null && swipe.up >= SELF_SLOP_DP * screen.density && swipe.up > abs(swipe.side) * 1.5f) {
                takeSelfHome()
                return
            }
            act()
        }

        private fun takeSelfHome() {
            if (taken || fd == null) return
            taken = true
            selfTaken = true
            pilfer()
            swipe.taken()
            tell(TAKEN, SELF_HOME)
            if (liftedAt >= 0) {
                left(liftedAt)
                return
            }
            act()
        }

        fun taken() {
            if (taken) return
            if (fd == null) {
                tell(IGNORED, "no touch device")
                return
            }
            taken = true
            OverviewSwitch.android.taken()
            swipe.taken()
            tell(TAKEN, if (!swipe.sideways && overHome) OVER_HOME else "")
            if (liftedAt >= 0) {
                left(liftedAt)
                return
            }
            act()
        }

        /** Android didn't take it, so it was the app's. */
        fun leftAlone() {
            if (taken || fd == null) return
            read()
            val upDp = swipe.up / screen.density
            val sideDp = swipe.side / screen.density
            val end = swipe.up(System.nanoTime())
            stop()
            if (end == AndroidsSwipe.End.HOME) {
                tell(LEFT_ALONE, "")
            } else if (upDp >= 16f) {
                tell(IGNORED, "not taken by Android (%.0f dp up, %.0f to the side; bars hidden or app took it)".format(upDp, sideDp))
            }
        }

        private fun read() {
            while (true) {
                val file = fd ?: return
                buffer.clear()
                val count = try {
                    Os.read(file, buffer)
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EAGAIN) stop()
                    return
                }
                if (count <= 0) return
                buffer.flip()
                while (buffer.remaining() >= EVENT_BYTES && fd != null) {
                    val at = buffer.long * 1_000_000_000 + buffer.long * 1_000 - offset
                    one(at, buffer.short.toInt(), buffer.short.toInt(), buffer.int)
                }
            }
        }

        private fun one(at: Long, type: Int, code: Int, value: Int) {
            if (type == EV_SYN) {
                if (changed && at > lastMotionAt) {
                    lastMotionAt = at
                    swipe.move(screen.sample(at, rawX, rawY))
                }
                changed = false
                act()
                return
            }
            if (type != EV_ABS) return
            when (code) {
                ABS_MT_SLOT -> nowSlot = value
                ABS_MT_POSITION_X -> if (nowSlot == slot) { rawX = value; changed = true }
                ABS_MT_POSITION_Y -> if (nowSlot == slot) { rawY = value; changed = true }
                ABS_MT_TRACKING_ID -> if (nowSlot == slot && value == -1) {
                    if (taken) left(at) else liftedAt = at
                }
            }
        }

        private fun left(at: Long) {
            val androids = swipe.up(at) ?: run {
                tell(IGNORED, "ended before slop (%.0f dp up, %.0f to the side in %d ms)".format(
                    swipe.up / screen.density, swipe.side / screen.density, (at - downAt) / 1_000_000,
                ))
                return stop()
            }
            act()
            val opens = !told && (androids == AndroidsSwipe.End.RECENTS || overHome && swipe.opensOverHome(androids))
            if (opens) {
                told = true
                tell(PAUSED, "")
            }
            val end = if (opens) AndroidsSwipe.End.RECENTS else androids
            val density = screen.density
            val why = when {
                end == AndroidsSwipe.End.RECENTS -> if (told) "paused" else "paused at lift"
                !told && swipe.maySwitch -> "sideways"
                end == AndroidsSwipe.End.HOME -> "fast or high"
                else -> "pulled back or short"
            }
            tell(
                when {
                    end != AndroidsSwipe.End.RECENTS && !told && swipe.maySwitch -> ENDS_SIDEWAYS
                    end == AndroidsSwipe.End.RECENTS -> ENDS_RECENTS
                    end == AndroidsSwipe.End.HOME -> ENDS_HOME
                    else -> ENDS_BACK
                },
                "$why: %.0f dp up, %.0f to the side in %d ms, %.2f dp/ms at the end".format(
                    swipe.up / density, swipe.side / density, (at - downAt) / 1_000_000, -swipe.speedY / density,
                ),
            )
            stop()
        }

        override fun doFrame(frameTimeNanos: Long) {
            framed = false
            swipe.frame(frameTimeNanos)
            act()
            if (taken && !told && fd != null && abs(swipe.up - toldUp) >= 1) {
                toldUp = swipe.up
                tell(MOVED, "")
            }
        }

        private fun act() {
            if (fd == null) return
            if (taken && swipe.everPaused && !told) {
                told = true
                tell(PAUSED, "")
            }
            if (swipe.wantsFrame && !framed) {
                framed = true
                Choreographer.getInstance().postFrameCallback(this)
            }
            handler.removeCallbacks(stillCheck)
            if (swipe.pausesAt >= 0 && !told) handler.postDelayed(stillCheck, ((swipe.pausesAt - System.nanoTime()) / 1_000_000 + 1).coerceAtLeast(0))
            handler.removeCallbacks(staleCheck)
            handler.postDelayed(staleCheck, STALE_MS)
        }

        fun stop() {
            val file = fd ?: return
            fd = null
            if (taken && !selfTaken) OverviewSwitch.android.left()
            handler.removeCallbacks(stillCheck)
            handler.removeCallbacks(staleCheck)
            if (framed) Choreographer.getInstance().removeFrameCallback(this)
            handler.looper.queue.removeOnFileDescriptorEventListener(file)
            runCatching { Os.close(file) }
        }

        private companion object {
            const val STALE_MS = 10_000L
            /** Upward travel over a bars-hidden home app before we claim the swipe ourselves (past Android's 24 dp slop). */
            const val SELF_SLOP_DP = 28f
            const val EVENT_BYTES = 24
            const val PICTURE_KEPT_MS = 3_000L
            const val EV_SYN = 0
            const val EV_ABS = 3
            const val ABS_MT_SLOT = 0x2f
            const val ABS_MT_POSITION_X = 0x35
            const val ABS_MT_POSITION_Y = 0x36
            const val ABS_MT_TRACKING_ID = 0x39
        }
    }

    /**
     * Android holds a controller button back until every touch before it is finished, so [finish] comes before any work.
     * That gives [event] back to Android, and [see] gets a copy for as long as it runs.
     */
    fun finishThenSee(event: InputEvent, finish: () -> Unit, see: (MotionEvent) -> Unit) {
        val copy = try {
            (event as? MotionEvent)?.takeIf { it.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) }?.let { MotionEvent.obtain(it) }
        } finally {
            finish()
        } ?: return
        try {
            see(copy)
        } catch (t: Throwable) {
            Log.w(TAG, "touch", t)
        } finally {
            copy.recycle()
        }
    }

    /** The touchpad's virtual touchscreen, by the numbers voima_panel_keyboard.h gives it. */
    fun isTouchMode(vendor: Int, product: Int) = vendor == 0x1209 && product == 0x5603

    /** Android's own height for the swipe up. */
    private const val EDGE_DP = 32f
    private const val MAX_DENSITY = 4f
    private const val SHORT_SIDE = 1080f
    private const val STAGE_HIGH = 1080f

    private fun service(name: String, type: String): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as IBinder?
            ?: error("$name is not running")
        return Class.forName("$type\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
    }

    private fun screen(): TopScreen {
        val display = service("display", "android.hardware.display.IDisplayManager")
        val info = display.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(display, Thor.TOP_DISPLAY)!!
        fun int(name: String) = info.javaClass.getField(name).getInt(info)
        return TopScreen(int("logicalWidth"), int("logicalHeight"), int("rotation"), int("logicalDensityDpi") / 160f)
    }
}
