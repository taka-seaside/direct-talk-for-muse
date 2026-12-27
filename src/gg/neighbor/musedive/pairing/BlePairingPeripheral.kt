// Modified 2026-12-19 for Pi Bridge Direct Test.
// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.muse.MuseBleConstants
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.pairing.PairingCheck
import gg.neighbor.musedive.core.pairing.PairingResponder
import gg.neighbor.musedive.core.pairing.PairingNotificationDrain
import gg.neighbor.musedive.link.OkHttpMuseHttp
import gg.neighbor.musedive.core.link.MuseHttp
import gg.neighbor.musedive.museDive
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * This phone as a Muse gadget over Bluetooth, for a Muse app on another device (DESIGN.md 10.2): the SDK's setup
 * service as a GATT server, with all message handling in core's [PairingResponder]. Untested against the real Muse
 * app; its scanner may want a device name Android cannot advertise (DESIGN.md 16, risk 4).
 */
@SuppressLint("MissingPermission")
class BlePairingPeripheral(private val context: Context, sdkToken: String, private val form: AdvForm = AdvForm.MAC, private val replaceExisting: Boolean = false) {
    /** Advertising shapes under test (v0.4). MAC: proven Mac form. OFFICIAL: SDK contract form. UUID_ONLY: official ADV, no name element. */
    enum class AdvForm { MAC, OFFICIAL, UUID_ONLY }
    sealed class State {
        data object Idle : State()
        data object Starting : State()
        data object Advertising : State()
        data object Connected : State()
        data class Completing(val vmName: String) : State()
        data class Paired(val vmName: String) : State()
        data class Failed(val reason: String) : State()
    }

    val state = MutableStateFlow<State>(State.Idle)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val responder = PairingResponder(PairingResponder.newSession(sdkToken.trim(), BuildConfig.VERSION_NAME), sdkToken.trim())
    private val lock = Any()
    private var server: BluetoothGattServer? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var device: BluetoothDevice? = null
    private var mtu = DEFAULT_MTU
    private var subscribed = false
    private var receivedAny = false
    @Volatile private var stopped = false
    private var generation = 0L
    private var verification: Job? = null
    private var confirmedLogged = false
    private fun event(message: String) = context.museDive.status.event(message)
    private val http = MuseHttp { request ->
        val reply = OkHttpMuseHttp().send(request)
        val stage = if (request.method == "GET") "/fetch_vms" else "Refresh"
        event("$stage: HTTP ${reply?.status ?: 0} (pairing check)")
        reply
    }
    private val notifications = PairingNotificationDrain()
    private val prepared = ByteArrayOutputStream()

    private val advertising = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            if (stopped) return
            state.value = State.Advertising
            event("BLE advertising: active form=$form mode=${settingsInEffect.mode} connectable=${settingsInEffect.isConnectable} txPower=${settingsInEffect.txPowerLevel} timeout=${settingsInEffect.timeout}")
        }
        override fun onStartFailure(errorCode: Int) {
            event("BLE advertising: failed $errorCode")
            stop(State.Failed("advertise_$errorCode"))
        }
    }

    fun start() {
        if (stopped) return
        state.value = State.Starting
        val adapter = manager?.adapter
        val advertiser = adapter?.bluetoothLeAdvertiser
        if (adapter == null || !adapter.isEnabled || advertiser == null) {
            state.value = State.Failed("bluetooth_unavailable")
            return
        }
        val gatt = manager.openGattServer(context, callback) ?: return run { state.value = State.Failed("gatt_unavailable") }
        server = gatt
        if (!gatt.addService(setupService())) {
            stop(State.Failed("gatt_service_failed"))
            return
        }
        scope.launch {
            delay(TIMEOUT_MS)
            if (state.value !is State.Paired) stop(State.Failed("timeout"))
        }
    }

    fun stop(final: State = State.Idle) {
        synchronized(lock) {
            if (stopped) return
            stopped = true
            generation++
            device = null
            mtu = DEFAULT_MTU
            subscribed = false
            notifications.clear()
            prepared.reset()
            responder.disconnected()
        }
        runCatching { manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertising) }
        runCatching { server?.close() }
        server = null
        if (state.value !is State.Paired) state.value = final
        scope.cancel()
    }

    private fun setupService(): BluetoothGattService {
        val service = BluetoothGattService(UUID.fromString(MuseBleConstants.SERVICE_UUID), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(
            UUID.fromString(MuseBleConstants.RX_UUID),
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val notify = BluetoothGattCharacteristic(
            UUID.fromString(MuseBleConstants.TX_UUID),
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        notify.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(rx)
        service.addCharacteristic(notify)
        tx = notify
        return service
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (stopped) return
            if (status != BluetoothGatt.GATT_SUCCESS) { stop(State.Failed("gatt_service_$status")); return }
            try {
                val adapter = manager?.adapter ?: return stop(State.Failed("bluetooth_unavailable"))
                val settings = AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setConnectable(true)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setTimeout(0).build()
                // v0.4 form selector. Real-device: v0.1/v0.2 official ADV with an MG- name in
                // scan response, and v0.3 Mac form with MG-test in ADV, were both undiscovered
                // by the Muse app on Jelly2. Untested combinations: exact name MG-mac (MAC form),
                // and the official form with a MuseGadget-<Model>-XXXXXX scan-response name.
                val name = adapter.name.orEmpty()
                event("BLE adv prepare: form=$form multiAdv=${adapter.isMultipleAdvertisementSupported}")
                val uuid = ParcelUuid(UUID.fromString(MuseBleConstants.SERVICE_UUID))
                when (form) {
                    AdvForm.MAC -> {
                        if (!name.startsWith("MG-") || name.toByteArray().size > MAX_NAME_BYTES) {
                            stop(State.Failed("use_short_MG_name")); return
                        }
                        val data = AdvertiseData.Builder().addServiceUuid(uuid).setIncludeDeviceName(true).build()
                        adapter.bluetoothLeAdvertiser?.startAdvertising(settings, data, advertising)
                            ?: stop(State.Failed("bluetooth_unavailable"))
                    }
                    AdvForm.OFFICIAL, AdvForm.UUID_ONLY -> {
                        if (form == AdvForm.OFFICIAL && (!name.startsWith("MuseGadget-") || name.toByteArray().size > 29)) {
                            stop(State.Failed("use_MuseGadget_name")); return
                        }
                        val data = AdvertiseData.Builder().addServiceUuid(uuid)
                            .addManufacturerData(0xFFFF, byteArrayOf(0x02)).build()
                        if (form == AdvForm.OFFICIAL) {
                            val rsp = AdvertiseData.Builder().setIncludeDeviceName(true).build()
                            adapter.bluetoothLeAdvertiser?.startAdvertising(settings, data, rsp, advertising)
                                ?: stop(State.Failed("bluetooth_unavailable"))
                        } else {
                            adapter.bluetoothLeAdvertiser?.startAdvertising(settings, data, advertising)
                                ?: stop(State.Failed("bluetooth_unavailable"))
                        }
                    }
                }
            } catch (e: RuntimeException) { stop(State.Failed("bluetooth_permission_or_stack")) }
        }

        override fun onConnectionStateChange(dev: BluetoothDevice, status: Int, newState: Int) {
            if (stopped) return
            event("GATT: state=$newState status=$status type=${dev.type} bond=${dev.bondState}")
            synchronized(lock) {
                if (newState == BluetoothGatt.STATE_CONNECTED) {
                    if (state.value is State.Completing) { server?.cancelConnection(dev); return }
                    if (device != null && device != dev && receivedAny) { server?.cancelConnection(dev); return }
                    generation++
                    mtu = DEFAULT_MTU
                    prepared.reset()
                    notifications.clear()
                    subscribed = false
                    receivedAny = false
                    device = dev
                    if (state.value is State.Advertising) state.value = State.Connected
                } else if (newState == BluetoothGatt.STATE_DISCONNECTED && device == dev) {
                    if (state.value is State.Completing) { stop(State.Failed("auth_ok_disconnected")); return }
                    generation++
                    verification?.cancel()
                    device = null
                    mtu = DEFAULT_MTU
                    subscribed = false
                    prepared.reset()
                    notifications.clear()
                    responder.disconnected()
                    if (state.value is State.Connected) state.value = State.Advertising
                }
            }
        }

        override fun onMtuChanged(dev: BluetoothDevice, newMtu: Int) {
            synchronized(lock) { if (stopped || device != dev) return; mtu = newMtu.coerceIn(DEFAULT_MTU, MAX_MTU) }
            event("GATT MTU: ${newMtu.coerceIn(DEFAULT_MTU, MAX_MTU)}")
        }

        override fun onCharacteristicWriteRequest(
            dev: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (stopped || device != dev) return
            val bytes = value ?: ByteArray(0)
            val result = synchronized(lock) {
                when {
                    characteristic.uuid.toString() != MuseBleConstants.RX_UUID -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    preparedWrite && offset != prepared.size() -> BluetoothGatt.GATT_INVALID_OFFSET
                    !preparedWrite && offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                    preparedWrite && prepared.size() + bytes.size > 65536 -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                    else -> { if (preparedWrite) prepared.write(bytes); BluetoothGatt.GATT_SUCCESS }
                }
            }
            event("GATT write: bytes=${bytes.size} prepared=$preparedWrite status=$result")
            if (responseNeeded) server?.sendResponse(dev, requestId, result, offset, if (preparedWrite) bytes else null)
            if (!preparedWrite && result == BluetoothGatt.GATT_SUCCESS) receive(bytes)
        }

        override fun onExecuteWrite(dev: BluetoothDevice, requestId: Int, execute: Boolean) {
            if (stopped || device != dev) return
            val whole = synchronized(lock) { prepared.toByteArray().also { prepared.reset() } }
            server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (execute && whole.isNotEmpty()) receive(whole)
        }

        override fun onDescriptorWriteRequest(
            dev: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (stopped || device != dev) return
            val valid = descriptor.uuid == CCCD && offset == 0 && !preparedWrite &&
                (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) || value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE))
            if (valid) synchronized(lock) { subscribed = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
            if (responseNeeded) server?.sendResponse(dev, requestId,
                if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, value)
            if (valid) pump()
        }

        override fun onDescriptorReadRequest(dev: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            if (stopped || device != dev) return
            val value = if (subscribed) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            server?.sendResponse(dev, requestId, if (offset == 0) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_INVALID_OFFSET, offset, if (offset == 0) value else null)
        }

        override fun onCharacteristicReadRequest(dev: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            if (stopped || device != dev) return
            server?.sendResponse(dev, requestId, if (offset == 0) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_INVALID_OFFSET, offset, ByteArray(0))
        }

        override fun onNotificationSent(dev: BluetoothDevice, status: Int) {
            if (stopped || device != dev) return
            if (status != BluetoothGatt.GATT_SUCCESS) { stop(State.Failed("gatt_notify_$status")); return }
            synchronized(lock) {
                notifications.sent()
                notifications.decision(SystemClock.elapsedRealtime())
            }
            pump()
        }
    }

    private fun receive(write: ByteArray) {
        synchronized(lock) { receivedAny = true }
        val step = synchronized(lock) {
            if (stopped || state.value is State.Completing) return
            responder.receive(write)
        }
        if (responder.session.isConfirmed && !confirmedLogged) {
            confirmedLogged = true
            event("BLE Provision: pairing_confirmed (await provision)")
        }
        send(step.outgoing)
        step.provisioned?.let { record ->
            val attempt = synchronized(lock) { generation }
            verification = scope.launch {
                val checked = try {
                    PairingCheck.verify(record, BuildConfig.VERSION_NAME, PairingCheck.retryReads(http))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { stop(State.Failed("verification_failed")); return@launch }
                synchronized(lock) {
                    if (stopped || attempt != generation) return@launch
                    if (checked is PairingCheck.Result.Ok) {
                        // Explicit re-pairing replaces only after validation and while this generation still owns the lock.
                        val saved = runCatching {
                            context.museDive.pairing.savePairing(checked.record, checked.rotated != null, replaceExisting)
                        }.getOrDefault(false)
                        if (saved) {
                            state.value = State.Completing(checked.vmName)
                            notifications.saved(SystemClock.elapsedRealtime())
                            if (checked.rotated != null) event("Refresh: PASS (Keystore updated)")
                            event("BLE Provision: PASS (validated, Keystore saved, auth_ok queued)")
                            context.museDive.status.identity.value = "ペアリング情報: 保存済み / VM確認済み"
                        }
                        send(if (saved) responder.verified(true) else responder.storageFailed())
                    } else send(responder.verified(false))
                }
                if (state.value is State.Completing) {
                    while (true) {
                        val finished = synchronized(lock) {
                            if (stopped || attempt != generation) return@launch
                            when (notifications.decision(SystemClock.elapsedRealtime())) {
                                PairingNotificationDrain.Decision.COMPLETE -> {
                                    val saved = state.value as? State.Completing ?: return@launch
                                    state.value = State.Paired(saved.vmName)
                                    true
                                }
                                PairingNotificationDrain.Decision.TIMEOUT -> {
                                    stop(State.Failed("auth_ok_notify_timeout")); true
                                }
                                else -> false
                            }
                        }
                        if (finished) { stop(); return@launch }
                        delay(50)
                    }
                } else {
                    delay(LINGER_MS)
                    stop(State.Failed("verification_or_storage_failed"))
                }
            }
        }
    }

    private fun send(messages: List<PairingResponder.Outgoing>) {
        synchronized(lock) { messages.forEach { notifications.enqueue(it.packets(mtu)) } }
        pump()
    }

    /** One notification at a time; the next goes out from onNotificationSent. */
    private fun pump() {
        val (dev, packet, characteristic) = synchronized(lock) {
            if (stopped || !subscribed) return
            val d = device ?: return
            val c = tx ?: return
            val p = notifications.next() ?: return
            Triple(d, p, c)
        }
        val gatt = server ?: return
        val queued = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.notifyCharacteristicChanged(dev, characteristic, false, packet) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = packet
            @Suppress("DEPRECATION")
            gatt.notifyCharacteristicChanged(dev, characteristic, false)
        }
        // A refused notification never reports back; the Muse app retries the exchange after a disconnect.
        if (!queued) stop(State.Failed("notification_failed"))
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val DEFAULT_MTU = 23
        /** The Mac script's cap; larger MTUs gain nothing for these short messages. */
        const val MAX_MTU = 185
        /** A legacy scan response holds 31 bytes; the name field takes 2 of them. */
        const val MAX_NAME_BYTES = 8
        const val TIMEOUT_MS = 10 * 60 * 1000L
        /** Lets the last notification reach the Muse app before the server closes. */
        const val LINGER_MS = 3_000L
    }
}
