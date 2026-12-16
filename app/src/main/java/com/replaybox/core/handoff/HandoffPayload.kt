package com.replaybox.core.handoff

import com.replaybox.core.sync.SyncCodec
import com.replaybox.core.sync.SyncDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The two packages of the app: the one that holds the data today and the one it moves to. */
object HandoffPackages {
    const val OLD = "com.replaybox"
    const val NEW = "io.github.ouro84.replaybox"

    /** Authority of OLD's provider (its manifest overlay `src/handoffExport`). */
    const val AUTHORITY = "com.replaybox.handoff"

    /** The one file the provider serves. */
    const val PATH = "payload"
}

/**
 * What com.replaybox hands to the new package (SPEC « Transfert local »): the household as the Sync
 * document ([sync], tombstones included), the device settings the Sync leaves out ([device]) and
 * the Providers' credentials ([credentials]). It moves through a pipe between the two processes,
 * never through a file nor a log: every `toString` here hides the content.
 */
@Serializable
data class HandoffPayload(
    /** [HandoffCodec.FORMAT] when written by this version; a greater one is refused. */
    val format: Int = HandoffCodec.FORMAT,
    /** [SyncCodec.encode] of OLD's snapshot: its own format, checked on decode. */
    val sync: String,
    val device: HandoffDevice = HandoffDevice(),
    val credentials: List<HandoffCredential> = emptyList(),
) {
    override fun toString(): String =
        "HandoffPayload(format=$format, sync=${sync.length} chars, device=$device, credentials=${credentials.map { it.providerId }})"
}

/**
 * Device-wide settings outside the Sync document: the Profile this device shows (`profiles` prefs),
 * the max quality (`playback` prefs, `max_height`; null = automatic) and the M6+ device id
 * (`replaybox_m6_device` prefs), so M6+ keeps seeing the same device. Null: not set on OLD.
 */
@Serializable
data class HandoffDevice(
    val currentProfileId: String? = null,
    val maxHeight: Int? = null,
    val m6DeviceId: String? = null,
) {
    override fun toString(): String =
        "HandoffDevice(currentProfileId=${currentProfileId != null}, maxHeight=$maxHeight, m6DeviceId=${m6DeviceId != null})"
}

/** A Provider account ([providerId] as in its CredentialStore file name). */
@Serializable
data class HandoffCredential(
    val providerId: String,
    val email: String,
    val password: String,
) {
    override fun toString(): String = "HandoffCredential($providerId)"
}

/** Reads and writes the handoff payload. */
object HandoffCodec {

    /** Format this version reads and writes. A breaking change bumps it. */
    const val FORMAT = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    sealed interface Decoded {
        /** [household] is [HandoffPayload.sync] decoded. */
        class Ok(val payload: HandoffPayload, val household: SyncDocument) : Decoded {
            override fun toString(): String = "Ok($payload)"
        }

        /** Written by a newer Replaybox (the payload or its Sync document): nothing is read from it. */
        data class TooNew(val format: Int) : Decoded

        /** Not a handoff payload. [reason] never quotes the content. */
        data class Unreadable(val reason: String) : Decoded
    }

    fun encode(payload: HandoffPayload): String = json.encodeToString(HandoffPayload.serializer(), payload)

    fun decode(text: String): Decoded {
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (error: SerializationException) {
            return Decoded.Unreadable("not JSON")
        } ?: return Decoded.Unreadable("not a JSON object")
        val format = runCatching { root["format"]?.jsonPrimitive?.intOrNull }.getOrNull()
            ?: return Decoded.Unreadable("no format")
        if (format > FORMAT) return Decoded.TooNew(format)
        if (format < 1) return Decoded.Unreadable("format $format")
        val payload = try {
            json.decodeFromJsonElement(HandoffPayload.serializer(), root)
        } catch (error: SerializationException) {
            // The serializer's message may quote values: never passed on.
            return Decoded.Unreadable("bad shape")
        } catch (error: IllegalArgumentException) {
            return Decoded.Unreadable("bad shape")
        }
        return when (val household = SyncCodec.decode(payload.sync)) {
            is SyncCodec.Decoded.Ok -> Decoded.Ok(payload, household.document)
            is SyncCodec.Decoded.TooNew -> Decoded.TooNew(household.format)
            is SyncCodec.Decoded.Unreadable -> Decoded.Unreadable("household: bad shape")
        }
    }
}
