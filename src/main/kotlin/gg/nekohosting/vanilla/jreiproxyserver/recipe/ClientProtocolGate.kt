package gg.nekohosting.vanilla.jreiproxyserver.recipe

import com.google.gson.JsonParser
import gg.nekohosting.vanilla.jreiproxyserver.JReiProxyServer
import gg.nekohosting.vanilla.jreiproxyserver.config.ClientProtocolMode
import io.papermc.paper.configuration.GlobalConfiguration
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.messaging.PluginMessageListener
import org.spigotmc.SpigotConfig
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Prevents version-pinned recipe data from reaching a client on another Minecraft protocol. */
class ClientProtocolGate(private val plugin: JReiProxyServer) : PluginMessageListener {
    private val proxyVersions = ConcurrentHashMap<UUID, Int>()

    override fun onPluginMessageReceived(channel: String, player: Player, message: ByteArray) {
        if (channel != PROXY_DETAILS) return

        // ViaVersion on Velocity sends the original client version here. A malformed or missing
        // message is never treated as evidence that a proxied player is on the server version.
        val version = parseProxyDetailsVersion(message) ?: return

        proxyVersions[player.uniqueId] = version
        plugin.connectionListener.onProxyProtocolAvailable(player)
    }

    fun forget(player: Player) {
        proxyVersions.remove(player.uniqueId)
    }

    fun clientProtocol(player: Player): Int? {
        val proxied = GlobalConfiguration.get().proxies.velocity.enabled || SpigotConfig.bungee
        val mode = resolveProtocolMode(plugin.pluginConfig.clientProtocolMode, proxied)
        return clientProtocolForSync(
            mode,
            proxyVersions[player.uniqueId],
            player.protocolVersion,
        )
    }

    fun serverProtocol(): Int = Bukkit.getUnsafe().protocolVersion

    fun logUnsupported(player: Player, clientVersion: Int?, serverVersion: Int) {
        if (plugin.pluginConfig.debug) {
            plugin.logger.info(
                "[debug] ${player.name}: recipe sync skipped: " +
                    "clientProtocol=${clientVersion ?: "unknown"}, serverProtocol=$serverVersion"
            )
        }
    }

    companion object {
        const val PROXY_DETAILS = "vv:proxy_details"
    }
}

internal fun resolveProtocolMode(mode: ClientProtocolMode, proxied: Boolean): ClientProtocolMode =
    if (mode == ClientProtocolMode.AUTO) {
        if (proxied) ClientProtocolMode.PROXY else ClientProtocolMode.DIRECT
    } else mode

internal fun clientProtocolForSync(mode: ClientProtocolMode, proxyVersion: Int?, directVersion: Int): Int? =
    when (mode) {
        ClientProtocolMode.PROXY -> proxyVersion
        ClientProtocolMode.DIRECT -> directVersion
        ClientProtocolMode.AUTO -> error("AUTO must be resolved first")
    }

internal fun canSyncRecipes(clientVersion: Int?, serverVersion: Int): Boolean =
    clientVersion != null && clientVersion > 0 && serverVersion > 0 && clientVersion == serverVersion

internal fun parseProxyDetailsVersion(message: ByteArray): Int? {
    if (message.isEmpty() || message.size > 4096) return null
    return try {
        val text = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(message)).toString()
        val json = JsonParser.parseString(text).asJsonObject
        val spec = json.get("specVersion")?.asJsonPrimitive ?: return null
        val version = json.get("version")?.asJsonPrimitive ?: return null
        if (!spec.isNumber || spec.asBigDecimal.intValueExact() != 1 || !version.isNumber) return null
        version.asBigDecimal.intValueExact().takeIf { it > 0 }
    } catch (_: Exception) {
        null
    }
}
