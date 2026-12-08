package tr.jarvis.screen

import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The tablet has no light sensor, so ambient light is estimated from a tiny front-camera still:
 * mean luma 0..255 of a 640x480 frame, decoded at 1/8 size. Nothing is stored or uploaded.
 * Runs off-screen (SurfaceTexture on a pbuffer GL context), so it also works while the display is off.
 */
@Suppress("DEPRECATION")
class LightSampler {
    private val thread = HandlerThread("jarvis-light").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile var busy = false
        private set

    // A tiny off-screen GL context that consumes preview frames; without a consumer the HAL stalls and
    // auto-exposure never runs (every sample came out ~9/255 regardless of light).
    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var texId = 0

    private fun ensureGl() {
        if (eglContext != null) return
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(d, v, 0, v, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(d, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(d, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(d, surf, surf, ctx)
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); texId = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        eglDisplay = d; eglContext = ctx; eglSurface = surf
    }

    /** Mean luma 0..255 and the number of faces found (0 when not checked). */
    data class Sample(val luma: Float, val faces: Int)

    /** Returns mean luma, or null if the camera is unavailable. Blocks up to ~4 s. */
    fun sample(settleMs: Long = 900): Float? = sampleFull(settleMs, faces = false)?.luma

    /** Like [sample]; with [faces] also runs on-device face detection when the room is lit. */
    fun sampleFull(settleMs: Long = 900, faces: Boolean): Sample? {
        if (busy) return null
        busy = true
        val done = CountDownLatch(1)
        var result: Sample? = null
        var cam: Camera? = null
        var st: SurfaceTexture? = null
        handler.post {
            try {
                val id = (0 until Camera.getNumberOfCameras()).firstOrNull {
                    val i = Camera.CameraInfo(); Camera.getCameraInfo(it, i); i.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                } ?: 0
                val c = Camera.open(id); cam = c
                val p = c.parameters
                val prev = p.supportedPreviewSizes.minBy { it.width * it.height }
                p.setPreviewSize(prev.width, prev.height)
                val pic = p.supportedPictureSizes.minBy { it.width * it.height }
                p.setPictureSize(pic.width, pic.height)
                p.jpegQuality = 70
                c.parameters = p
                ensureGl()
                st = SurfaceTexture(texId).also { tex ->
                    tex.setOnFrameAvailableListener({ runCatching { it.updateTexImage() } }, handler)
                    c.setPreviewTexture(tex)
                }
                c.startPreview()
                handler.postDelayed({
                    try {
                        c.takePicture(null, null) { data, _ ->
                            val l = meanLuma(data)
                            result = l?.let { Sample(it, if (faces && it >= 20f) countFaces(data) else 0) }
                            done.countDown()
                        }
                    } catch (t: Throwable) { Log.w(TAG, "takePicture failed: ${t.message}"); done.countDown() }
                }, settleMs)   // let auto-exposure settle
            } catch (t: Throwable) {
                Log.w(TAG, "camera unavailable: ${t.message}"); done.countDown()
            }
        }
        done.await(5, TimeUnit.SECONDS)
        val release = CountDownLatch(1)
        handler.post {
            cam?.let { runCatching { it.stopPreview() }; it.release() }
            st?.release()
            release.countDown()
        }
        release.await(2, TimeUnit.SECONDS)
        busy = false
        return result
    }

    /**
     * android.media.FaceDetector (software, frontal faces). The still's rotation depends on how the
     * tablet is held, so try the three plausible orientations.
     */
    private fun countFaces(jpeg: ByteArray): Int {
        val src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply {
            inSampleSize = 2; inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }) ?: return 0
        var best = 0
        for (deg in intArrayOf(270, 90, 0)) {
            val m = android.graphics.Matrix().apply { postRotate(deg.toFloat()) }
            val r = android.graphics.Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
                .copy(android.graphics.Bitmap.Config.RGB_565, false)
            val w = r.width and 1.inv()
            val bmp = if (w != r.width) android.graphics.Bitmap.createBitmap(r, 0, 0, w, r.height) else r
            val found = android.media.FaceDetector(bmp.width, bmp.height, 3).findFaces(bmp, arrayOfNulls(3))
            if (bmp !== r) bmp.recycle(); r.recycle()
            if (found > best) best = found
            if (best > 0) break
        }
        src.recycle()
        return best
    }

    private fun meanLuma(jpeg: ByteArray): Float? {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 8 }) ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        bmp.recycle()
        var sum = 0.0
        for (c in px) sum += 0.299 * ((c shr 16) and 0xff) + 0.587 * ((c shr 8) and 0xff) + 0.114 * (c and 0xff)
        return (sum / px.size).toFloat()
    }

    companion object { private const val TAG = "JarvisLight" }
}
