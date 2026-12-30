package org.kryptopass.connection

import org.kryptopass.net.NetworkRules

/**
 * What has to be done when the choices may be other ones, so that what already runs ends soon. What is asked for afterwards is
 * refused anyway.
 */
internal class ChoicesFollower(private val lookAtNetwork: () -> Unit, private val leaveRooms: () -> Unit) {
    private var rules: NetworkRules? = null
    /** Whether [server] is one that was chosen, which can be none. */
    private var serverKnown = false
    private var server: String? = null

    @Synchronized
    fun apply(choices: Choices?) {
        if (choices?.rules != rules) {
            rules = choices?.rules
            lookAtNetwork()
        }
        // Not knowing is no change of server: the rooms stay.
        if (choices == null) return
        if (serverKnown && choices.server != server) leaveRooms()
        server = choices.server
        serverKnown = true
    }
}
