package org.kryptopass.core.protocol

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.InputStreamReader

internal fun loadFixture(name: String): JsonObject {
    val stream = checkNotNull(object {}.javaClass.getResourceAsStream("/fixtures/$name")) {
        "Missing test fixture: $name"
    }
    return stream.use { JsonParser.parseReader(InputStreamReader(it, Charsets.UTF_8)).asJsonObject }
}

internal fun String.decodeHex(): ByteArray {
    require(length % 2 == 0) { "hex input must have an even length" }
    return ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
