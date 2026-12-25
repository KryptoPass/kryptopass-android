package org.kryptopass.sync

import okio.ByteString

/** Reads [planApply] needs, made inside the store's write transaction. */
interface StoreView {
    /** The record and hash of a stored version. */
    fun versionMeta(id: ByteString): Pair<ByteString, ByteString>?

    /** The keys a stored version is encrypted to. */
    fun recipients(version: ByteString): List<ByteString>

    /** The stored versions of a record without children; none if it is unknown. */
    fun heads(record: ByteString): List<ByteString>

    /** The hash of a record's deletion mark, if it was deleted. */
    fun deletionHash(record: ByteString): ByteString?

    fun hasBlob(hash: ByteString): Boolean
}

/** An object kept out of the graph: a batch with that object and the blobs that came with it. */
class SetAside(val hash: ByteString, val batch: Batch, val reason: Reason) {
    val record: ByteString
        get() = batch.versions.firstOrNull()?.recordId ?: batch.deletions.first().recordId
}

/** What a batch adds to a store. */
class ApplyPlan {
    /** New deletion marks; each deletes its record's versions first. */
    val deletions = ArrayList<Deletion>()

    /** New versions, parents first. */
    val versions = ArrayList<Version>()

    /** Blobs of the new versions not stored yet, by hash. */
    val blobs = LinkedHashMap<ByteString, ByteString>()

    /** Objects already stored or versions of deleted records. */
    var skipped = 0
        internal set

    /** Objects of the batch to keep out of the graph. */
    val setAside = ArrayList<SetAside>()

    /** Objects that waited and no longer do. */
    val released = ArrayList<ByteString>()

    /** Objects that still wait, for another reason. */
    val stillWaiting = ArrayList<Pair<ByteString, Reason>>()

    /** Records the peer proved to hold with permission. Nothing else may count as shared with it. */
    val exchanged = LinkedHashSet<ByteString>()

    val outcome: ApplyOutcome
        get() = ApplyOutcome(deletions.size + versions.size, skipped, setAside.size, deletions.size)
}

/**
 * Checks a received batch without touching storage: fields, the signature of every object whose author
 * some key certified, that no id repeats, and that every blob matches a hash a version names. The
 * signature of an uncertified author cannot be checked; [planApply] sets its objects aside.
 */
fun verifyBatch(batch: Batch, authority: Authority) {
    val records = HashSet<ByteString>()
    for (deletion in batch.deletions) {
        authority.identity(deletion.author)?.let(deletion::verify) ?: deletion.validate()
        if (!records.add(deletion.recordId)) throw SyncException(SyncError.COLLISION)
    }
    val versions = HashSet<ByteString>()
    val named = HashSet<ByteString>()
    for (version in batch.versions) {
        authority.identity(version.author)?.let(version::verify) ?: version.validate()
        if (!versions.add(version.versionId) || version.recordId in records) {
            throw SyncException(SyncError.COLLISION)
        }
        named.addAll(version.blobs())
    }
    val seen = HashSet<ByteString>()
    for (blob in batch.blobs) {
        val hash = blobHash(blob)
        if (hash !in named || !seen.add(hash)) throw SyncException(SyncError.MISSING_BLOB)
    }
}

/**
 * Decides what a verified batch adds to the store [view] reads, together with what [waiting] holds for
 * the same records (contract, §4.3).
 *
 * Every object ends applied, skipped or set aside. Only malformed input is an error, and only when it is
 * in the batch: an object that waits since an earlier one never makes this one fail. A version of a
 * deleted record is skipped, never stored. Parents must be stored, waiting or in the batch, from the
 * same record and with the hash the version names.
 */
fun planApply(view: StoreView, authority: Authority, batch: Batch, waiting: List<SetAside>): ApplyPlan =
    Planner(view, authority).run(batch, waiting)

private class Planner(private val view: StoreView, private val authority: Authority) {
    /** A version being decided. */
    private class Candidate(
        val version: Version,
        val hash: ByteString,
        /** In this batch, not only waiting since another one. */
        var fresh: Boolean,
        /** Why it waits, if it did. */
        var waited: Reason?,
    ) {
        var verdict: Permission? = null
    }

    private class Mark(val deletion: Deletion, val hash: ByteString, var waited: Reason?)

    private val plan = ApplyPlan()
    private val offered = HashMap<ByteString, ByteString>()
    private val versions = ArrayList<Candidate>()
    private val byHash = HashMap<ByteString, Candidate>()
    private val deleted = HashSet<ByteString>()

    /** The first version accepted for each record new here. */
    private val roots = HashMap<ByteString, ByteString>()

    fun run(batch: Batch, waiting: List<SetAside>): ApplyPlan {
        val marks = batch.deletions.mapTo(ArrayList()) { Mark(it, it.hash(), null) }
        offer(batch.blobs)
        batch.versions.forEach { add(it, null) }
        waiting.forEach { addWaiting(it, marks) }

        val unknown = ArrayList<Mark>()
        for (mark in marks) {
            val record = mark.deletion.recordId
            val stored = view.deletionHash(record)
            if (stored != null) {
                // Two devices deleting a record sign different marks; it is deleted either way.
                if (stored == mark.hash && mark.waited == null) plan.exchanged += record
                dropMark(mark)
                continue
            }
            val heads = view.heads(record)
            if (heads.isEmpty()) unknown += mark else decideMark(mark, heads.map(view::recipients))
        }

        parentsFirst().forEach(::judge)
        for (mark in unknown) {
            val heads = acceptedHeads(mark.deletion.recordId)
            if (heads.isNotEmpty()) {
                decideMark(mark, heads)
            } else {
                val known = authority.identity(mark.deletion.author) != null
                keepMark(mark, if (known) Reason.RECORD_UNKNOWN else Reason.AUTHOR_UNCERTIFIED)
            }
        }
        finish()
        return plan
    }

    private fun offer(blobs: List<ByteString>) = blobs.forEach { offered.putIfAbsent(blobHash(it), it) }

    private fun add(version: Version, waited: Reason?) {
        val hash = version.hash()
        val known = byHash[hash]
        if (known != null) {
            // It waits, and came again in this batch.
            known.waited = known.waited ?: waited
            return
        }
        val candidate = Candidate(version, hash, fresh = waited == null, waited = waited)
        byHash[hash] = candidate
        versions += candidate
    }

    /** Adds what waited, unless its author is known by now and did not sign it. */
    private fun addWaiting(waiting: SetAside, marks: MutableList<Mark>) {
        try {
            verifyBatch(waiting.batch, authority)
        } catch (_: SyncException) {
            plan.released += waiting.hash
            return
        }
        offer(waiting.batch.blobs)
        waiting.batch.versions.forEach { add(it, waiting.reason) }
        for (deletion in waiting.batch.deletions) {
            val mark = marks.firstOrNull { it.hash == waiting.hash }
            if (mark != null) mark.waited = waiting.reason else marks += Mark(deletion, waiting.hash, waiting.reason)
        }
    }

    /**
     * Candidates with every parent that is also a candidate before them. A cycle is impossible: a
     * version signs the hashes of its parents.
     */
    private fun parentsFirst(): List<Candidate> {
        val order = LinkedHashSet<Candidate>()
        for (start in versions) {
            val stack = ArrayDeque(listOf(start))
            while (stack.isNotEmpty()) {
                val candidate = stack.last()
                val pending = if (candidate in order) {
                    emptyList()
                } else {
                    candidate.version.parents.mapNotNull { byHash[it.objectHash] }.filter { it !in order }
                }
                if (pending.isEmpty()) {
                    order += candidate
                    stack.removeLast()
                } else {
                    stack.addAll(pending)
                }
            }
        }
        return order.toList()
    }

    private fun judge(candidate: Candidate) {
        val version = candidate.version
        val record = version.recordId
        if (record in deleted || view.deletionHash(record) != null) {
            skip(candidate)
            return
        }
        val stored = view.versionMeta(version.versionId)
        if (stored != null) {
            if (stored.first != record || stored.second != candidate.hash) {
                malformed(candidate, SyncError.COLLISION)
                return
            }
            if (candidate.fresh) plan.exchanged += record
            skip(candidate)
            return
        }
        val repeated = versions.any {
            it.hash != candidate.hash && it.version.versionId == version.versionId && it.verdict == Permission.Granted
        }
        if (repeated) {
            malformed(candidate, SyncError.COLLISION)
            return
        }
        val verdict = try {
            permission(version)
        } catch (error: Malformed) {
            malformed(candidate, error.code)
            return
        }
        if (version.blobs().any { it !in offered && !view.hasBlob(it) }) {
            malformed(candidate, SyncError.MISSING_BLOB)
            return
        }
        candidate.verdict = verdict
        if (verdict == Permission.Granted) vouch(candidate)
    }

    private class Malformed(val code: SyncError) : Exception(null, null, false, false)

    /** What the author of a version may do, given what it is based on. */
    private fun permission(version: Version): Permission {
        if (version.parents.isEmpty()) {
            if (view.heads(version.recordId).isNotEmpty()) return Permission.Refused(Reason.NO_PERMISSION)
            return authority.mayStart(version.author, version.recipients)
        }
        var verdict: Permission = Permission.Granted
        for (parent in version.parents) {
            val stored = view.versionMeta(parent.versionId)
            val record: ByteString
            val recipients: List<ByteString>
            val parentVerdict: Permission
            if (stored != null) {
                if (stored.second != parent.objectHash) throw Malformed(SyncError.COLLISION)
                record = stored.first
                recipients = view.recipients(parent.versionId)
                parentVerdict = Permission.Granted
            } else {
                val candidate = byHash[parent.objectHash]?.takeIf { it.version.versionId == parent.versionId }
                    ?: throw Malformed(SyncError.MISSING_PARENT)
                record = candidate.version.recordId
                recipients = candidate.version.recipients
                // A malformed one that waited has no verdict: it still waits.
                parentVerdict = candidate.verdict ?: Permission.Refused(Reason.PARENT_SET_ASIDE)
            }
            if (record != version.recordId) throw Malformed(SyncError.CROSS_RECORD_PARENT)
            if (parentVerdict is Permission.Refused) {
                val known = authority.identity(version.author) != null
                return Permission.Refused(if (known) Reason.PARENT_SET_ASIDE else Reason.AUTHOR_UNCERTIFIED)
            }
            verdict = weakest(verdict, authority.mayWrite(version.author, recipients))
        }
        return verdict
    }

    /**
     * Accepts the revoked authors' versions [candidate] descends from: signing it vouches for them by
     * hash. A record has a single first version.
     */
    private fun vouch(candidate: Candidate) {
        val chain = linkedSetOf(candidate)
        val stack = ArrayDeque(listOf(candidate))
        while (stack.isNotEmpty()) {
            for (parent in stack.removeLast().version.parents) {
                val link = byHash[parent.objectHash] ?: continue
                if (link.verdict == Permission.Revoked && chain.add(link)) stack.addLast(link)
            }
        }
        for (link in chain) {
            if (link.version.parents.isNotEmpty()) continue
            if (roots.getOrPut(link.version.recordId) { link.hash } != link.hash) {
                candidate.verdict = Permission.Refused(Reason.NO_PERMISSION)
                return
            }
        }
        chain.forEach { it.verdict = Permission.Granted }
    }

    /** An error if the batch brought it. If it was waiting, it waits on. */
    private fun malformed(candidate: Candidate, code: SyncError) {
        if (candidate.fresh) throw SyncException(code)
    }

    private fun skip(candidate: Candidate) {
        if (candidate.fresh) plan.skipped++
        if (candidate.waited != null) plan.released += candidate.hash
        byHash.remove(candidate.hash)
        candidate.waited = null
        candidate.fresh = false
    }

    /** Recipients of the versions accepted for a new record that no other accepted one is based on. */
    private fun acceptedHeads(record: ByteString): List<List<ByteString>> {
        val accepted = versions.filter { it.version.recordId == record && it.verdict == Permission.Granted }
        val basedOn = accepted.flatMapTo(HashSet()) { link -> link.version.parents.map { it.objectHash } }
        return accepted.filter { it.hash !in basedOn }.map { it.version.recipients }
    }

    /** Applies a mark whose author may write for every head of the record. */
    private fun decideMark(mark: Mark, heads: List<List<ByteString>>) {
        val verdict = heads.fold(Permission.Granted as Permission) { verdict, head ->
            weakest(verdict, authority.mayWrite(mark.deletion.author, head))
        }
        when (verdict) {
            Permission.Granted -> {
                val record = mark.deletion.recordId
                if (!deleted.add(record)) {
                    dropMark(mark)
                    return
                }
                if (mark.waited != null) plan.released += mark.hash else plan.exchanged += record
                plan.deletions += mark.deletion
            }
            Permission.Revoked -> keepMark(mark, Reason.AUTHOR_REVOKED)
            is Permission.Refused -> keepMark(mark, verdict.reason)
        }
    }

    private fun dropMark(mark: Mark) {
        if (mark.waited != null) plan.released += mark.hash else plan.skipped++
    }

    private fun keepMark(mark: Mark, reason: Reason) = keep(mark.hash, mark.waited, reason) {
        Batch(deletions = listOf(mark.deletion))
    }

    private inline fun keep(hash: ByteString, waited: Reason?, reason: Reason, batch: () -> Batch) {
        when (waited) {
            reason -> Unit
            null -> plan.setAside += SetAside(hash, batch(), reason)
            else -> plan.stillWaiting += hash to reason
        }
    }

    private fun finish() {
        for (candidate in parentsFirst()) {
            val version = candidate.version
            if (version.recordId in deleted) {
                skip(candidate)
                continue
            }
            // Skipped already.
            if (!candidate.fresh && candidate.waited == null) continue
            val reason = when (val verdict = candidate.verdict) {
                Permission.Granted -> {
                    for (hash in version.blobs()) {
                        if (hash in plan.blobs || view.hasBlob(hash)) continue
                        plan.blobs[hash] = offered[hash] ?: throw SyncException(SyncError.MISSING_BLOB)
                    }
                    if (candidate.waited != null) plan.released += candidate.hash
                    if (candidate.fresh) plan.exchanged += version.recordId
                    plan.versions += version
                    continue
                }
                Permission.Revoked -> Reason.AUTHOR_REVOKED
                is Permission.Refused -> verdict.reason
                null -> continue
            }
            keep(candidate.hash, candidate.waited, reason) {
                Batch(versions = listOf(version), blobs = version.blobs().distinct().mapNotNull { offered[it] })
            }
        }
    }

    /** The least of two permissions: refused, then revoked, then granted. */
    private fun weakest(one: Permission, other: Permission): Permission = when {
        one is Permission.Refused -> one
        other is Permission.Refused -> other
        one == Permission.Revoked || other == Permission.Revoked -> Permission.Revoked
        else -> Permission.Granted
    }
}
