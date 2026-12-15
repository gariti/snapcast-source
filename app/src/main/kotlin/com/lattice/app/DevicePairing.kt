package com.lattice.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The phone's per-desk device key for a device-paired desk (a `v=2` pair link;
 * [DeviceProto]). EC P-256 in AndroidKeyStore, never exportable, and — unlike
 * [DesktopAuthKey], which it never shares — with NO user-authentication
 * requirement: the link reconnects in the background, nobody is there to touch
 * the sensor. StrongBox when the phone has one, the TEE otherwise.
 *
 * One alias per desk (`lattice-device-<hk>`), so scanning the same desk again
 * reuses its key and the desk still knows this phone.
 */
object DeviceKey {
    private const val TAG = "DeviceKey"
    private const val PROVIDER = "AndroidKeyStore"

    fun aliasFor(hk: String) = "lattice-device-$hk"

    private fun store(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    /** SPKI DER of [alias]'s public half, or null when there is no key. */
    fun publicKeyDer(alias: String): ByteArray? =
        runCatching { store().getCertificate(alias)?.publicKey?.encoded }.getOrNull()

    /** The key for [alias], made now if there is none. Returns its SPKI DER. Blocking (StrongBox is slow). */
    fun ensure(alias: String): ByteArray {
        publicKeyDer(alias)?.let { return it }
        try {
            generate(alias, strongBox = true)
        } catch (e: StrongBoxUnavailableException) {
            Log.i(TAG, "no StrongBox, using the TEE")
            generate(alias, strongBox = false)
        } catch (e: Exception) {
            // Some devices surface the StrongBox refusal as a ProviderException.
            Log.i(TAG, "StrongBox refused (${e.javaClass.simpleName}), using the TEE")
            delete(alias)
            generate(alias, strongBox = false)
        }
        return publicKeyDer(alias) ?: throw IllegalStateException("device key made but no public key")
    }

    private fun generate(alias: String, strongBox: Boolean) {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
        if (strongBox) b.setIsStrongBoxBacked(true)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).run {
            initialize(b.build())
            generateKeyPair()
        }
    }

    /** SHA256withECDSA (DER) over [data] by [alias]'s key. */
    fun sign(alias: String, data: ByteArray): ByteArray {
        val pk = store().getKey(alias, null) as? PrivateKey ?: throw IllegalStateException("no device key $alias")
        return Signature.getInstance("SHA256withECDSA").run { initSign(pk); update(data); sign() }
    }

    fun delete(alias: String) { runCatching { store().deleteEntry(alias) } }
}

/**
 * The stored device pairing of THE desk (the one in [Prefs.KEY_HOST] /
 * [LinkHosts]): its pinned host kid, this phone's device kid and keystore
 * alias, and the one-time code until the first `ready`. No secret is stored
 * here: the only secret is the keystore key. Same prefs file as the PSK, so
 * it is excluded from backup the same way.
 *
 * A desk is paired EITHER by PSK (the old way, untouched) or by device key;
 * whichever pairing is applied clears the other.
 */
object DevicePairing {
    private const val TAG = "DevicePairing"

    data class Desk(val hk: String, val kid: String, val alias: String, val otc: String)

    fun get(context: Context): Desk? {
        val p = Prefs.of(context)
        val hk = p.getString(Prefs.KEY_DEV_HK, "").orEmpty()
        val alias = p.getString(Prefs.KEY_DEV_ALIAS, "").orEmpty()
        if (!DeviceProto.validKid(hk) || alias.isEmpty()) return null
        return Desk(hk, p.getString(Prefs.KEY_DEV_KID, "").orEmpty(), alias, p.getString(Prefs.KEY_DEV_OTC, "").orEmpty())
    }

    /**
     * Pair with [link]'s desk by device key: make (or reuse) the key and store
     * the record with the pending code. Blocking (keystore); throws if the key
     * cannot be made, in which case nothing was stored.
     */
    fun store(context: Context, link: PairLinks.Link): Desk {
        require(link.devicePaired)
        val old = get(context)
        val alias = DeviceKey.aliasFor(link.hk)
        val spki = DeviceKey.ensure(alias)
        val desk = Desk(link.hk, DeviceProto.kidOf(spki), alias, link.otc)
        Prefs.of(context).edit()
            .putString(Prefs.KEY_DEV_HK, desk.hk)
            .putString(Prefs.KEY_DEV_KID, desk.kid)
            .putString(Prefs.KEY_DEV_ALIAS, desk.alias)
            .putString(Prefs.KEY_DEV_OTC, desk.otc)
            .commit()
        // Another desk's key is of no use any more.
        if (old != null && old.alias != alias) DeviceKey.delete(old.alias)
        _refusal.value = null
        Log.i(TAG, "device-paired with hk=${desk.hk} as kid=${desk.kid}")
        return desk
    }

    /** The one-time code is spent (accepted, or refused as used/expired): never send it again. */
    fun dropCode(context: Context) {
        Prefs.of(context).edit().remove(Prefs.KEY_DEV_OTC).commit()
    }

    /** Unpair, or a PSK pairing replaced this one: the record and its key go. */
    fun forget(context: Context) {
        get(context)?.let { DeviceKey.delete(it.alias) }
        Prefs.of(context).edit()
            .remove(Prefs.KEY_DEV_HK).remove(Prefs.KEY_DEV_KID)
            .remove(Prefs.KEY_DEV_ALIAS).remove(Prefs.KEY_DEV_OTC)
            .commit()
        _refusal.value = null
    }

    private val _refusal = MutableStateFlow<String?>(null)
    /** Why the desk last refused this phone (shown on the not-answering card), or null. */
    val refusal: StateFlow<String?> = _refusal.asStateFlow()

    /** The credential the control channel signs with, or null when the desk is not device-paired. */
    fun credential(context: Context): ControlChannelClient.DeviceCredential? {
        val appCtx = context.applicationContext
        val desk = get(appCtx) ?: return null
        return object : ControlChannelClient.DeviceCredential {
            override val hk = desk.hk
            override val kid = desk.kid
            override fun pendingCode(): String? = get(appCtx)?.otc?.takeIf { it.isNotEmpty() && get(appCtx)?.hk == desk.hk }
            override fun publicKey(): ByteArray = DeviceKey.publicKeyDer(desk.alias)
                ?: throw IllegalStateException("device key ${desk.alias} is gone")
            override fun sign(payload: ByteArray): ByteArray = DeviceKey.sign(desk.alias, payload)

            override fun onReady(host: String, usedCode: Boolean) {
                _refusal.value = null
                if (usedCode) {
                    dropCode(appCtx)
                    MainActivity.setPairStatus(appCtx.getString(R.string.paired_with_x, Names.host(host)), com.lattice.app.lx.StatusTone.Ok)
                }
            }

            override fun onRefused(refusal: DeviceProto.Refusal, host: String) {
                val name = Names.host(LinkHosts.primary(appCtx).ifEmpty { host })
                val text = when (refusal) {
                    DeviceProto.Refusal.Code -> {
                        // Wrong, used or expired: it can never work again.
                        dropCode(appCtx)
                        appCtx.getString(R.string.device_code_refused, name)
                    }
                    DeviceProto.Refusal.UnknownDevice ->
                        // A spent code said why already; keep that line.
                        if (_refusal.value == appCtx.getString(R.string.device_code_refused, name)) _refusal.value
                        else appCtx.getString(R.string.device_unknown, name)
                    else -> appCtx.getString(R.string.device_refused, name, refusal.wire.ifEmpty { "?" })
                } ?: return
                _refusal.value = text
                MainActivity.setPairStatus(text, com.lattice.app.lx.StatusTone.Error)
            }
        }
    }
}
