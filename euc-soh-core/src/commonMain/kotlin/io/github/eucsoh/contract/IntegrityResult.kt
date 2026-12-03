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

/**
 * What went wrong, precisely.
 *
 * The Android app used one error string, `file_corrupted`, for a missing file, a hash
 * mismatch, an unreadable manifest and every thrown exception — a user who was told
 * "corrupted" had no way to know whether to re-export or re-select the file. Each case
 * is its own case here, and [reasonCode] maps them back onto the coarse codes the UI
 * already speaks, so no message regresses while the logs get honest.
 */
sealed class IntegrityResult {

    /** Manifest parsed, signature matched, every declared entry present with the right digest. */
    data object Valid : IntegrityResult()

    /** No manifest entry in the container, or it could not be read at all. */
    data object ManifestMissing : IntegrityResult()

    /** Manifest present but not a readable manifest. */
    data class ManifestUnparsable(val cause: String) : IntegrityResult()

    /** Written by a newer schema than this build understands. */
    data class UnsupportedVersion(val version: Int) : IntegrityResult()

    /** Signature does not match — the archive was edited, or written with another key. */
    data object SignatureMismatch : IntegrityResult()

    /** Declared in the manifest, absent from the container. */
    data class MissingEntry(val name: String) : IntegrityResult()

    /** Present, but its content is not what was signed. */
    data class DigestMismatch(val name: String, val expected: String, val actual: String) : IntegrityResult()

    /** Present in the container, not declared by the manifest. */
    data class UnexpectedEntry(val name: String) : IntegrityResult()

    /** Two container entries share one name, so only one of them can be the signed one. */
    data class DuplicateEntry(val name: String) : IntegrityResult()

    /** Present, but its name would escape the destination when written out. */
    data class UnsafeEntry(val name: String) : IntegrityResult()

    /**
     * Stable machine-readable code, safe to show or log and stable across releases.
     * The coarse codes are the ones the existing UI strings already handle.
     */
    val reasonCode: String
        get() = when (this) {
            is Valid -> "ok"
            is ManifestMissing -> "manifest_missing"
            is ManifestUnparsable -> "manifest_missing"
            is UnsupportedVersion -> "unsupported_version"
            is SignatureMismatch -> "hmac_invalid"
            is MissingEntry -> "file_corrupted"
            is DigestMismatch -> "file_corrupted"
            is UnexpectedEntry -> "unexpected_entry"
            is DuplicateEntry -> "duplicate_entry"
            is UnsafeEntry -> "unsafe_entry"
        }

    /** Short human-readable detail, for logs. UI copy stays in the application. */
    val detail: String
        get() = when (this) {
            is Valid -> ""
            is ManifestMissing -> "no ${ArchiveManifest.MANIFEST_ENTRY_NAME} in container"
            is ManifestUnparsable -> "manifest unreadable: $cause"
            is UnsupportedVersion -> "manifest version $version is newer than supported (${ArchiveManifest.VERSION})"
            is SignatureMismatch -> "hmac does not match the manifest"
            is MissingEntry -> "declared entry missing: $name"
            is DigestMismatch -> "digest mismatch for $name"
            is UnexpectedEntry -> "entry not declared in manifest: $name"
            is DuplicateEntry -> "duplicate entry name: $name"
            is UnsafeEntry -> "entry name would escape the destination: $name"
        }

    val isValid: Boolean get() = this is Valid
}

/**
 * What to do with an entry that is in the container but not in the manifest.
 *
 * Silently ignoring one is not an option: an undeclared entry is exactly how a tampered
 * archive slips through, since nothing signed it. The choice is a product decision, so
 * core implements all three and forces every call site to name one.
 */
enum class UndeclaredEntryPolicy {
    /** Import anyway and stay quiet. Kept only so the old behaviour can be reproduced in tests. */
    Ignore,

    /** Import, and report the names in [FileSetVerifier.unexpectedEntries] so the UI can warn. */
    Warn,

    /** Refuse the archive. */
    Reject
}
