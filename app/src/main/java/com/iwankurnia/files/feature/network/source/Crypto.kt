package com.iwankurnia.files.feature.network.source

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/**
 * sshj asks the JCA for provider "BC". On Android that name belongs to the platform's stripped-down
 * BouncyCastle (no X25519, Ed25519 and friends), so modern SSH servers fail key exchange. This swaps
 * in the full BouncyCastle from the app, in the same place in the provider list, once.
 */
object Crypto {
    @Volatile private var done = false

    fun ensure() {
        if (done) return
        synchronized(this) {
            if (done) return
            val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (existing == null || existing.javaClass != BouncyCastleProvider::class.java) {
                val position = Security.getProviders().indexOfFirst { it.name == BouncyCastleProvider.PROVIDER_NAME }
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
                val full = BouncyCastleProvider()
                if (position >= 0) Security.insertProviderAt(full, position + 1) else Security.addProvider(full)
            }
            done = true
        }
    }
}
