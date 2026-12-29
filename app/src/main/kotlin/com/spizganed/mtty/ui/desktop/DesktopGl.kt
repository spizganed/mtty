package com.spizganed.mtty.ui.desktop
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.graphics.RectF
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Draws the mapped Xvfb screen of [fb] in a GLSurfaceView (docs/DESKTOP.md, "The picture path"). Each frame uploads only
 * the changed area, straight from the mapped file, into an RGBA texture. The bytes go in as they are (B G R X): an RGBA
 * upload needs no conversion in the driver, and the shader swaps blue and red.
 * The display shows the frames at its own rate: changes between two frames add up to one upload.
 */
class FbRenderer(private val fb: FbClient) : GLSurfaceView.Renderer {
    /** Where the picture goes in the view, in view pixels. The Compose draw sets it. */
    @Volatile var dst = RectF()
    /** The colour around the picture, as ARGB. */
    @Volatile var ground = 0
    private var viewH = 0
    private var tex = 0
    private var texW = 0
    private var texH = 0
    private var program = 0
    private var posLoc = -1
    private var texLoc = -1
    private val quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        // x, y, u, v. The first row of the screen file is the top: v = 0 at the top.
        put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)).position(0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = link(
            "attribute vec2 p; attribute vec2 t; varying vec2 v; void main() { v = t; gl_Position = vec4(p, 0.0, 1.0); }",
            // The texture holds B G R X: swap blue and red. The X byte is not alpha: Xvfb leaves it 0.
            "precision mediump float; uniform sampler2D s; varying vec2 v; void main() { gl_FragColor = vec4(texture2D(s, v).bgr, 1.0); }",
        )
        posLoc = GLES20.glGetAttribLocation(program, "p")
        texLoc = GLES20.glGetAttribLocation(program, "t")
        // The old context is gone with its texture: the id is void, so glDeleteTextures must not run on it.
        tex = 0
        texW = 0; texH = 0
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewH = height
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val g = ground
        GLES20.glClearColor((g shr 16 and 0xff) / 255f, (g shr 8 and 0xff) / 255f, (g and 0xff) / 255f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val w = fb.width; val h = fb.height
        if (w == 0 || !fb.hasPixels) return
        // A new texture takes the whole screen; after that, only the changed area.
        val fresh = texW != w || texH != h
        if (fresh) {
            if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
            tex = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            texW = w; texH = h
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        fb.takeDamage(fresh)?.let { r ->
            // Rows of the file are [w] pixels long: the upload takes a part of each row.
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, w)
            val t0 = System.nanoTime()
            fb.pixelsAt(r.left, r.top)?.let { GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, r.left, r.top, r.width(), r.height(), GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, it) }
            fb.countFrame(System.nanoTime() - t0, r.width() * r.height())
        }
        val d = dst
        if (d.width() <= 0f) return
        GLES20.glViewport(d.left.toInt(), (viewH - d.bottom).toInt(), d.width().toInt(), d.height().toInt())
        GLES20.glUseProgram(program)
        quad.position(0)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quad)
        quad.position(2)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun link(vs: String, fs: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
        val shaders = listOf(shader(GLES20.GL_VERTEX_SHADER, vs), shader(GLES20.GL_FRAGMENT_SHADER, fs))
        return GLES20.glCreateProgram().also { p ->
            shaders.forEach { GLES20.glAttachShader(p, it) }
            GLES20.glLinkProgram(p)
            shaders.forEach { GLES20.glDeleteShader(it) } // the program keeps what it needs
        }
    }
}
