package tr.jarvis.camtest

import android.app.Activity
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import java.io.File

/**
 * Kamera HAL testi. Önizleme geri çağrısı ve yüz algılama kullanmadan Camera1 ile tek kare çeker.
 * adb shell am start -n tr.jarvis/.camtest.CameraTestActivity --ei cam 0 --es mode plain
 * mode: plain | nopreviewcb | small
 */
@Suppress("DEPRECATION")
class CameraTestActivity : Activity(), TextureView.SurfaceTextureListener {
    private var camera: Camera? = null
    private val main = Handler(Looper.getMainLooper())
    private var camId = 0
    private var mode = "plain"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camId = intent.getIntExtra("cam", 0)
        mode = intent.getStringExtra("mode") ?: "plain"
        val tv = TextureView(this)
        tv.surfaceTextureListener = this
        setContentView(tv)
        Log.i(TAG, "start cam=$camId mode=$mode count=${Camera.getNumberOfCameras()}")
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        try {
            val cam = Camera.open(camId)
            camera = cam
            cam.setErrorCallback { err, _ -> Log.e(TAG, "camera error callback: $err") }
            val p = cam.parameters
            Log.i(TAG, "preview sizes=" + p.supportedPreviewSizes.joinToString { "${it.width}x${it.height}" })
            Log.i(TAG, "picture sizes=" + p.supportedPictureSizes.joinToString { "${it.width}x${it.height}" })
            Log.i(TAG, "maxFaces hw=${p.maxNumDetectedFaces} sw=${p.maxNumDetectedFaces} focus=${p.supportedFocusModes}")
            val prev = if (mode == "small") p.supportedPreviewSizes.minBy { it.width * it.height }
                       else p.supportedPreviewSizes.maxBy { it.width * it.height }
            p.setPreviewSize(prev.width, prev.height)
            val pic = p.supportedPictureSizes.maxBy { it.width * it.height }
            p.setPictureSize(pic.width, pic.height)
            p.jpegQuality = 90
            if (p.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_AUTO) == true) {
                p.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
            }
            p.setRecordingHint(false)
            cam.parameters = p
            cam.setPreviewTexture(st)
            Log.i(TAG, "startPreview ${prev.width}x${prev.height}, picture ${pic.width}x${pic.height}")
            cam.startPreview()
            main.postDelayed({ shoot() }, 2500)
        } catch (t: Throwable) {
            Log.e(TAG, "open/preview failed", t)
            finish()
        }
    }

    private fun shoot() {
        val cam = camera ?: return
        Log.i(TAG, "takePicture")
        try {
            cam.takePicture(null, null) { data, _ ->
                val f = File(getExternalFilesDir(null), "test_cam${camId}_$mode.jpg")
                f.writeBytes(data)
                Log.i(TAG, "RESULT OK ${data.size} bytes -> ${f.absolutePath}")
                main.postDelayed({ finish() }, 500)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "takePicture failed", t)
            finish()
        }
    }

    override fun onPause() {
        super.onPause()
        camera?.let { runCatching { it.stopPreview() }; it.release() }
        camera = null
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    companion object { const val TAG = "JarvisCam" }
}
