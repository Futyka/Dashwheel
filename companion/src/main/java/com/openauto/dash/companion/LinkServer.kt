package com.openauto.dash.companion

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.openauto.dash.link.ActionResult
import com.openauto.dash.link.CallCommand
import com.openauto.dash.link.CarLocation
import com.openauto.dash.link.ParkingTimer
import com.openauto.dash.link.CarLog
import com.openauto.dash.link.CarLogAck
import com.openauto.dash.link.CarLookAck
import com.openauto.dash.link.DialResult
import com.openauto.dash.link.Dismiss
import com.openauto.dash.link.DriveReport
import com.openauto.dash.link.DriveSync
import com.openauto.dash.link.Hello
import com.openauto.dash.link.IdleGuard
import com.openauto.dash.link.LINK_BLUETOOTH_NAME
import com.openauto.dash.link.LINK_BLUETOOTH_UUID
import com.openauto.dash.link.LINK_PORT
import com.openauto.dash.link.LinkMessage
import com.openauto.dash.link.LinkSession
import com.openauto.dash.link.MarkRead
import com.openauto.dash.link.CarNotices
import com.openauto.dash.link.FuelReport
import com.openauto.dash.link.FuelSync
import com.openauto.dash.link.PhoneAbilities
import com.openauto.dash.link.PhoneMediaKey
import com.openauto.dash.link.SendText
import com.openauto.dash.link.TextSent
import com.openauto.dash.link.ObdClose
import com.openauto.dash.link.ObdOpen
import com.openauto.dash.link.ObdTx
import com.openauto.dash.link.Ping
import com.openauto.dash.link.Pong
import com.openauto.dash.link.Reply
import com.openauto.dash.link.SecureChannel
import com.openauto.dash.link.PhotoAnswer
import com.openauto.dash.link.RescueResult
import com.openauto.dash.link.CarTelemetry
import com.openauto.dash.link.KeepClip
import com.openauto.dash.link.TypeResult
import com.openauto.dash.link.TypingAccess
import com.openauto.dash.link.PointerAccess
import com.openauto.dash.link.UnknownPairingException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

sealed interface LinkState {
    data object Off : LinkState
    /** Listening: waiting for the head unit to dial in, over the hotspot or over Bluetooth. */
    data object Waiting : LinkState
    /** Neither the port nor Bluetooth could be opened: nothing is listening, the car can't reach this phone. */
    data object Unavailable : LinkState
    data class Connected(val unitName: String) : LinkState
}

/**
 * The phone's end of the link: a TCP server on [LINK_PORT] and a Bluetooth
 * (RFCOMM) service. The head unit, on this phone's hotspot, dials the hotspot
 * gateway (this phone); or, with no hotspot, dials this phone over Bluetooth.
 * Either way it proves it holds a pairing secret, then receives the
 * notifications and sends back replies. Nothing gets further without that
 * secret. One head unit at a time; a new connection replaces the old one.
 * Run by [LinkService], which keeps the process alive.
 */
object LinkServer {
    private const val TAG = "LinkServer"
    private const val HANDSHAKE_TIMEOUT_MS = 10_000
    /**
     * The whole handshake, however its bytes come: three small frames take a second or two, and
     * the timeout above only counts silence, so a byte every few seconds held one of the
     * [MAX_HANDSHAKES] places for good.
     */
    private const val HANDSHAKE_DEADLINE_MS = 20_000L
    /** The head unit pings every 15 s; three missed pings and the link is dropped. */
    private const val IDLE_TIMEOUT_MS = 45_000
    /** Connections still proving their pairing at once; more are turned away. */
    private const val MAX_HANDSHAKES = 4
    /** Bluetooth off, or not allowed yet: looked at again this often, so switching it on is enough. */
    private const val BLUETOOTH_RETRY_MS = 15_000L

    private val _state = MutableStateFlow<LinkState>(LinkState.Off)
    val state: StateFlow<LinkState> = _state

    /**
     * What last happened on the link, as a short technical line under the
     * status: read out when the car does not connect, to tell where it stops.
     */
    private val _lastEvent = MutableStateFlow<String?>(null)
    val lastEvent: StateFlow<String?> = _lastEvent

    /** [logged]: what goes to the system log, when [line] names someone (logs get shared in bug reports). */
    fun note(line: String, logged: String = line) {
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        _lastEvent.value = "$time  ${line.trim().take(140)}"
        Log.i(TAG, logged)
    }

    private val main = Handler(Looper.getMainLooper())
    // Everything written to the socket goes through one thread, in order, off the main thread.
    private val sender = Executors.newSingleThreadExecutor()
    private val handshakes = Semaphore(MAX_HANDSHAKES)
    private var server: ServerSocket? = null
    private var bluetoothServer: BluetoothServerSocket? = null
    /** Listening at all (over the port, over Bluetooth, or both). */
    @Volatile private var running = false
    /** Told apart per start, so a Bluetooth loop left over from before a stop() ends instead of doubling up. */
    @Volatile private var generation = 0
    @Volatile private var session: LinkSession? = null

    /** One head unit's connection, whatever carries it. */
    private class Conn(
        /** Who it is, for the log line. */
        val label: String,
        val input: InputStream,
        val output: OutputStream,
        val close: () -> Unit,
        /** TCP ends a blocked read with a socket timeout. Bluetooth has none: null, an [IdleGuard] watches it instead. */
        val setReadTimeout: ((Int) -> Unit)?
    )

    @Synchronized
    fun start(context: Context) {
        if (running) return
        val app = context.applicationContext
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(LINK_PORT))
            }
        } catch (e: IOException) {
            Log.w(TAG, "cannot listen on $LINK_PORT", e)
            note("cannot listen on port $LINK_PORT: ${e.message.orEmpty()}")
            null
        }
        // No Bluetooth on this phone and no port: nothing can reach it.
        if (socket == null && bluetoothAdapter(app) == null) {
            _state.value = LinkState.Unavailable
            return
        }
        server = socket
        running = true
        val mine = ++generation
        _state.value = LinkState.Waiting
        if (socket != null) {
            note("listening on port $LINK_PORT")
            Thread({ acceptLoop(app, socket) }, "link-accept").start()
        }
        // For a head unit with no hotspot to dial: the same link over Bluetooth.
        Thread({ bluetoothLoop(app, mine) }, "link-bluetooth").start()
    }

    @Synchronized
    fun stop() {
        running = false
        generation++
        runCatching { server?.close() }
        server = null
        runCatching { bluetoothServer?.close() }
        bluetoothServer = null
        session?.close()
        session = null
        // The session's own end no longer sees itself as the current one, and skips this.
        ObdRelay.close()
        _state.value = LinkState.Off
    }

    /** Ends the link of the pairing [id] now (the driver removed it), rather than at its next message. */
    fun forget(id: String) {
        val current = session ?: return
        if (current.pairingId == id) current.close()
    }

    /** What this phone can do for the car right now ([PhoneAbilities]); sent on link up and whenever one changes. */
    fun abilities(context: Context) = PhoneAbilities(
        sendsTexts = TextSender.canSend(context),
        notifications = PhoneNotificationListener.granted(context)
    )

    /** Sends to the connected head unit, if any. Safe from any thread. */
    fun send(message: LinkMessage) {
        val current = session ?: return
        sender.execute { current.sendOrClose(message) }
    }

    /**
     * Sends [message] unless the one sent before it under the same [waiting] flag is still to be written:
     * for what is only worth its newest (Road watch's drawing, five a second). On a link slower than they
     * come, they would otherwise pile up in the queue ahead of the scenes that carry the warnings.
     */
    fun sendNewest(message: LinkMessage, waiting: java.util.concurrent.atomic.AtomicBoolean) {
        val current = session ?: return
        if (!waiting.compareAndSet(false, true)) return
        runCatching {
            sender.execute { try { current.sendOrClose(message) } finally { waiting.set(false) } }
        }.onFailure { waiting.set(false) }
    }

    /**
     * Sends to the connected head unit and waits until it is written, in order
     * with [send]. False when there is no link or it broke. Not from the main thread.
     */
    fun sendAndWait(message: LinkMessage): Boolean {
        val current = session ?: return false
        return runCatching { sender.submit<Boolean> { current.sendOrClose(message) }.get() }.getOrDefault(false)
    }

    private fun acceptLoop(context: Context, socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break
            }
            val from = client.inetAddress?.hostAddress ?: "?"
            // The head unit dials from the phone's hotspot; any other network is not listened to.
            if (!HotspotGate.allows(context, client)) {
                note("$from: not on the hotspot, turned away")
                runCatching { client.close() }
                continue
            }
            // A flood of connections that never finish their handshake is turned away.
            if (!handshakes.tryAcquire()) {
                note("$from: busy, turned away")
                runCatching { client.close() }
                continue
            }
            note("$from: connected, checking the pairing")
            Thread({ serveTcp(context, client, from) }, "link-session").start()
        }
    }

    private fun serveTcp(context: Context, client: Socket, from: String) {
        val conn = try {
            client.tcpNoDelay = true
            Conn(
                from, client.getInputStream(), client.getOutputStream(),
                close = { runCatching { client.close() } },
                setReadTimeout = { client.soTimeout = it }
            )
        } catch (e: IOException) {
            handshakes.release()
            runCatching { client.close() }
            return
        }
        serve(context, conn)
    }

    private fun bluetoothAdapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    /**
     * Offers the link as a Bluetooth service (RFCOMM) the head unit can dial once
     * it is paired with this phone. Bluetooth being off, or its permission not
     * granted yet, is waited out rather than given up on.
     */
    @SuppressLint("MissingPermission") // a missing grant throws SecurityException, caught below
    private fun bluetoothLoop(context: Context, mine: Int) {
        while (running && generation == mine) {
            val listening = try {
                bluetoothAdapter(context)?.listenUsingRfcommWithServiceRecord(LINK_BLUETOOTH_NAME, UUID.fromString(LINK_BLUETOOTH_UUID))
            } catch (e: IOException) {
                null // Bluetooth is off.
            } catch (e: SecurityException) {
                note("Bluetooth: not allowed on this phone")
                null
            }
            if (listening == null) {
                try {
                    Thread.sleep(BLUETOOTH_RETRY_MS)
                } catch (e: InterruptedException) {
                    return
                }
                continue
            }
            synchronized(this) {
                if (!running || generation != mine) {
                    runCatching { listening.close() }
                    return
                }
                bluetoothServer = listening
            }
            note("listening on Bluetooth")
            try {
                while (running && generation == mine) {
                    val client = listening.accept()
                    // A flood of connections that never finish their handshake is turned away.
                    if (!handshakes.tryAcquire()) {
                        note("Bluetooth: busy, turned away")
                        runCatching { client.close() }
                        continue
                    }
                    note("Bluetooth: connected, checking the pairing")
                    Thread({ serveBluetooth(context, client) }, "link-bt-session").start()
                }
            } catch (e: IOException) {
                // Closed by stop(), or Bluetooth was switched off: listen again once it is back.
            } finally {
                runCatching { listening.close() }
                synchronized(this) { if (bluetoothServer === listening) bluetoothServer = null }
            }
        }
    }

    private fun serveBluetooth(context: Context, client: BluetoothSocket) {
        val conn = try {
            Conn(
                "Bluetooth", client.inputStream, client.outputStream,
                close = { runCatching { client.close() } },
                setReadTimeout = null
            )
        } catch (e: IOException) {
            handshakes.release()
            runCatching { client.close() }
            return
        }
        serve(context, conn)
    }

    /** The last link's end as [note]d, told to the car at the next link: its log is the one testers send. */
    @Volatile private var lastEnd: String? = null

    private fun serve(context: Context, conn: Conn) {
        // Bluetooth has no read timeout: a guard closes a link that went quiet instead.
        val guard = if (conn.setReadTimeout == null) IdleGuard(HANDSHAKE_TIMEOUT_MS.toLong(), conn.close).start() else null
        // Never kicked: it closes a handshake still not done at the deadline, and is stopped as soon as one is.
        val deadline = IdleGuard(HANDSHAKE_DEADLINE_MS, conn.close).start()
        val link = try {
            conn.setReadTimeout?.invoke(HANDSHAKE_TIMEOUT_MS)
            SecureChannel.server(
                // Every byte heard counts, not only whole messages: a long one over a slow Bluetooth link is not silence.
                guard?.hearing(conn.input) ?: conn.input, conn.output,
                secretFor = { PairedUnits.secretFor(context, it) },
                onClose = { guard?.stop(); conn.close() }
            )
        } catch (e: UnknownPairingException) {
            note("${conn.label}: car's code not paired here")
            guard?.stop()
            conn.close()
            return
        } catch (e: Exception) {
            Log.i(TAG, "handshake failed", e)
            note("${conn.label}: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
            guard?.stop()
            conn.close()
            return
        } finally {
            deadline.stop()
            handshakes.release()
        }
        conn.setReadTimeout?.invoke(IDLE_TIMEOUT_MS)
        guard?.timeoutMs = IDLE_TIMEOUT_MS.toLong()
        val unitName = PairedUnits.nameOf(context, link.pairingId) ?: "?"
        // Published under the lock, so a stop() during the handshake is never missed.
        val replaced: LinkSession?
        synchronized(this) {
            if (!running) {
                link.close()
                return
            }
            replaced = session
            session = link
            _state.value = LinkState.Connected(unitName)
            note("${conn.label}: linked")
        }
        replaced?.close()

        send(Hello(deviceName(context), appVersion(context), lastLink = lastEnd))
        // A listener Android let go of meanwhile is asked back; its sync follows once it is (onListenerConnected).
        PhoneNotificationListener.rebind(context)
        // On the main thread, where the listener hears each notification: read from here, one posted
        // meanwhile lost its place among those the car was told of, or went out ahead of this sync.
        main.post { send(PhoneNotificationListener.syncMessage()) }
        send(PhoneCalls.snapshot())
        send(ObdRelay.offer(context))
        send(abilities(context))
        PhoneLists.linked()
        PhoneMedia.linked(context)
        PhoneBatteryWatch.current(context)?.let(::send)
        val linkedAt = System.currentTimeMillis()
        var ended = "replaced or closed here"
        // What got through from the car: bytes without whole messages is a link losing some on the way (#118).
        var heard = 0
        val bytesAtLink = guard?.bytesHeard
        try {
            while (true) {
                val received = link.receive()
                guard?.kick()
                heard++
                val message = received ?: continue
                // One message that can't be handled is skipped, rather than ending the app.
                try {
                    handle(context, link, message)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "message not handled: ${message::class.simpleName}", e)
                }
            }
        } catch (e: IOException) {
            // Link gone: the head unit left the hotspot, stopped, or went quiet.
            ended = "${e.javaClass.simpleName} ${e.message.orEmpty()}".trim()
        } finally {
            guard?.stop()
            link.close()
            synchronized(this) {
                if (session === link) {
                    // Shown under the status: why the car went, for a link that keeps dropping (issue #118).
                    val bytes = if (guard != null && bytesAtLink != null) ", ${guard.bytesHeard - bytesAtLink} bytes" else ""
                    lastEnd = "${conn.label}: link ended after ${(System.currentTimeMillis() - linkedAt) / 1000} s: $ended, heard $heard messages$bytes"
                    note(lastEnd.orEmpty())
                    session = null
                    if (running) _state.value = LinkState.Waiting
                    // No head unit to relay to: the OBD adapter is let go for the next start.
                    ObdRelay.close()
                }
            }
        }
    }

    private fun handle(context: Context, link: LinkSession, message: LinkMessage) {
        // A removed pairing ends the link it is using.
        if (PairedUnits.units.value.none { it.id == link.pairingId }) {
            link.close()
            return
        }
        when (message) {
            Ping -> send(Pong)
            is Reply -> onMain(message.key, ActionResult.Action.REPLY) { it.reply(message.key, message.text) }
            is MarkRead -> onMain(message.key, ActionResult.Action.MARK_READ) { it.markRead(message.key) }
            is Dismiss -> onMain(message.key, ActionResult.Action.DISMISS) { it.dismiss(message.key) }
            is CallCommand -> main.post {
                if (message.action == CallCommand.Action.DIAL) {
                    // The call itself then reaches the car as any other, through the phone's call state.
                    val number = message.number.orEmpty()
                    send(DialResult(number, PhoneCalls.dial(context, number)))
                } else if (!PhoneCalls.command(context, message.action)) {
                    // Refused (no permission, no call): tell the head unit what the call really is.
                    send(PhoneCalls.snapshot())
                }
            }
            is CarLocation -> CarSpot.update(context, message)
            is ParkingTimer -> ParkingReminder.update(context, message)
            is CarLog -> send(CarLogAck(message.id, CarLogStore.receive(context, message)))
            is CarLookAck -> CarLookSender.acked(message)
            is com.openauto.dash.link.OwnCarBack -> OwnCarPicture.receive(context, message.png)
            is com.openauto.dash.link.MapboxToken -> MapboxTokenStore.receive(context, message.token)
            is DriveSync -> DriveJournal.sync(context, message.drives)
            is DriveReport -> DriveJournal.update(context, message.drive)
            is TypeResult -> CarKeyboard.answered(message)
            is TypingAccess -> {
                CarKeyboard.accessChanged(message)
                CarTouchpad.accessChanged(message)
            }
            is PointerAccess -> CarTouchpad.answered(message)
            is RescueResult -> CarRescue.answered(message)
            is PhotoAnswer -> if (message.kind == com.openauto.dash.link.PhotoQuestion.BUILDINGS) StreetLooks.answered(message) else PhotoQuestions.answered(message)
            ObdOpen -> ObdRelay.open(context)
            ObdClose -> ObdRelay.close()
            is ObdTx -> ObdRelay.write(message.data)
            is FuelSync -> FuelJournal.sync(context, message.fills)
            is FuelReport -> FuelJournal.update(context, message.fill)
            is CarNotices -> main.post { CarNewsStore.update(context, message) }
            is SendText -> main.post { send(TextSent(message.id, TextSender.send(context, message.number, message.text))) }
            // The car's own speed and indicators, for the road recorder's picture and notes; and its word to keep a clip.
            is CarTelemetry -> RoadTelemetry.update(message)
            is KeepClip -> RoadRecorder.active?.keep(message.reason)
            is PhoneMediaKey -> PhoneMedia.key(message.key)
            // A car paired by typing its code came without a name: its own, once it says it.
            is Hello -> PairedUnits.nameTyped(context, link.pairingId, message.deviceName)
            else -> Unit
        }
    }

    /** Notification actions run on the main thread, where the listener lives. */
    private fun onMain(key: String, action: ActionResult.Action, run: (PhoneNotificationListener) -> Boolean) {
        main.post {
            val ok = PhoneNotificationListener.instance?.let { runCatching { run(it) }.getOrDefault(false) } ?: false
            send(ActionResult(key, action, ok))
        }
    }

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

    private fun deviceName(context: Context): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: Build.MODEL
}
