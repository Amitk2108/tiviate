package app.tiviate

import android.app.Application
import app.tiviate.ui.images.buildImageLoader
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class TiviateApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        app.tiviate.data.Logs.keepCrashes(this)
        graph = AppGraph(this)
        // "Logos folder": its pictures are read at start and whenever another folder is picked.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            graph.settings.settings.map { it.logoFolder }.distinctUntilChanged().collect { app.tiviate.ui.components.LocalLogos.index(this@TiviateApp, it) }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        app.tiviate.ui.components.LogoUrls.init(this)
        return buildImageLoader(this, graph.http)
    }
}
