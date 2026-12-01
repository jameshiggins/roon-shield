package com.roonshield.local

import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import java.io.InputStream
import java.util.Properties

/** Where the music files live: an SMB share, with optional sign-in. */
data class MusicLocation(val url: String, val user: String = "", val password: String = "") {
    /** The url as "smb://host/share/folder/", whatever form it was typed in. */
    val normalizedUrl: String
        get() {
            var u = url.trim().replace('\\', '/')
            u = when {
                u.startsWith("smb://", ignoreCase = true) -> "smb://" + u.substring(6)
                u.startsWith("//") -> "smb:$u"
                else -> "smb://$u"
            }
            return if (u.endsWith("/")) u else "$u/"
        }

    companion object {
        /** A Roon OS Core (ROCK / Nucleus) shares its internal and USB storage here, open to guests. */
        fun rockDefault(coreHost: String) = MusicLocation("smb://$coreHost/Data/Storage/")
    }
}

/** Opens a [MusicLocation] as a [StorageNode] tree over SMB 2/3. */
object SmbStorage {

    /**
     * Connects and returns the root folder. With no user name it signs in as a guest and then
     * anonymously, which is what a Roon OS Core and most open NAS shares accept.
     */
    fun open(location: MusicLocation): StorageNode {
        val base = BaseContext(PropertyConfiguration(properties()))
        val attempts: List<CIFSContext> =
            if (location.user.isNotBlank()) listOf(base.withCredentials(credentials(location)))
            else listOf(base.withGuestCrendentials(), base.withAnonymousCredentials())
        var failure: Exception? = null
        for (context in attempts) {
            try {
                val root = SmbFile(location.normalizedUrl, context)
                root.listFiles() // proves the share is readable with these credentials
                return SmbNode(root)
            } catch (e: Exception) {
                failure = e
            }
        }
        throw failure ?: IllegalStateException("no way to sign in")
    }

    private fun credentials(location: MusicLocation): NtlmPasswordAuthenticator {
        val slash = location.user.indexOfFirst { it == '\\' || it == '/' }
        val domain = if (slash > 0) location.user.substring(0, slash) else ""
        val name = if (slash > 0) location.user.substring(slash + 1) else location.user
        return NtlmPasswordAuthenticator(domain, name, location.password)
    }

    private fun properties() = Properties().apply {
        setProperty("jcifs.smb.client.minVersion", "SMB202")
        setProperty("jcifs.smb.client.maxVersion", "SMB311")
        setProperty("jcifs.resolveOrder", "DNS")
        setProperty("jcifs.smb.client.dfs.disabled", "true")
        setProperty("jcifs.smb.client.connTimeout", "8000")
        setProperty("jcifs.smb.client.responseTimeout", "20000")
        setProperty("jcifs.smb.client.soTimeout", "30000")
    }

    private class SmbNode(private val file: SmbFile) : StorageNode {
        override val name: String = file.name.trimEnd('/')
        override val isDirectory: Boolean get() = file.isDirectory
        override val lastModified: Long get() = file.lastModified()
        override fun children(): List<StorageNode> = file.listFiles().map { SmbNode(it) }
        override fun open(): InputStream = file.inputStream
    }
}
