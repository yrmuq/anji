package com.yrmuq.anji.core.plugin

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

internal object ServerNetwork {
    enum class Access { GRANTED, REQUEST, OPEN_SETTINGS }

    fun access(granted: Boolean, requested: Boolean, showRationale: Boolean) = when {
        granted -> Access.GRANTED
        requested && !showRationale -> Access.OPEN_SETTINGS
        else -> Access.REQUEST
    }

    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return false
        return address.isSiteLocalAddress || address.isLinkLocalAddress ||
            address.isMulticastAddress || address is Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc
    }

    // Resolve again on each network. A public hostname can also be used inside a LAN.
    fun needsPermission(url: String, resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): Boolean {
        val host = url.trim().toHttpUrlOrNull()?.host ?: return false
        if (host.trimEnd('.').endsWith(".local", ignoreCase = true)) return true
        return try {
            resolve(host).let { it.isNotEmpty() && it.all(::isLocal) }
        } catch (_: UnknownHostException) {
            false
        }
    }
}
