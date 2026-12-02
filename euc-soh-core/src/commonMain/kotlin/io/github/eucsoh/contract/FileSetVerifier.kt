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
 * Checks the files a container holds against a signed manifest, one entry at a time.
 *
 * Built to be driven from a stream: ask for a [digestFor] an entry, push its bytes in
 * as you read them (you can write them somewhere at the same time), call [complete]
 * when the entry ends, and [finish] once the container is exhausted. Nothing here ever
 * holds a file in memory, which is the whole point of an archive that can carry several
 * hundred megabytes of CSV.
 *
 * The first problem found wins — [complete] and [finish] return it and every later call
 * keeps returning the same one, so a caller can stop as soon as it sees a failure.
 *
 * ```
 * val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Warn)
 * entries.forEach { entry ->
 *     val digest = verifier.digestFor(entry.name)
 *     stream.copyIntoHashingAndWriting(digest, sink)   // one pass, no buffering
 *     verifier.complete(entry.name, digest)?.let { return it }
 * }
 * verifier.finish()
 * ```
 */
class FileSetVerifier(
    private val manifest: ArchiveManifest,
    private val policy: UndeclaredEntryPolicy
) {
    private val expectedByName: Map<String, ArchiveFileEntry> = manifest.files.associateBy { it.name }
    private val seen = LinkedHashSet<String>()
    private val undeclared = mutableListOf<String>()
    private var failure: IntegrityResult? = null

    /**
     * Entries seen but not declared. Populated under [UndeclaredEntryPolicy.Warn] so a
     * caller can import the archive and still tell the user something was added to it;
     * empty for the other policies, which either ignore or refuse instead.
     */
    val unexpectedEntries: List<String> get() = undeclared.toList()

    /**
     * Opens a digest for [name], recording that the entry was seen.
     *
     * A digest is returned even for an entry that will be rejected: the caller is still
     * reading the stream and has nowhere else to put the bytes.
     */
    fun digestFor(name: String): ContentDigest {
        observe(name)
        return newContentDigest()
    }

    /** Records that an entry called [name] exists, without hashing it. */
    fun observe(name: String) {
        if (failure != null) return
        if (!ArchiveEntryNames.isSafe(name)) {
            fail(IntegrityResult.UnsafeEntry(name))
            return
        }
        if (!seen.add(name)) {
            // Two entries with the same name: only one of them can be the signed one, and
            // the writer would silently overwrite the other on extraction.
            fail(IntegrityResult.DuplicateEntry(name))
            return
        }
        if (name !in expectedByName) {
            when (policy) {
                UndeclaredEntryPolicy.Ignore -> Unit
                UndeclaredEntryPolicy.Warn -> undeclared += name
                UndeclaredEntryPolicy.Reject -> fail(IntegrityResult.UnexpectedEntry(name))
            }
        }
    }

    /**
     * Closes the digest opened for [name] and compares it with the manifest.
     * Returns the first failure if there is one, otherwise null.
     */
    fun complete(name: String, digest: ContentDigest): IntegrityResult? {
        val declared = expectedByName[name]
        if (declared == null || failure != null) return failure
        val actual = digest.hexDigest()
        if (!actual.equals(declared.sha256, ignoreCase = true)) {
            fail(IntegrityResult.DigestMismatch(name, declared.sha256, actual))
        }
        return failure
    }

    /** Convenience for a small entry already held in memory. */
    fun checkEntry(name: String, bytes: ByteArray): IntegrityResult? {
        val digest = digestFor(name)
        digest.update(bytes)
        return complete(name, digest)
    }

    /** Everything checked. [IntegrityResult.Valid] only if nothing above tripped. */
    fun finish(): IntegrityResult {
        if (failure == null) {
            manifest.files.firstOrNull { it.name !in seen }
                ?.let { fail(IntegrityResult.MissingEntry(it.name)) }
        }
        return failure ?: IntegrityResult.Valid
    }

    private fun fail(result: IntegrityResult) {
        if (failure == null) failure = result
    }
}

/**
 * Non-streaming form of [FileSetVerifier], for a caller that already has every digest:
 * [digestsByName] maps container entry name → lowercase hex SHA-256 of its content.
 */
fun verifyFileSet(
    manifest: ArchiveManifest,
    digestsByName: Map<String, String>,
    policy: UndeclaredEntryPolicy
): IntegrityResult {
    val expectedByName = manifest.files.associateBy { it.name }

    digestsByName.keys.forEach { name ->
        if (!ArchiveEntryNames.isSafe(name)) return IntegrityResult.UnsafeEntry(name)
    }

    digestsByName.forEach { (name, hex) ->
        val declared = expectedByName[name]
        if (declared == null) {
            if (policy == UndeclaredEntryPolicy.Reject) return IntegrityResult.UnexpectedEntry(name)
        } else if (!hex.equals(declared.sha256, ignoreCase = true)) {
            return IntegrityResult.DigestMismatch(name, declared.sha256, hex)
        }
    }

    return manifest.files.firstOrNull { it.name !in digestsByName }
        ?.let { IntegrityResult.MissingEntry(it.name) }
        ?: IntegrityResult.Valid
}
