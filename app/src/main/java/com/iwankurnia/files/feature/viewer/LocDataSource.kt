package com.iwankurnia.files.feature.viewer

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import com.iwankurnia.files.core.data.RandomReader
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.Loc
import com.iwankurnia.files.core.model.decodeLoc
import com.iwankurnia.files.core.model.encode
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.math.min

/** Media uris for any [Loc]: "files-loc://loc/<name>?l=<encoded loc>". */
object LocUris {
    const val SCHEME = "files-loc"

    fun of(loc: Loc): Uri = Uri.Builder()
        .scheme(SCHEME)
        .authority("loc")
        .appendPath(loc.name)
        .appendQueryParameter("l", loc.encode())
        .build()

    fun locOf(uri: Uri): Loc? = if (uri.scheme == SCHEME) uri.getQueryParameter("l")?.let { runCatching { decodeLoc(it) }.getOrNull() } else null
}

/**
 * ExoPlayer reads phone and network files through [Sources]' random access, so a video on the NAS
 * streams and seeks without being copied first.
 */
@OptIn(UnstableApi::class)
class RandomReaderDataSource : BaseDataSource(true) {
    private var reader: RandomReader? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val loc = LocUris.locOf(dataSpec.uri) ?: throw IOException("Not a Files uri: ${dataSpec.uri}")
        val r = try {
            runBlocking { Sources.of(loc).openRandom(loc.path) }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: "Couldn't open ${loc.name}.", e)
        }
        reader = r
        position = dataSpec.position
        if (position > r.length) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else r.length - position
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val r = reader ?: throw IOException("Closed.")
        val n = r.read(position, buffer, offset, min(length.toLong(), remaining).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            reader?.close()
        } finally {
            reader = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}

/** Picks [RandomReaderDataSource] for files-loc uris and Media3's default for everything else (subtitle files). */
@OptIn(UnstableApi::class)
class LocAwareDataSource(context: Context) : DataSource {
    private val loc = RandomReaderDataSource()
    private val fallback = DefaultDataSource.Factory(context).createDataSource()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        loc.addTransferListener(transferListener)
        fallback.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val src = if (dataSpec.uri.scheme == LocUris.SCHEME) loc else fallback
        active = src
        return src.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }

    class Factory(private val context: Context) : DataSource.Factory {
        override fun createDataSource(): DataSource = LocAwareDataSource(context.applicationContext)
    }
}
