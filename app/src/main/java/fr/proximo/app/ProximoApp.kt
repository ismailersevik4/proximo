package fr.proximo.app

import android.app.Application
import fr.proximo.app.mesh.MeshService

class ProximoApp : Application(), coil.ImageLoaderFactory {
    /** Images : les GIF bougent. */
    override fun newImageLoader() = coil.ImageLoader.Builder(this).components { add(if (android.os.Build.VERSION.SDK_INT >= 28) coil.decode.ImageDecoderDecoder.Factory() else coil.decode.GifDecoder.Factory()) }.build()

    override fun onCreate() {
        super.onCreate()
        MeshService.createChannels(this)
    }
}
