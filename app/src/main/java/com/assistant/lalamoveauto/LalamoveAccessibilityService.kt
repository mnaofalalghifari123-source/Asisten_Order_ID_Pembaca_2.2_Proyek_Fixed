package com.assistant.lalamoveauto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

data class AutomationStatus(val running: Boolean = false, val message: String = "Otomatisasi berhenti")

class LalamoveAccessibilityService : AccessibilityService() {
    companion object {
        private var instance: LalamoveAccessibilityService? = null
        private val bound = MutableStateFlow(false)
        val connected = bound.asStateFlow()
        private val status = MutableStateFlow(AutomationStatus())
        val automation = status.asStateFlow()

        // Both UI entry points and Android lifecycle callbacks use the same main looper.
        internal fun startAutomation(): Boolean {
            val service = instance ?: return false
            service.startSession()
            return true
        }
        internal fun stopAutomation() { instance?.stopSession() }

        internal fun readFromWidget(options: Options, finished: (String) -> Unit): Boolean {
            val service = instance ?: return false
            service.readOnce(options, finished)
            return true
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val events = Channel<Unit>(Channel.CONFLATED)
    private lateinit var driver: DriverWindow
    private lateinit var prefs: PrefsManager
    private var session: Job? = null
    private var manual: Job? = null
    private var generation = 0L
    private var windowEpoch = 0L
    private var gestureSequence = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        driver = DriverWindow(this, getString(R.string.driver_package))
        prefs = PrefsManager(this)
        instance = this
        bound.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) windowEpoch++
        if (status.value.running) events.trySend(Unit)
    }

    private fun report(message: String) { status.value = AutomationStatus(true, message) }

    private fun startSession() {
        if (session?.isActive == true) return
        manual?.cancel()
        val token = ++generation
        val cycle = OrderCycle()
        report("Memindai order…")
        session = scope.launch {
            while (generation == token) {
                val now = SystemClock.uptimeMillis()
                cycle.tick(now, prefs.options())
                if (cycle.stage is OrderCycle.Stage.Cooldown) {
                    delay(125)
                    continue
                }
                try {
                    step(cycle, token)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IncompleteTree) {
                    cycle.lostDetail()
                    report("Menunggu isi layar Driver…")
                } catch (_: IllegalStateException) {
                    cycle.abandon()
                    report("Menunggu jendela Driver…")
                } catch (_: SecurityException) {
                    stopSession("Akses ke jendela Driver terputus")
                    return@launch
                }
                // A sustained stream of content events cannot starve or flood the scanner.
                delay(90)
                withTimeoutOrNull(if (cycle.stage is OrderCycle.Stage.Detail) 100L else 620L) { events.receive() }
            }
        }
    }

    private suspend fun step(cycle: OrderCycle, token: Long) {
        if (!Settings.canDrawOverlays(this) || !WidgetStatus.flow.value) {
            stopSession("Widget tidak tersedia · otomatisasi berhenti")
            return
        }
        val options = prefs.options()
        val epoch = windowEpoch
        val result = withContext(Dispatchers.IO) {
            driver.capture()?.let { it to ScreenOrderCheck.inspect(it.root, options) }
        }
        if (generation != token || epoch != windowEpoch || prefs.options() != options) return
        val now = SystemClock.uptimeMillis()
        cycle.tick(now, options)
        if (result == null) {
            cycle.abandon()
            report(if (driver.unlocked()) "Menunggu Lalamove Driver…" else "Menunggu layar dibuka…")
            return
        }
        val (frame, screen) = result
        when (cycle.stage) {
            OrderCycle.Stage.Scan -> {
                if (screen.detail) {
                    report("Kembali ke daftar untuk memindai order")
                    return
                }
                val card = cycle.next(screen.cards, now)
                if (card == null) {
                    report("Memindai order…")
                } else if (driver.open(frame, card, options)) {
                    cycle.opened(card, options, SystemClock.uptimeMillis(), Random.nextLong(350, 601),
                        screen.cards.count { it.identity.fare == card.identity.fare } == 1)
                    report("Order cocok! Membuka detail…")
                } else {
                    cycle.rejected(card, now)
                    report("Kartu berubah atau belum dapat dibuka")
                }
            }
            is OrderCycle.Stage.Detail -> {
                if (!screen.detail) {
                    cycle.lostDetail()
                    return
                }
                if (ScreenOrderCheck.conflicts(frame.root, options)) {
                    cycle.abandon()
                    report("Detail berbeda dari filter")
                    return
                }
                if (!cycle.detailReady(OrderIdentity.from(frame.root), now)) {
                    report("Memeriksa detail order…")
                    return
                }
                val display = driver.display() ?: return
                val lane = screen.slider.lane(display, frame.root.bounds, screen.titledDetail)
                if (lane == null || !driver.permitsSwipe(frame, lane)) {
                    report("Menunggu area geser tersedia…")
                    return
                }
                sendSwipe(lane, cycle, token)
            }
            is OrderCycle.Stage.Cooldown -> Unit
        }
    }

    private fun sendSwipe(lane: SwipeLane, cycle: OrderCycle, token: Long) {
        val path = Path().apply {
            moveTo(lane.from, lane.y)
            val width = lane.to - lane.from
            cubicTo(lane.from + width * 0.3f, lane.y - lane.bend,
                lane.to - width * 0.25f, lane.y - lane.bend, lane.to, lane.y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, Random.nextLong(300, 451))).build()
        report("Menggeser ambil order…")
        val sequence = ++gestureSequence
        fun current() = generation == token && gestureSequence == sequence && cycle.stage is OrderCycle.Stage.Cooldown
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                if (current()) report("Geser terkirim · jeda 4 detik")
            }
            override fun onCancelled(gestureDescription: GestureDescription) {
                if (current()) report("Geser dibatalkan sistem · jeda 4 detik")
            }
        }, null)
        cycle.gesture(SystemClock.uptimeMillis(), accepted)
        if (!accepted) report("Gesture ditolak Android · jeda 4 detik")
    }

    private fun readOnce(options: Options, finished: (String) -> Unit) {
        if (status.value.running || manual?.isActive == true) { finished(getString(R.string.busy)); return }
        val epoch = windowEpoch
        manual = scope.launch {
            val message = try {
                val captured = withContext(Dispatchers.IO) {
                    driver.capture()?.let { ScreenOrderCheck.read(it.root, options).message() }
                }
                when {
                    !driver.unlocked() -> getString(R.string.screen_locked)
                    windowEpoch != epoch -> getString(R.string.changed_window)
                    else -> captured ?: getString(R.string.driver_foreground)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IncompleteTree) { getString(R.string.unreadable) }
            catch (_: SecurityException) { getString(R.string.unreadable) }
            catch (_: IllegalStateException) { getString(R.string.unreadable) }
            if (instance === this@LalamoveAccessibilityService) finished(message)
        }
    }

    private fun stopSession(message: String = "Otomatisasi berhenti") {
        generation++
        session?.cancel()
        session = null
        status.value = AutomationStatus(false, message)
    }

    private fun disconnect() {
        if (instance === this) {
            stopSession()
            instance = null
            bound.value = false
        }
        manual?.cancel()
    }

    override fun onInterrupt() {
        windowEpoch++
        manual?.cancel()
        stopSession("Layanan diinterupsi · tekan Mulai untuk melanjutkan")
    }
    override fun onUnbind(intent: Intent?): Boolean { disconnect(); return super.onUnbind(intent) }
    override fun onDestroy() { disconnect(); scope.cancel(); events.close(); super.onDestroy() }
}
