package com.yrmuq.anji.core.plugin

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

internal object ServerNetwork {
    enum class Action { REQUEST, OPEN_SETTINGS }

    fun onToggle(granted: Boolean, requested: Boolean, showRationale: Boolean) = when {
        granted || (requested && !showRationale) -> Action.OPEN_SETTINGS
        else -> Action.REQUEST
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
