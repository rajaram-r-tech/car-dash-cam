package com.cardashcam.app.poc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * CameraX SurfaceProcessor implementing hardware OpenGL ES 2.0 frame composition.
 * Burns live date and time directly into video frames before passing to MediaCodec encoder.
 */
class TimestampSurfaceProcessor : SurfaceProcessor {

    companion object {
        private const val TAG = "TimestampProcessor"

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            uniform mat4 uTexMatrix;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uSampler;
            void main() {
                gl_FragColor = texture2D(uSampler, vTexCoord);
            }
        """

        private const val OVERLAY_VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """

        private const val OVERLAY_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uOverlaySampler;
            void main() {
                gl_FragColor = texture2D(uOverlaySampler, vTexCoord);
            }
        """

        private val QUAD_COORDS = floatArrayOf(
            -1.0f, -1.0f, 0.0f,
             1.0f, -1.0f, 0.0f,
            -1.0f,  1.0f, 0.0f,
             1.0f,  1.0f, 0.0f
        )

        private val TEX_COORDS = floatArrayOf(
            0.0f, 0.0f,
            1.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f
        )

        // Overlay Quad placed at the bottom-left of the video frame
        private val OVERLAY_QUAD_COORDS = floatArrayOf(
            -0.95f, -0.92f, 0.0f,
            -0.10f, -0.92f, 0.0f,
            -0.95f, -0.78f, 0.0f,
            -0.10f, -0.78f, 0.0f
        )

        // Texture coordinates for the overlay, vertically inverted so text renders right-side up
        private val OVERLAY_TEX_COORDS = floatArrayOf(
            0.0f, 1.0f,
            1.0f, 1.0f,
            0.0f, 0.0f,
            1.0f, 0.0f
        )
    }

    private val glThread = HandlerThread("TimestampGLThread").apply { start() }
    private val glHandler = Handler(glThread.looper)
    private val glExecutor: Executor = Executor { command -> glHandler.post(command) }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null

    private var cameraProgram = 0
    private var overlayProgram = 0
    private var cameraTextureId = 0
    private var overlayTextureId = 0

    private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD_COORDS).apply { position(0) }

    private val texBuffer: FloatBuffer = ByteBuffer.allocateDirect(TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().put(TEX_COORDS).apply { position(0) }

    private val overlayVertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(OVERLAY_QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().put(OVERLAY_QUAD_COORDS).apply { position(0) }

    private val overlayTexBuffer: FloatBuffer = ByteBuffer.allocateDirect(OVERLAY_TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().put(OVERLAY_TEX_COORDS).apply { position(0) }

    private val texMatrix = FloatArray(16)
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private var lastFormattedSecond = ""
    private var overlayBitmap: Bitmap? = null
    private var overlayCanvas: Canvas? = null
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 32f
        isAntiAlias = true
        typeface = Typeface.MONOSPACE
        setShadowLayer(4f, 2f, 2f, Color.BLACK)
    }

    private var outputSurface: Surface? = null
    private var eglOutputSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    init {
        glHandler.post { initGL() }
    }

    private fun initGL() {
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            eglConfig = configs[0]

            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
            )
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

            // Make dummy surface current to compile shaders
            val surfaceAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val pbuffer = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, surfaceAttribs, 0)
            EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)

            cameraProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            overlayProgram = createProgram(OVERLAY_VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER)

            val textures = IntArray(2)
            GLES20.glGenTextures(2, textures, 0)
            cameraTextureId = textures[0]
            overlayTextureId = textures[1]

            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

            overlayBitmap = Bitmap.createBitmap(420, 60, Bitmap.Config.ARGB_8888)
            overlayCanvas = Canvas(overlayBitmap!!)

            Log.i(TAG, "OpenGL ES 2.0 initialized successfully for timestamp compositor.")
        } catch (e: Exception) {
            Log.e(TAG, "GL initialization error: ${e.message}", e)
        }
    }

    override fun onInputSurface(request: SurfaceRequest) {
        glHandler.post {
            try {
                val surfaceTexture = android.graphics.SurfaceTexture(cameraTextureId)
                surfaceTexture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
                val surface = Surface(surfaceTexture)

                request.provideSurface(surface, glExecutor) {
                    surface.release()
                    surfaceTexture.release()
                }

                surfaceTexture.setOnFrameAvailableListener({ st ->
                    glHandler.post { renderFrame(st) }
                }, glHandler)
            } catch (e: Exception) {
                Log.e(TAG, "Error in onInputSurface: ${e.message}", e)
            }
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        glHandler.post {
            try {
                outputSurface = output.getSurface(glExecutor) {
                    releaseOutputSurface()
                }

                val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
                eglOutputSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, outputSurface, surfaceAttribs, 0)
                EGL14.eglMakeCurrent(eglDisplay, eglOutputSurface, eglOutputSurface, eglContext)
                GLES20.glViewport(0, 0, output.size.width, output.size.height)
                Log.i(TAG, "Output surface attached: ${output.size.width}x${output.size.height}")
            } catch (e: Exception) {
                Log.e(TAG, "Error in onOutputSurface: ${e.message}", e)
            }
        }
    }

    private fun renderFrame(surfaceTexture: android.graphics.SurfaceTexture) {
        if (eglOutputSurface == EGL14.EGL_NO_SURFACE) return

        try {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)

            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            // 1. Draw camera frame
            GLES20.glUseProgram(cameraProgram)
            val aPosLoc = GLES20.glGetAttribLocation(cameraProgram, "aPosition")
            val aTexLoc = GLES20.glGetAttribLocation(cameraProgram, "aTexCoord")
            val uMatLoc = GLES20.glGetUniformLocation(cameraProgram, "uTexMatrix")

            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer)

            GLES20.glEnableVertexAttribArray(aTexLoc)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texBuffer)

            GLES20.glUniformMatrix4fv(uMatLoc, 1, false, texMatrix, 0)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            // 2. Draw burned-in timestamp text overlay
            val nowStr = dateFormat.format(Date())
            if (nowStr != lastFormattedSecond) {
                lastFormattedSecond = nowStr
                updateOverlayBitmap(nowStr)
            }

            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

            GLES20.glUseProgram(overlayProgram)
            val oPosLoc = GLES20.glGetAttribLocation(overlayProgram, "aPosition")
            val oTexLoc = GLES20.glGetAttribLocation(overlayProgram, "aTexCoord")

            GLES20.glEnableVertexAttribArray(oPosLoc)
            GLES20.glVertexAttribPointer(oPosLoc, 3, GLES20.GL_FLOAT, false, 0, overlayVertexBuffer)

            GLES20.glEnableVertexAttribArray(oTexLoc)
            GLES20.glVertexAttribPointer(oTexLoc, 2, GLES20.GL_FLOAT, false, 0, overlayTexBuffer)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextureId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(overlayProgram, "uOverlaySampler"), 1)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisable(GLES20.GL_BLEND)

            // Preserve frame timestamp and swap to encoder
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglOutputSurface, surfaceTexture.timestamp)
            EGL14.eglSwapBuffers(eglDisplay, eglOutputSurface)
        } catch (e: Exception) {
            Log.e(TAG, "Render frame error: ${e.message}", e)
        }
    }

    private fun updateOverlayBitmap(text: String) {
        val bitmap = overlayBitmap ?: return
        val canvas = overlayCanvas ?: return

        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        // Background banner
        val bgPaint = Paint().apply {
            color = Color.argb(140, 0, 0, 0)
        }
        canvas.drawRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), bgPaint)
        // Render text
        canvas.drawText(text, 16f, 42f, textPaint)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextureId)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    private fun releaseOutputSurface() {
        if (eglOutputSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, eglOutputSurface)
            eglOutputSurface = EGL14.EGL_NO_SURFACE
        }
        outputSurface = null
    }

    fun release() {
        glHandler.post {
            releaseOutputSurface()
            if (cameraTextureId != 0) {
                GLES20.glDeleteTextures(2, intArrayOf(cameraTextureId, overlayTextureId), 0)
            }
            if (cameraProgram != 0) GLES20.glDeleteProgram(cameraProgram)
            if (overlayProgram != 0) GLES20.glDeleteProgram(overlayProgram)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            glThread.quitSafely()
            Log.i(TAG, "TimestampSurfaceProcessor resources released.")
        }
    }

    private fun createProgram(vertexCode: String, fragmentCode: String): Int {
        val vs = loadShader(GLES20.GL_VERTEX_SHADER, vertexCode)
        val fs = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentCode)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        return program
    }

    private fun loadShader(type: Int, code: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, code)
        GLES20.glCompileShader(shader)
        return shader
    }

    fun createCameraEffect(): CameraEffect {
        return object : CameraEffect(
            VIDEO_CAPTURE,
            glExecutor,
            this,
            androidx.core.util.Consumer<Throwable> { error ->
                Log.e(TAG, "CameraEffect error: ${error.message}", error)
            }
        ) {}
    }
}
