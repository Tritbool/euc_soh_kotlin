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
import kotlinx.serialization.json.jsonObject

/**
 * Reads and writes the signed manifest, and answers the only question that matters
 * about it: *is this the document that was signed?*
 *
 * Two paths must agree exactly, or signing and verifying disagree:
 * - **write**: model → JSON → canonical payload → HMAC → store the tag in the model →
 *   write the model.
 * - **read**: JSON as written → canonical payload → recompute → compare.
 *
 * They are kept in agreement by deriving both from the same JSON tree, and by
 * [CanonicalJson] materialising the fields that kotlinx elides when they equal their
 * default. That last point is not theoretical: archives written to date carry neither
 * `app` nor `version` in the document, while their signature covers both.
 */
object ArchiveManifestCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        // Every field explicit, including `version`. A document that leaves its own
        // schema version out cannot be interpreted once a version 2 exists.
        encodeDefaults = true
    }

    private val KNOWN_FIELDS = setOf("app", "version", "appVersionCode", "wheelMac", "files", "hmac")

    /** The document to write into the container, including the [ArchiveManifest.hmac] field. */
    fun toJson(manifest: ArchiveManifest): String =
        json.encodeToString(ArchiveManifest.serializer(), manifest)

    /**
     * Parses a manifest document.
     *
     * Unknown fields are tolerated (a newer writer is not a corruption) and reported in
     * [ManifestParseResult.Parsed.unknownFields]; they stay inside
     * [ManifestParseResult.Parsed.canonicalPayload], so they remain signed.
     */
    fun parse(rawJson: String): ManifestParseResult {
        val document = try {
            json.parseToJsonElement(rawJson).jsonObject
        } catch (e: Exception) {
            return ManifestParseResult.Malformed(e.message ?: "not a JSON object")
        }
        val manifest = try {
            json.decodeFromJsonElement(
                ArchiveManifest.serializer(),
                CanonicalJson.withSchemaDefaults(document)
            )
        } catch (e: Exception) {
            return ManifestParseResult.Malformed(e.message ?: "required fields missing")
        }
        return ManifestParseResult.Parsed(
            manifest = manifest,
            canonicalPayload = CanonicalJson.canonicalizeManifest(document),
            unknownFields = document.keys.filter { it !in KNOWN_FIELDS }.sorted()
        )
    }

    /**
     * The exact bytes the signature is taken over, for a manifest about to be written.
     *
     * Entries are signed in list order; call
     * [ArchiveManifest.withEntriesSortedByName] first if the source enumeration is not
     * already deterministic.
     */
    fun canonicalPayload(manifest: ArchiveManifest): String {
        val document = json.encodeToJsonElement(ArchiveManifest.serializer(), manifest).jsonObject
        return CanonicalJson.canonicalizeManifest(document)
    }

    /** Returns a copy carrying its [ArchiveManifest.hmac]. Write *this* document. */
    fun sign(manifest: ArchiveManifest, secret: String): ArchiveManifest =
        manifest.copy(hmac = ArchiveSignature.sign(canonicalPayload(manifest), secret))

    /** Verifies a document read as a string. */
    fun verify(rawJson: String, secret: String): IntegrityResult =
        when (val parsed = parse(rawJson)) {
            is ManifestParseResult.Malformed -> IntegrityResult.ManifestUnparsable(parsed.cause)
            is ManifestParseResult.Parsed -> verify(parsed, secret)
        }

    /** Verifies an already-parsed document, reusing its canonical payload. */
    fun verify(parsed: ManifestParseResult.Parsed, secret: String): IntegrityResult {
        val manifest = parsed.manifest
        if (manifest.version > ArchiveManifest.VERSION) {
            return IntegrityResult.UnsupportedVersion(manifest.version)
        }
        return if (ArchiveSignature.verify(parsed.canonicalPayload, secret, manifest.hmac)) {
            IntegrityResult.Valid
        } else {
            IntegrityResult.SignatureMismatch
        }
    }
}

/** Outcome of reading a manifest document. */
sealed class ManifestParseResult {
    /**
     * @param canonicalPayload the payload the signature covers, kept so verification does
     *   not rebuild it from the model and lose unknown fields on the way.
     */
    data class Parsed(
        val manifest: ArchiveManifest,
        val canonicalPayload: String,
        val unknownFields: List<String>
    ) : ManifestParseResult()

    data class Malformed(val cause: String) : ManifestParseResult()
}
