package org.kryptopass.core

import okio.ByteString
import org.kryptopass.sync.Authority
import org.kryptopass.sync.Clock
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.Version
import org.kryptopass.sync.freshId

/** What a backup holds, still encrypted item by item. Its deletion marks are not here: restoring deletes nothing. */
class VaultCopy(val versions: List<Version>, val blobs: Map<ByteString, ByteString>, val statements: Statements) {
    override fun toString(): String = "VaultCopy(versions=${versions.size})"
}

/** @param versions what is missing here, parents first. @param items how many items get something. */
class RestorePlan(val versions: List<Version>, val items: Int)

/**
 * What has to be added to [store] to have also what [copy] has. Nothing is taken away: what both changed since the copy
 * stays side by side, as a conflict, and what was deleted here after it comes back as a new item.
 *
 * What a device that some key certifies wrote goes in as it is. The rest, such as what a phone that never synced wrote,
 * would be refused by the other devices: this one signs it again, with the same encrypted bytes and the same moment.
 */
fun planRestore(store: VaultStore, copy: VaultCopy, authority: Authority, identity: SyncIdentity): RestorePlan {
    val plan = ArrayList<Version>()
    val touched = HashSet<ByteString>()
    val stored = store.index().versions.map { store.version(it.versionId) ?: throw SyncException(SyncError.INVALID_STORE) }
    val storedByRecord = stored.groupBy { it.recordId }
    // The same bytes are the same version, whoever signed them.
    val everywhere = stored.mapTo(HashSet()) { it.state to it.contentHash }

    for ((record, versions) in copy.versions.groupBy { it.recordId }) {
        val here = storedByRecord[record].orEmpty()
        val deleted = store.deletion(record) != null
        // It came back in an earlier restore.
        if (deleted && versions.any { (it.state to it.contentHash) in everywhere }) continue
        val target = if (deleted) freshId() else record
        val byId = here.associateBy { it.versionId }
        val twins = here.associateBy { it.state to it.contentHash }
        val root = here.firstOrNull { it.parents.isEmpty() }
        /** What each version of the copy is here. */
        val now = HashMap<ByteString, Version>()
        for (version in parentsFirst(versions)) {
            val same = byId[version.versionId]?.takeIf { it.hash() == version.hash() } ?: twins[version.state to version.contentHash]
            if (same != null) {
                now[version.versionId] = same
                continue
            }
            val parents = version.parents.map { now.getValue(it.versionId) }
            val untouched = !deleted && version.versionId !in byId && parents.map { it.versionId } == version.parents.map { it.versionId } &&
                (parents.isNotEmpty() || root == null) && proven(version, authority, identity)
            val added = if (untouched) version else {
                // A record has a single beginning.
                val on = parents.ifEmpty { listOfNotNull(root) }.distinctBy { it.versionId }
                Version.sign(
                    version.recordKind, target, freshId(), on.map { it.asParent() },
                    version.clock.takeIf { clock -> on.all { it.clock < clock } } ?: Clock.next(version.clock.millis, on.map { it.clock }),
                    version.recipients, version.state, version.contentHash, version.attachments, identity,
                )
            }
            now[version.versionId] = added
            plan += added
            if (version.recordKind == RecordKind.ITEM) touched += record
        }
    }
    return RestorePlan(plan, touched.size)
}

/** Whether the other devices will take it for good. A signature that is not of the known author it names is a damaged copy. */
private fun proven(version: Version, authority: Authority, identity: SyncIdentity): Boolean {
    val own = identity.publicIdentity
    if (version.author == own.deviceId) {
        version.verify(own)
        return true
    }
    val author = authority.identity(version.author) ?: return false
    version.verify(author)
    return version.recipients.any { authority.isCertified(version.author, it) }
}

private fun parentsFirst(versions: List<Version>): List<Version> {
    val byId = versions.associateBy { it.versionId }
    val order = LinkedHashSet<ByteString>()
    for (start in versions) {
        val stack = ArrayDeque(listOf(start))
        while (stack.isNotEmpty()) {
            val next = stack.last()
            // Each one names the hash of its parents, so there are no circles.
            val pending = next.parents.map { byId[it.versionId] ?: throw SyncException(SyncError.MISSING_PARENT) }.filter { it.versionId !in order }
            if (pending.isEmpty()) {
                order += next.versionId
                stack.removeLast()
            } else {
                stack += pending
            }
        }
    }
    return order.map(byId::getValue)
}
