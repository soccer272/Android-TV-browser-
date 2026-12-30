package tv.couchbrowser

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import tv.couchbrowser.data.Settings
import tv.couchbrowser.filter.FilterRepository

class CouchApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var filters: FilterRepository
        private set
    lateinit var settings: Settings
        private set

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        filters = FilterRepository(this, scope).also { it.start() }
    }
}
