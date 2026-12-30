package org.kryptopass.connection

import org.kryptopass.net.LanPass
import org.kryptopass.net.PassAnswer
import org.kryptopass.net.Refusal

/** The pass to [host], or to listen with null. Null if it is refused. */
internal fun Controller.lanPass(host: String?): LanPass? = (passes.lan(host) as? PassAnswer.Given)?.pass

/** Why the local network cannot be listened on now. */
internal fun Controller.lanRefusal(): Refusal? = (passes.lan(null) as? PassAnswer.Refused)?.why

/**
 * Whether the local network cannot be used at all: by the rules or without the permission. That there is no single network
 * to listen on does not bar looking for who is linked.
 */
internal fun Refusal?.barsLan(): Boolean =
    this is Refusal.Rule || this == Refusal.NotKnown || this == Refusal.NoPermission
