/*
 * EUC SoH Kotlin - State of Health analysis for Electric Unicycles
 * Copyright (C) 2026  Gauthier LE BARTZ LYAN
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.eucsoh.contract

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * The canonical form the signature is taken over.
 *
 * Rules, in order:
 * 1. Start from the manifest **document as it is written**, not from a re-encoded
 *    model. Fields a reader does not recognise are therefore covered by the signature
 *    like any other field, which is what makes the format extensible: a newer writer
 *    adds a field, older readers still verify it because they never dropped it.
 *    (The previous implementation rebuilt the payload from a fixed field list, so any
 *    new field was silently unsigned.)
 * 2. Fill back the fields the schema declares with a default but the document leaves
 *    out. kotlinx does not serialise a property that equals its default, so archives
 *    written to date carry neither `app` nor `version` while their signature covers
 *    both — a reader that hashed the bare document would reject every one of them.
 * 3. Drop the top-level `hmac` key — a document cannot sign itself.
 * 4. Sort the keys of every object alphabetically, at every depth.
 * 5. Keep array order. **Order inside `files` is significant**, which is why writers
 *    sort entries by name up front ([ArchiveManifest.withEntriesSortedByName]) instead
 *    of relying on enumeration order.
 * 6. Encode compactly: no whitespace, UTF-8, non-ASCII characters written raw.
 *
 * For a v1 document these rules reproduce, byte for byte, the payload the Android app
 * produced with `javax.crypto` — pinned by the golden vectors in `ArchiveSignatureTest`.
 */
internal object CanonicalJson {

    /** The only key excluded from the signed payload. */
    const val HMAC_FIELD = "hmac"

    /**
     * Declared v1 fields that may legitimately be absent from a document, with the value
     * they take when they are. Kept in step with the defaults on [ArchiveManifest].
     */
    private val V1_DEFAULTS: Map<String, JsonElement> = mapOf(
        "app" to JsonPrimitive(ArchiveManifest.APP_EUC_SOH),
        "version" to JsonPrimitive(ArchiveManifest.VERSION)
    )

    fun canonicalizeManifest(document: JsonObject): String {
        val filled = withSchemaDefaults(document)
        val payload = buildJsonObject {
            filled.entries
                .filter { it.key != HMAC_FIELD }
                .sortedBy { it.key }
                .forEach { (key, value) -> put(key, canonicalizeValue(value)) }
        }
        return Json.encodeToString(JsonObject.serializer(), payload)
    }

    /**
     * The document as written, plus the declared fields it left out.
     *
     * Used for both hashing and decoding: a reader that dropped `app` before hashing
     * would reject every archive written to date, and one that dropped it before
     * decoding would fail on a required field.
     */
    fun withSchemaDefaults(document: JsonObject): JsonObject = buildJsonObject {
        document.forEach { (key, value) -> put(key, value) }
        V1_DEFAULTS.forEach { (key, value) -> if (key !in document) put(key, value) }
    }

    private fun canonicalizeValue(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> sortKeys(element)
        is JsonArray -> buildJsonArray { element.forEach { add(canonicalizeValue(it)) } }
        else -> element
    }

    private fun sortKeys(obj: JsonObject): JsonObject = buildJsonObject {
        obj.entries.sortedBy { it.key }.forEach { (key, value) -> put(key, canonicalizeValue(value)) }
    }
}
