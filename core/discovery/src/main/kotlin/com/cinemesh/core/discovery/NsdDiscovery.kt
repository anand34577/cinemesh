package com.cinemesh.core.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Registers this phone and browses for the others over DNS-SD.
 *
 * `NsdManager` is treated as unreliable on purpose (`docs/07` section 5): a resolve can hang, a
 * browse can stop delivering callbacks after the screen goes off, and a loss callback is never
 * guaranteed — several stacks simply never deliver one for a phone that lost power. So this class
 * does three things and delegates every decision: it registers, it browses, and it reports raw
 * results. Presence is [PresenceTracker]'s job, and "is it really there" is the probe's.
 *
 * The multicast lock is held exactly while a browse or a registration is live. Holding it for the
 * life of the process wakes the radio for every packet on the link, which is a battery bug rather
 * than a reliability fix.
 */
class NsdDiscovery(
    context: Context,
    private val selfTxt: () -> DiscoveryTxt,
    private val listener: Listener,
) {

    /** Everything the caller needs to know, as raw observations it can judge itself. */
    interface Listener {

        fun onRegistered()

        /** A service appeared or was re-resolved. The address is the best one this phone has. */
        fun onCandidate(candidate: DiscoveryCandidate)

        /**
         * A service vanished. Deliberately advisory: presence comes from probes and heartbeats,
         * because this callback is missing on several stacks when a phone loses power.
         */
        fun onServiceLost(deviceId: DeviceId)

        fun onBrowseFailed(detail: String)

        fun onRegistrationFailed(detail: String)
    }

    private val applicationContext = context.applicationContext
    private val nsd = applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val running = AtomicBoolean(false)

    /** Names in flight, so one result cannot start four resolves. */
    private val resolving = HashSet<String>()

    /** Service name to the id in its TXT record, so a loss can be attributed to a device. */
    private val nameToDevice = HashMap<String, DeviceId>()

    val isBrowsing: Boolean get() = running.get()

    /**
     * Registers the instance and starts browsing. Safe to call again after a network change: the
     * previous registration is torn down first, because a registration bound to a vanished network
     * object stays silently dead.
     */
    fun start() {
        if (!running.compareAndSet(false, true)) return
        acquireMulticastLock()
        register()
        browse()
    }

    /** Registers only: a phone that hosts a group must be findable without browsing. */
    fun registerOnly() {
        acquireMulticastLock()
        register()
    }

    /**
     * Browses only: a phone that wants to join has to see the phone that is hosting.
     *
     * Until this existed, discovery ran only on a host, so a joiner had nothing to find and
     * join-by-code always fell back to "type its address". Measured between a tablet and a phone on
     * the same Wi-Fi: the host advertised, the joiner listed nobody.
     */
    fun browseOnly() {
        if (!running.compareAndSet(false, true)) return
        acquireMulticastLock()
        browse()
    }

    fun stop() {
        running.set(false)
        stopBrowsing()
        unregister()
        releaseMulticastLock()
        nameToDevice.clear()
        resolving.clear()
    }

    private fun register() {
        unregister()
        val txt = selfTxt()
        val info = NsdServiceInfo().apply {
            serviceName = DiscoveryTxt.instanceName(txt.deviceId)
            serviceType = Cinemesh.NSD_SERVICE_TYPE
            port = Cinemesh.CONTROL_PORT
            txt.encode().forEach { (key, value) -> setAttribute(key, value) }
        }
        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(registered: NsdServiceInfo) {
                // DNS-SD may rename the instance on a collision; the TXT id is the authoritative id
                // (docs/03 section 1.1), so nothing here depends on the name we asked for.
                listener.onRegistered()
            }

            override fun onRegistrationFailed(failed: NsdServiceInfo, errorCode: Int) {
                if (running.get()) listener.onRegistrationFailed("registration failed with $errorCode")
            }

            override fun onServiceUnregistered(unregistered: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registration = registrationListener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener) }
            .onFailure { listener.onRegistrationFailed(it::class.java.simpleName) }
    }

    private fun browse() {
        stopBrowsing()
        val discoveryListener = object : NsdManager.DiscoveryListener {

            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!running.get()) return
                if (!serviceInfo.serviceType.startsWith(Cinemesh.NSD_SERVICE_TYPE)) return
                resolve(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val deviceId = nameToDevice.remove(serviceInfo.serviceName) ?: return
                listener.onServiceLost(deviceId)
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (running.get()) listener.onBrowseFailed("browse start failed with $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discovery = discoveryListener
        runCatching { nsd.discoverServices(Cinemesh.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener) }
            .onFailure { listener.onBrowseFailed(it::class.java.simpleName) }
    }

    /**
     * Resolves one service into addresses and TXT attributes.
     *
     * Resolves are serialised by a guard set rather than by a queue: `resolveService` fails with
     * a busy code if two run at once on some builds, and a dropped result is cheaper than a stall.
     */
    private fun resolve(serviceInfo: NsdServiceInfo) {
        val name = serviceInfo.serviceName ?: return
        synchronized(resolving) {
            if (!resolving.add(name)) return
        }
        @Suppress("DEPRECATION")
        runCatching {
            nsd.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                        synchronized(resolving) { resolving.remove(name) }
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        synchronized(resolving) { resolving.remove(name) }
                        publish(resolved)
                    }
                },
            )
        }.onFailure { synchronized(resolving) { resolving.remove(name) } }
    }

    private fun publish(resolved: NsdServiceInfo) {
        val attributes = HashMap<String, String>()
        resolved.attributes?.forEach { (key, value) ->
            runCatching { attributes[key] = String(value, Charsets.US_ASCII) }
        }
        val txt = DiscoveryTxt.decode(attributes) ?: return
        nameToDevice[resolved.serviceName] = txt.deviceId
        val host = resolved.host ?: return
        val address = ManualAddress.format(host.hostAddress ?: return, resolved.port)
        listener.onCandidate(
            DiscoveryCandidate(
                txt = txt,
                address = address,
                port = resolved.port,
                isOurInstance = resolved.serviceName == DiscoveryTxt.instanceName(txt.deviceId) &&
                    txt.deviceId == selfTxt().deviceId,
            ),
        )
    }

    private fun stopBrowsing() {
        val current = discovery ?: return
        discovery = null
        runCatching { nsd.stopServiceDiscovery(current) }
    }

    private fun unregister() {
        val current = registration ?: return
        registration = null
        runCatching { nsd.unregisterService(current) }
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        val lock = multicastLock ?: wifi.createMulticastLock(MULTICAST_TAG).apply {
            setReferenceCounted(true)
            multicastLock = this
        }
        runCatching { lock.acquire() }
    }

    private fun releaseMulticastLock() {
        val lock = multicastLock ?: return
        runCatching { if (lock.isHeld) lock.release() }
        multicastLock = null
    }

    private companion object {
        const val MULTICAST_TAG = "cinemesh-discovery"
    }
}
