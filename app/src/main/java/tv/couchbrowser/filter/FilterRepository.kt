package tv.couchbrowser.filter

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Loads the filter lists and keeps them current. Bundled copies are used until a newer download has proven itself. */
class FilterRepository(private val context: Context, private val scope: CoroutineScope) {
    private class Source(val file: String, val url: String)

    private val sources = listOf(
        Source("hagezi_popupads.txt", "$HAGEZI/popupads-onlydomains.txt"),
        Source("hagezi_light.txt", "$HAGEZI/light-onlydomains.txt"),
        Source("oisd_small.txt", "https://small.oisd.nl/domainswild2"),
        Source("easylist.txt", "https://easylist.to/easylist/easylist.txt"),
        Source("easyprivacy.txt", "https://easylist.to/easylist/easyprivacy.txt"),
    )
    private val folder = File(context.filesDir, "filters")
    private val state = context.getSharedPreferences("filters", Context.MODE_PRIVATE)
    private val loaded = CountDownLatch(1)
    private val updating = Mutex()

    @Volatile
    private var current: FilterEngine = FilterEngine.EMPTY

    val updatedAt: Long get() = state.getLong(KEY_UPDATED, 0L)
    val isReady: Boolean get() = loaded.count == 0L
    val domainCount: Int get() = current.domainCount
    val ruleCount: Int get() = current.ruleCount

    fun start() {
        scope.launch(Dispatchers.Default) {
            try {
                rebuild()
            } finally {
                loaded.countDown()
            }
            if (System.currentTimeMillis() - updatedAt > MAX_AGE_MS) update()
        }
    }

    /** Call off the main thread. The first page waits briefly, so that its ads don't slip in before the lists. */
    fun engine(): FilterEngine {
        if (loaded.count > 0) loaded.await(5, TimeUnit.SECONDS)
        return current
    }

    /** For the main thread: never waits. */
    fun engineNow(): FilterEngine = current

    /** Returns true if every list was refreshed. A list that fails keeps its last good copy. */
    suspend fun update(): Boolean = updating.withLock {
        withContext(Dispatchers.IO) {
            val client = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
            val results = sources.map { source ->
                try {
                    download(client, source)
                    true
                } catch (_: IOException) {
                    false
                }
            }
            if (results.any { it }) rebuild()
            if (results.all { it }) state.edit { putLong(KEY_UPDATED, System.currentTimeMillis()) }
            results.all { it }
        }
    }

    private fun download(client: OkHttpClient, source: Source) {
        folder.mkdirs()
        val target = File(folder, source.file)
        val fresh = File(folder, source.file + ".new")
        try {
            client.newCall(Request.Builder().url(source.url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val body = response.body ?: throw IOException("Empty answer")
                fresh.outputStream().use { out ->
                    val copied = body.byteStream().copyTo(LimitedOutput(out, MAX_LIST_BYTES))
                    if (copied == 0L) throw IOException("Empty answer")
                }
            }
            // An error page or a cut-off file has far fewer rules than the copy it would replace.
            val rules = fresh.useLines { FilterListParser().addAll(it).accepted }
            val before = open(source).bufferedReader().useLines { FilterListParser().addAll(it).accepted }
            if (rules < before / 2 || rules > before * 3) throw IOException("List looks damaged: $rules rules, had $before")
            if (!fresh.renameTo(target)) throw IOException("Could not store the list")
        } finally {
            fresh.delete()
        }
    }

    /** If downloaded lists can't be used, whatever the reason, the bundled ones are. The app must always start. */
    private fun rebuild() {
        current = try {
            build()
        } catch (_: Throwable) {
            folder.deleteRecursively()
            state.edit { remove(KEY_UPDATED) }
            build()
        }
    }

    private fun build(): FilterEngine {
        val parser = FilterListParser()
        for (source in sources) open(source).bufferedReader().useLines(parser::addAll)
        return parser.build()
    }

    private fun open(source: Source) = File(folder, source.file).let {
        if (it.exists()) it.inputStream() else context.assets.open("filters/${source.file}")
    }

    private class LimitedOutput(private val out: java.io.OutputStream, private var left: Long) : java.io.OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            left -= len
            if (left < 0) throw IOException("List is too large")
            out.write(b, off, len)
        }
    }

    private companion object {
        const val HAGEZI = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard"
        const val KEY_UPDATED = "updated_at"
        const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
        const val MAX_LIST_BYTES = 8L * 1024 * 1024
    }
}
