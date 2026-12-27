package org.kryptopass.screens.api

/**
 * An item that several devices changed without knowing of each other. The app compares each version with the last one
 * that they had in common, and sorts every datum: the same, joined by itself, or to be chosen. The screen decides
 * nothing of that: it asks what is in [clashes], and whether to keep the item if a [Branch] deleted it.
 *
 * @param branches the versions that parted, this phone's first.
 * @param clashes what two or more branches left with different values. Empty if the only question is whether it stays.
 * @param joined what changed without clashing.
 */
data class Conflict(val item: ItemId, val title: String, val branches: List<Branch>, val clashes: List<Clash>, val joined: List<Joined>) {
    override fun toString() = "Conflict(<redacted>)"
}

/** @param deleted that device sent it to the trash instead of changing it. */
data class Branch(val version: VersionId, val author: Author, val moment: Long, val deleted: Boolean = false)

/** @param suggested an index in [options]. Null for a secret: nobody but the person knows which one works. */
data class Clash(val field: FieldRef, val options: List<Option>, val suggested: Int? = null)

/** @param versions the branches that wrote it: those that agree are a single option. @param value null for a secret:
 * [Vault.reveal] gives it, in any of [versions]. */
data class Option(val versions: List<VersionId>, val value: String?) {
    override fun toString() = "Option(<redacted>)"
}

/** @param value null for a secret. */
data class Joined(val field: FieldRef, val value: String?, val by: VersionId) {
    override fun toString() = "Joined(${field.id.name})"
}

sealed interface Decision {
    /** @param chosen for each clash, one of the versions of the option. */
    data class Keep(val chosen: Map<FieldId, VersionId>) : Decision
    data object Delete : Decision
}

/** What the header says before opening it. @param changed how many devices changed it. */
data class Pending(val item: ItemId, val title: String, val changed: Int, val deleted: Boolean)
