package com.smart.proxy

import android.net.Network
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketImpl
import java.net.SocketOptions
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/**
 * Listening socket whose file descriptor is bound to the underlying
 * Wi-Fi/Ethernet [Network] BEFORE bind/listen.
 *
 * Android has no Network.bindSocket(ServerSocket); the FileDescriptor
 * overload (API 23+) is the supported route. Binding only the accepted
 * socket is too late: the initial SYN-ACK is routed by the listening
 * socket, and under a TUN VPN with strict_route (WindBro/sing-box) it
 * enters the tunnel, so LAN clients see ping succeed but the TCP
 * handshake never completes. Accepted sockets inherit the network mark.
 */
class LanBoundServerSocket private constructor(
    private val impl: FdSocketImpl
) : ServerSocket() {

    // ServerSocket(SocketImpl) is package-private, so the fd impl is held
    // here and accept/close/localPort are delegated to it.
    override fun getLocalPort(): Int = impl.localPortValue()
    override fun isBound(): Boolean = true
    override fun isClosed(): Boolean = impl.isClosedValue()
    public override fun close() = impl.closeFd()

    override fun accept(): Socket {
        val peer = InetSocketAddress(0)
        val clientFd = try {
            Os.accept(impl.fd, peer)
        } catch (e: ErrnoException) {
            throw SocketException("accept failed: ${e.message}").apply { initCause(e) }
        }
        // Os.accept does not reliably fill the peer address on every phone
        // (it came back empty on a real device, producing a fake
        // "Device ?" row). Os.getpeername on the accepted fd is the
        // authoritative peer; fall back to the accept-filled address.
        val named = try {
            Os.getpeername(clientFd) as? InetSocketAddress
        } catch (_: Exception) {
            null
        }
        val peerAddr = named?.address ?: peer.address
        val peerPort = named?.port?.takeIf { it > 0 } ?: peer.port
        val clientImpl = FdSocketImpl(clientFd)
        clientImpl.setPeer(peerAddr, peerPort, localPort)
        return FdSocket(clientImpl)
    }

    companion object {
        /**
         * Create, network-bind, address-bind and listen. Returns the socket
         * and whether the LAN network bind succeeded.
         */
        fun create(port: Int, lanIp: String?, lanNetwork: Network?): Pair<LanBoundServerSocket, Boolean> {
            val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0)
            var boundToLan = false
            try {
                Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_REUSEADDR, 1)
                if (lanNetwork != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    lanNetwork.bindSocket(fd)
                    boundToLan = true
                }
                val bindAddr = lanIp?.let { InetAddress.getByName(it) }
                    ?: InetAddress.getByName("0.0.0.0")
                Os.bind(fd, bindAddr, port)
                Os.listen(fd, 128)
            } catch (e: Exception) {
                try { Os.close(fd) } catch (_: Exception) {}
                throw e
            }
            val impl = FdSocketImpl(fd)
            impl.setLocalPort(port)
            return LanBoundServerSocket(impl) to boundToLan
        }
    }
}

class FdSocket(private val fdImpl: FdSocketImpl) : Socket(fdImpl) {
    /** Canonical peer IP from the fd impl (Os.getpeername at accept). */
    fun peerHostAddress(): String = PeerIdentity.canonical(fdImpl.peerAddress()?.hostAddress)
    fun peerPortValue(): Int = fdImpl.peerPortValue()

    // Do NOT rely on reflective Socket.setConnected()/setBound(): on modern
    // Android hidden-API enforcement can silently refuse them, after which
    // Socket.getInputStream() throws "Socket is not connected" and every
    // accepted client dies before a single byte moves (device row shown,
    // traffic zero). Override the state/stream surface directly instead.
    override fun isConnected(): Boolean = !fdImpl.isClosedValue()
    override fun isBound(): Boolean = true
    override fun isClosed(): Boolean = fdImpl.isClosedValue()
    public override fun getInputStream(): InputStream = fdImpl.getInputStream()
    public override fun getOutputStream(): OutputStream = fdImpl.getOutputStream()
    override fun getInetAddress(): InetAddress? = fdImpl.peerAddress()
    override fun getPort(): Int = fdImpl.peerPortValue()
    override fun getLocalPort(): Int = fdImpl.localPortValue()
    public override fun shutdownInput() = fdImpl.shutdownInput()
    public override fun shutdownOutput() = fdImpl.shutdownOutput()
    public override fun close() = fdImpl.close()
    override fun setSoTimeout(timeout: Int) = fdImpl.setOption(SocketOptions.SO_TIMEOUT, timeout)
    override fun getSoTimeout(): Int = fdImpl.getOption(SocketOptions.SO_TIMEOUT) as Int
    override fun setTcpNoDelay(on: Boolean) = fdImpl.setOption(SocketOptions.TCP_NODELAY, on)
    override fun setKeepAlive(on: Boolean) = fdImpl.setOption(SocketOptions.SO_KEEPALIVE, on)
}

class FdSocketImpl(var fd: FileDescriptor) : SocketImpl() {

    @Volatile private var closed = false
    @Volatile private var soTimeoutMs = 0
    private var input: InputStream? = null
    private var output: OutputStream? = null

    fun setPeer(addr: InetAddress?, peerPort: Int, local: Int) {
        address = addr
        port = peerPort
        localport = local
    }

    fun peerAddress(): InetAddress? = address
    fun peerPortValue(): Int = port

    fun setLocalPort(local: Int) {
        localport = local
    }

    fun localPortValue(): Int = localport
    fun isClosedValue(): Boolean = closed
    fun closeFd() {
        // shutdown() before close(): closing an fd from another thread does
        // not reliably wake a blocked Os.accept(); the old listener then
        // keeps the port and steals connections from its replacement.
        try { Os.shutdown(fd, OsConstants.SHUT_RDWR) } catch (_: Exception) {}
        close()
    }

    override fun create(stream: Boolean) {
        // fd is supplied by the factory / accept; nothing to create.
    }

    override fun connect(host: String, port: Int) {
        connect(InetSocketAddress(InetAddress.getByName(host), port), 0)
    }

    override fun connect(address: InetAddress, port: Int) {
        connect(InetSocketAddress(address, port), 0)
    }

    override fun connect(address: SocketAddress, timeout: Int) {
        val isa = address as InetSocketAddress
        try {
            Os.connect(fd, isa.address, isa.port)
        } catch (e: ErrnoException) {
            throw SocketException("connect failed: ${e.message}").apply { initCause(e) }
        }
        this.address = isa.address
        this.port = isa.port
    }

    override fun bind(host: InetAddress, port: Int) {
        try {
            Os.bind(fd, host, port)
        } catch (e: ErrnoException) {
            throw SocketException("bind failed: ${e.message}").apply { initCause(e) }
        }
        localport = port
    }

    override fun listen(backlog: Int) {
        try {
            Os.listen(fd, backlog)
        } catch (e: ErrnoException) {
            throw SocketException("listen failed: ${e.message}").apply { initCause(e) }
        }
    }

    override fun accept(s: SocketImpl) {
        // LanBoundServerSocket overrides accept() and never calls this.
        throw SocketException("accept via LanBoundServerSocket only")
    }

    public override fun getInputStream(): InputStream {
        input?.let { return it }
        val stream = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n < 0) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val timeout = soTimeoutMs
                if (timeout > 0) {
                    val pfd = StructPollfd()
                    pfd.fd = fd
                    pfd.events = OsConstants.POLLIN.toShort()
                    val ready = try {
                        Os.poll(arrayOf(pfd), timeout)
                    } catch (e: ErrnoException) {
                        throw IOException("poll failed: ${e.message}", e)
                    }
                    if (ready == 0) throw SocketTimeoutException("Read timed out")
                }
                val buffer = ByteBuffer.wrap(b, off, len)
                val n = try {
                    Os.read(fd, buffer)
                } catch (e: ErrnoException) {
                    if (closed) return -1
                    throw IOException("read failed: ${e.message}", e)
                }
                return if (n == 0) -1 else n
            }

            public override fun available(): Int = this@FdSocketImpl.available()
            public override fun close() = this@FdSocketImpl.close()
        }
        input = stream
        return stream
    }

    public override fun getOutputStream(): OutputStream {
        output?.let { return it }
        val stream = object : OutputStream() {
            override fun write(b: Int) {
                write(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                var written = 0
                while (written < len) {
                    val buffer = ByteBuffer.wrap(b, off + written, len - written)
                    val n = try {
                        Os.write(fd, buffer)
                    } catch (e: ErrnoException) {
                        throw IOException("write failed: ${e.message}", e)
                    }
                    if (n <= 0) throw IOException("write returned $n")
                    written += n
                }
            }

            public override fun close() = this@FdSocketImpl.close()
        }
        output = stream
        return stream
    }

    public override fun available(): Int {
        val pfd = StructPollfd()
        pfd.fd = fd
        pfd.events = OsConstants.POLLIN.toShort()
        return try {
            if (Os.poll(arrayOf(pfd), 0) > 0) 1 else 0
        } catch (_: Exception) {
            0
        }
    }

    public override fun close() {
        if (closed) return
        closed = true
        try { Os.close(fd) } catch (_: Exception) {}
    }

    public override fun shutdownInput() {
        try { Os.shutdown(fd, OsConstants.SHUT_RD) } catch (_: Exception) {}
    }

    public override fun shutdownOutput() {
        try { Os.shutdown(fd, OsConstants.SHUT_WR) } catch (_: Exception) {}
    }

    override fun sendUrgentData(data: Int) {
        // Not used by the proxy handlers.
    }

    public override fun getOption(optID: Int): Any {
        return when (optID) {
            SocketOptions.SO_TIMEOUT -> soTimeoutMs
            SocketOptions.TCP_NODELAY -> false
            SocketOptions.SO_KEEPALIVE -> false
            SocketOptions.SO_REUSEADDR -> true
            SocketOptions.SO_LINGER -> -1
            SocketOptions.SO_RCVBUF, SocketOptions.SO_SNDBUF -> 65536
            else -> throw SocketException("Unsupported option $optID")
        }
    }

    public override fun setOption(optID: Int, value: Any?) {
        when (optID) {
            SocketOptions.SO_TIMEOUT -> soTimeoutMs = (value as? Int) ?: 0
            SocketOptions.TCP_NODELAY -> try {
                Os.setsockoptInt(
                    fd, OsConstants.IPPROTO_TCP, OsConstants.TCP_NODELAY,
                    if (value == true) 1 else 0
                )
            } catch (_: Exception) {}
            SocketOptions.SO_KEEPALIVE -> try {
                Os.setsockoptInt(
                    fd, OsConstants.SOL_SOCKET, OsConstants.SO_KEEPALIVE,
                    if (value == true) 1 else 0
                )
            } catch (_: Exception) {}
            SocketOptions.SO_REUSEADDR -> try {
                Os.setsockoptInt(
                    fd, OsConstants.SOL_SOCKET, OsConstants.SO_REUSEADDR,
                    if (value == true) 1 else 0
                )
            } catch (_: Exception) {}
            else -> {
                // Ignore options the proxy does not rely on (linger, buffers).
            }
        }
    }
}
