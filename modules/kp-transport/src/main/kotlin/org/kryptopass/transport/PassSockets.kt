package org.kryptopass.transport

import android.net.Network
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory
import org.kryptopass.net.InternetPass
import org.kryptopass.net.LanAddress
import org.kryptopass.net.LanPass
import org.kryptopass.net.Pass
import org.kryptopass.net.reaches

/** The network of an Internet pass, for what also resolves names through it. */
fun InternetPass.androidNetwork(): Network = Network.fromNetworkHandle(network.handle)

/** How a pass opens sockets. */
fun Pass.socketFactory(): SocketFactory = when (this) {
    is InternetPass -> androidNetwork().socketFactory
    is LanPass -> {
        val by = Network.fromNetworkHandle(socketsBy)
        PassedSocketFactory(this, by::bindSocket)
    }
}

/** Sockets that only connect to what [pass] is for, so a pass for one address does not open another. */
private class PassedSocketFactory(private val pass: LanPass, private val bind: (Socket) -> Unit) : SocketFactory() {
    override fun createSocket(): Socket {
        val socket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                val address = (endpoint as? InetSocketAddress)?.address
                if (address == null || !pass.reaches(address)) throw IOException("lan_destination_refused")
                super.connect(endpoint, timeout)
            }
        }
        runCatching { bind(socket) }.onFailure {
            socket.close()
            throw it
        }
        return socket
    }

    override fun createSocket(host: String, port: Int): Socket = createSocket(literal(host), port)

    override fun createSocket(host: String, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        createSocket(literal(host), port, localAddress, localPort)

    override fun createSocket(address: InetAddress, port: Int): Socket =
        connected(createSocket(), InetSocketAddress(address, port))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket {
        val socket = createSocket()
        socket.bind(InetSocketAddress(localAddress, localPort))
        return connected(socket, InetSocketAddress(address, port))
    }

    /** A name is never resolved. */
    private fun literal(host: String): InetAddress =
        if (LanAddress.isAllowed(host)) InetAddress.getByName(host) else throw IOException("lan_destination_refused")

    private fun connected(socket: Socket, to: SocketAddress): Socket = socket.also {
        runCatching { it.connect(to) }.onFailure { failure ->
            socket.close()
            throw failure
        }
    }
}
