package com.replaybox.core.health

import com.replaybox.core.model.LiveChannelId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.time.Instant

/**
 * Reads `healthcheck.json` (SPEC §Health-check). An unreadable file, a file
 * without `generatedAt` or `providers`, or one generated more than 48 h before
 * [now] yields an empty map: CI state unknown for every Provider, never a
 * stale OK. Entries without a `provider` name or an `ok` flag are skipped.
 *
 * [parseLive] reads the Direct's results under the same rules, from an array of
 * their own that 1.1.2 ignores.
 */
object CiHealthParser {

    const val MAX_AGE_MS = 48 * 3_600_000L

    fun parse(json: String?, now: Long): Map<String, CiHealth> {
        val result = LinkedHashMap<String, CiHealth>()
        for (entry in entries(json, "providers", now)) {
            val name = string(entry["provider"]) ?: continue
            result[name] = health(entry) ?: continue
        }
        return result
    }

    /** One result per Chaîne in Direct; entries without `channel`, `group` or `ok` are skipped. */
    fun parseLive(json: String?, now: Long): List<CiLiveHealth> = entries(json, "live", now).mapNotNull { entry ->
        val channel = string(entry["channel"]) ?: return@mapNotNull null
        val group = string(entry["group"]) ?: return@mapNotNull null
        health(entry)?.let { CiLiveHealth(LiveChannelId(channel), group, it) }
    }

    /** The objects of [array]; none when the file is unreadable or too old. */
    private fun entries(json: String?, array: String, now: Long): List<JsonObject> {
        val root = json?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
            ?: return emptyList()
        val generatedAt = instant(root["generatedAt"]) ?: return emptyList()
        if (now - generatedAt > MAX_AGE_MS) return emptyList()
        return (root[array] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    }

    private fun health(entry: JsonObject): CiHealth? {
        val ok = (entry["ok"] as? JsonPrimitive)?.booleanOrNull ?: return null
        return CiHealth(
            state = if (ok) HealthState.OK else HealthState.KO,
            step = string(entry["step"]),
            error = string(entry["error"]),
            checkedAt = instant(entry["checkedAt"]),
        )
    }

    private fun string(element: Any?): String? =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun instant(element: Any?): Long? =
        string(element)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
}
