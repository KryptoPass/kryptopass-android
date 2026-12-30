package org.kryptopass.android

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Session-only preview repository. No Compose, encryption, disk writes or Android UI dependencies. */
object KotlinBackend {
    private var state: JSONObject? = null
    private var nativeReady = false

    @JvmStatic
    fun setNativeReady() { nativeReady = true }

    @JvmStatic
    external fun systemAppearanceChanged()

    @JvmStatic @Synchronized
    fun initialize(fixtures: String) {
        if (state == null) state = JSONObject(fixtures)
    }

    @JvmStatic @Synchronized
    fun updateSystemDark(dark: Boolean) {
        val changed = state?.optBoolean("systemDark") != dark
        state?.put("systemDark", dark)
        if (changed && nativeReady) systemAppearanceChanged()
    }

    @JvmStatic @Synchronized
    fun dispatch(action: String, payload: String): String = try {
        val current = checkNotNull(state) { "Backend not initialized" }
        // Mutate a copy: a rejected command must never partially update the session.
        val next = JSONObject(current.toString())
        val args = JSONObject(payload)
        val entries = next.getJSONArray("entries")
        val folders = next.getJSONArray("folders")
        fun find(list: JSONArray, id: String): JSONObject = (0 until list.length())
            .map { list.getJSONObject(it) }.first { it.getString("id") == id }
        fun validFolder(id: String) { require(id.isEmpty() || (0 until folders.length()).any { folders.getJSONObject(it).getString("id") == id }) }
        when (action) {
            "snapshot" -> Unit
            "saveEntry" -> {
                val entry = args.getJSONObject("entry")
                require(entry.getString("title").isNotBlank())
                require((0 until next.getJSONArray("kinds").length()).any { next.getJSONArray("kinds").getJSONObject(it).getString("id") == entry.getString("kind") })
                validFolder(entry.optString("folder"))
                require(entry.getJSONArray("fields").length() > 0)
                if (entry.optString("id") in listOf("", "new")) {
                    entry.put("id", UUID.randomUUID().toString())
                    entries.put(entry)
                } else {
                    val old = find(entries, entry.getString("id"))
                    val index = (0 until entries.length()).first { entries.getJSONObject(it) === old }
                    entries.put(index, entry)
                }
            }
            "favorite", "trash" -> {
                val entry = find(entries, args.getString("id"))
                val field = if (action == "favorite") "favorite" else "trashed"
                entry.put(field, !entry.optBoolean(field))
            }
            "moveEntry" -> {
                validFolder(args.getString("folder"))
                find(entries, args.getString("id")).put("folder", args.getString("folder"))
            }
            "saveFolder" -> {
                val folder = args.getJSONObject("folder")
                require(folder.getString("name").isNotBlank())
                var parent = folder.optString("parent")
                validFolder(parent)
                val id = folder.optString("id")
                val visited = mutableSetOf(id)
                while (parent.isNotEmpty()) {
                    require(visited.add(parent)) { "Folder cycle" }
                    parent = find(folders, parent).optString("parent")
                }
                if (id in listOf("", "new")) { folder.put("id", UUID.randomUUID().toString()); folders.put(folder) }
                else {
                    find(folders, id)
                    val index = (0 until folders.length()).first { folders.getJSONObject(it).getString("id") == id }
                    folders.put(index, folder)
                }
            }
            "deleteFolder" -> {
                val id = args.getString("id")
                find(folders, id)
                for (i in folders.length() - 1 downTo 0) {
                    val folder = folders.getJSONObject(i)
                    if (folder.getString("id") == id) folders.remove(i)
                    else if (folder.optString("parent") == id) folder.put("parent", "")
                }
                for (i in 0 until entries.length()) if (entries.getJSONObject(i).optString("folder") == id) entries.getJSONObject(i).put("folder", "")
            }
            "settings" -> {
                require(args.getInt("theme") in 0..2)
                next.put("settings", args)
            }
            "selectFile" -> next.put("selectedFile", args.getString("file"))
            "recipients" -> {
                val ids = args.getJSONArray("keys")
                require(ids.length() > 0)
                for (i in 0 until ids.length()) find(next.getJSONArray("keys"), ids.getString(i))
                next.put("selectedKeys", ids)
            }
            else -> error("Unknown command")
        }
        state = next
        next.toString()
    } catch (_: Exception) {
        JSONObject().put("error", "No se pudo aplicar la operación. Revisa los campos y vuelve a intentarlo.").toString()
    }
}
