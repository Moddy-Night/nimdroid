package com.nimdroid.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import com.nimdroid.agent.AgentState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Small transparent OpenGL ES 3.0 view. It draws a rounded cartoon mascot with
 * procedural geometry only: no model files, no textures, no third-party engine.
 * The animation runs at about 30 frames per second and stops when the view is detached.
 */
class CharacterView(context: Context) : GLSurfaceView(context) {

    private val renderer = MascotRenderer()

    @Volatile
    var frameCount = 0
        private set

    private val tick = object : Runnable {
        override fun run() {
            requestRender()
            postDelayed(this, FRAME_MS)
        }
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        renderer.onFrame = { frameCount++ }
    }

    fun setState(state: AgentState) {
        queueEvent { renderer.target = state }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        postDelayed(tick, FRAME_MS)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val FRAME_MS = 33L

        /** True when the device reports OpenGL ES 3.0 support. */
        fun isSupported(context: Context): Boolean {
            val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return false
            return am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000
        }
    }
}

private class MascotRenderer : GLSurfaceView.Renderer {

    @Volatile
    var target: AgentState = AgentState.LISTENING
    var onFrame: (() -> Unit)? = null

    private var program = 0
    private var uMvp = 0
    private var uModel = 0
    private var uColor = 0
    private var uAccent = 0
    private var uEmissive = 0
    private var uAlpha = 0
    private var uCamPos = 0
    private var aPos = 0
    private var aNormal = 0

    private val sphere = Mesh()
    private val ring = Mesh()

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val mvp = FloatArray(16)
    private val bodyModel = FloatArray(16)
    private val headModel = FloatArray(16)
    private val partModel = FloatArray(16)
    private val ringModel = FloatArray(16)
    private val scratch = FloatArray(16)

    private var lastNs = 0L
    private var time = 0f
    private var wIdle = 0f
    private var wListen = 1f
    private var wThink = 0f
    private var wAct = 0f
    private var wSpeak = 0f
    private val accent = floatArrayOf(0.46f, 0.76f, 0.06f)

    private val bodyColor = floatArrayOf(0.88f, 0.91f, 0.97f)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = buildProgram()
        if (program != 0) {
            aPos = GLES30.glGetAttribLocation(program, "aPos")
            aNormal = GLES30.glGetAttribLocation(program, "aNormal")
            uMvp = GLES30.glGetUniformLocation(program, "uMvp")
            uModel = GLES30.glGetUniformLocation(program, "uModel")
            uColor = GLES30.glGetUniformLocation(program, "uColor")
            uAccent = GLES30.glGetUniformLocation(program, "uAccent")
            uEmissive = GLES30.glGetUniformLocation(program, "uEmissive")
            uAlpha = GLES30.glGetUniformLocation(program, "uAlpha")
            uCamPos = GLES30.glGetUniformLocation(program, "uCamPos")

            val s = sphereMesh(18, 28)
            sphere.upload(s.first, s.second, s.third, aPos, aNormal)
            val r = torusMesh(1.0f, 0.03f, 64, 8)
            ring.upload(r.first, r.second, r.third, aPos, aNormal)
        }
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        lastNs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        val aspect = width.toFloat() / height.coerceAtLeast(1)
        Matrix.perspectiveM(projection, 0, 36f, aspect, 0.1f, 50f)
        Matrix.setLookAtM(view, 0, 0f, 0.15f, 5.6f, 0f, 0.1f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return

        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else min((now - lastNs) / 1_000_000_000f, 0.05f)
        lastNs = now
        time += dt
        val k = min(1f, dt * 6f)

        wIdle += ((if (target == AgentState.IDLE) 1f else 0f) - wIdle) * k
        wListen += ((if (target == AgentState.LISTENING) 1f else 0f) - wListen) * k
        wThink += ((if (target == AgentState.THINKING || target == AgentState.TRANSCRIBING) 1f else 0f) - wThink) * k
        wAct += ((if (target == AgentState.ACTING) 1f else 0f) - wAct) * k
        wSpeak += ((if (target == AgentState.SPEAKING) 1f else 0f) - wSpeak) * k

        val tr = wListen * 0.46f + wThink * 1.0f + wAct * 0.60f + wSpeak * 0.28f + wIdle * 0.55f
        val tg = wListen * 0.78f + wThink * 0.72f + wAct * 0.46f + wSpeak * 0.84f + wIdle * 0.62f
        val tb = wListen * 0.08f + wThink * 0.28f + wAct * 0.82f + wSpeak * 0.90f + wIdle * 0.74f
        accent[0] += (tr - accent[0]) * k
        accent[1] += (tg - accent[1]) * k
        accent[2] += (tb - accent[2]) * k

        // Subtle motion. Each state adds a small pose on top of the idle breathing.
        val breath = 1f + 0.022f * sin(time * 1.5f)
        val bob = 0.045f * sin(time * 1.5f)
        val yaw = wListen * 14f * sin(time * 1.25f) + wThink * -7f + wAct * 4f * sin(time * 4f)
        val pitch = wSpeak * 3.5f * sin(time * 6.5f) + wThink * 6f +
            wIdle * 1.5f * sin(time * 0.9f) + wAct * 5f
        val mouthOpen = min(
            1f,
            wSpeak * (0.22f + 0.78f * abs(sin(time * 8.5f)) * (0.65f + 0.35f * sin(time * 2.3f))) + 0.04f
        )
        val blink = if (time % 3.8f < 0.12f) 0.15f else 1f

        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(program)
        GLES30.glUniform3f(uCamPos, 0f, 0.15f, 5.6f)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        // Body: rounded ellipsoid with breathing.
        Transform.build(bodyModel, 0f, -0.55f + bob * 0.6f, 0f, 0f, 0f, 1.0f, 0.68f * breath, 0.86f)
        draw(sphere, bodyModel, bodyColor, 0f, 1f)

        // Head: turns while listening, tilts while thinking, nods while speaking.
        Transform.build(headModel, 0f, 0.52f + bob, 0f, yaw, pitch, 1f, 1f, 1f)
        Transform.child(partModel, headModel, scratch, 0f, 0f, 0f, 0.72f, 0.70f, 0.70f)
        draw(sphere, partModel, bodyColor, 0f, 1f)

        // Two round ears on top of the head.
        Transform.child(partModel, headModel, scratch, -0.46f, 0.48f, 0f, 0.20f, 0.20f, 0.20f)
        draw(sphere, partModel, bodyColor, 0f, 1f)
        Transform.child(partModel, headModel, scratch, 0.46f, 0.48f, 0f, 0.20f, 0.20f, 0.20f)
        draw(sphere, partModel, bodyColor, 0f, 1f)

        // Eyes: glow in the state colour and blink now and then.
        val lookX = wListen * 0.03f * sin(time * 1.25f)
        val lookY = wThink * 0.03f
        Transform.child(partModel, headModel, scratch, -0.25f + lookX, 0.10f + lookY, 0.60f, 0.115f, 0.150f * blink, 0.09f)
        draw(sphere, partModel, accent, 1f, 1f)
        Transform.child(partModel, headModel, scratch, 0.25f + lookX, 0.10f + lookY, 0.60f, 0.115f, 0.150f * blink, 0.09f)
        draw(sphere, partModel, accent, 1f, 1f)

        // Mouth: opens and closes while the reply is spoken.
        Transform.child(
            partModel, headModel, scratch,
            0f, -0.22f - 0.03f * mouthOpen, 0.62f,
            0.175f, 0.030f + 0.135f * mouthOpen, 0.06f
        )
        draw(sphere, partModel, accent, 0.80f, 1f)

        // Glow ring around the body. Brightest while listening.
        val ringAlpha = wListen * (0.40f + 0.28f * sin(time * 3.2f)) +
            wThink * 0.16f + wAct * 0.22f + wSpeak * (0.18f + 0.12f * sin(time * 6f)) + 0.02f
        Transform.build(ringModel, 0f, -0.78f + bob * 0.3f, 0f, 0f, 0f, 1f, 1f, 1f)
        Matrix.rotateM(ringModel, 0, 90f, 1f, 0f, 0f)
        Matrix.scaleM(ringModel, 0, 1.25f, 1.25f, 1.25f)
        GLES30.glDepthMask(false)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        draw(ring, ringModel, accent, 1f, ringAlpha.coerceIn(0f, 1f))
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(true)

        onFrame?.invoke()
    }

    private fun draw(mesh: Mesh, model: FloatArray, color: FloatArray, emissive: Float, alpha: Float) {
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES30.glUniform3fv(uColor, 1, color, 0)
        GLES30.glUniform3fv(uAccent, 1, accent, 0)
        GLES30.glUniform1f(uEmissive, emissive)
        GLES30.glUniform1f(uAlpha, alpha)
        mesh.draw(aPos, aNormal)
    }

    private fun buildProgram(): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vs == 0 || fs == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.w(TAG, "link: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compile(type: Int, source: String): Int {
        val sh = GLES30.glCreateShader(type)
        GLES30.glShaderSource(sh, source)
        GLES30.glCompileShader(sh)
        val status = IntArray(1)
        GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.w(TAG, "compile: " + GLES30.glGetShaderInfoLog(sh))
            GLES30.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    private companion object {
        const val TAG = "NimdroidGL"

        val VERTEX_SHADER = """
            #version 300 es
            uniform mat4 uMvp;
            uniform mat4 uModel;
            in vec3 aPos;
            in vec3 aNormal;
            out vec3 vNormal;
            out vec3 vWorld;
            void main() {
                vec4 world = uModel * vec4(aPos, 1.0);
                vWorld = world.xyz;
                vNormal = mat3(uModel) * aNormal;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """.trimIndent()

        val FRAGMENT_SHADER = """
            #version 300 es
            precision mediump float;
            in vec3 vNormal;
            in vec3 vWorld;
            uniform vec3 uColor;
            uniform vec3 uAccent;
            uniform float uEmissive;
            uniform float uAlpha;
            uniform vec3 uCamPos;
            out vec4 fragColor;
            void main() {
                vec3 n = normalize(vNormal);
                vec3 v = normalize(uCamPos - vWorld);
                vec3 l = normalize(vec3(-0.45, 0.80, 0.65));
                float diffuse = max(dot(n, l), 0.0);
                float hemi = 0.5 + 0.5 * n.y;
                vec3 base = uColor * (0.40 * hemi + 0.70 * diffuse);
                float rim = pow(1.0 - max(dot(n, v), 0.0), 2.5);
                vec3 lit = base + uAccent * rim * 0.45;
                vec3 col = mix(lit, uAccent, uEmissive);
                fragColor = vec4(col, uAlpha);
            }
        """.trimIndent()
    }
}

private object Transform {
    fun build(
        out: FloatArray,
        tx: Float, ty: Float, tz: Float,
        yawDeg: Float, pitchDeg: Float,
        sx: Float, sy: Float, sz: Float
    ) {
        Matrix.setIdentityM(out, 0)
        Matrix.translateM(out, 0, tx, ty, tz)
        if (yawDeg != 0f) Matrix.rotateM(out, 0, yawDeg, 0f, 1f, 0f)
        if (pitchDeg != 0f) Matrix.rotateM(out, 0, pitchDeg, 1f, 0f, 0f)
        Matrix.scaleM(out, 0, sx, sy, sz)
    }

    fun child(
        out: FloatArray,
        parent: FloatArray,
        scratch: FloatArray,
        tx: Float, ty: Float, tz: Float,
        sx: Float, sy: Float, sz: Float
    ) {
        Matrix.setIdentityM(scratch, 0)
        Matrix.translateM(scratch, 0, tx, ty, tz)
        Matrix.scaleM(scratch, 0, sx, sy, sz)
        Matrix.multiplyMM(out, 0, parent, 0, scratch, 0)
    }
}

private class Mesh {
    private var vboPos = 0
    private var vboNor = 0
    private var vboIdx = 0
    private var count = 0
    private var storedPos = 0
    private var storedNormal = 0

    fun upload(
        positions: FloatArray,
        normals: FloatArray,
        indices: ShortArray,
        aPos: Int,
        aNormal: Int
    ) {
        count = indices.size
        val buffers = IntArray(3)
        GLES30.glGenBuffers(3, buffers, 0)
        vboPos = buffers[0]
        vboNor = buffers[1]
        vboIdx = buffers[2]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboPos)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, positions.size * 4,
            floatBuffer(positions), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboNor)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, normals.size * 4,
            floatBuffer(normals), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vboIdx)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2,
            shortBuffer(indices), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        storedPos = aPos
        storedNormal = aNormal
    }

    fun draw(aPos: Int, aNormal: Int) {
        if (count == 0) return
        val posLoc = if (aPos >= 0) aPos else storedPos
        val norLoc = if (aNormal >= 0) aNormal else storedNormal
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboPos)
        GLES30.glVertexAttribPointer(posLoc, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboNor)
        GLES30.glVertexAttribPointer(norLoc, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glEnableVertexAttribArray(norLoc)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vboIdx)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun floatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(data); position(0) }

    private fun shortBuffer(data: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(data.size * 2).order(ByteOrder.nativeOrder())
            .asShortBuffer().apply { put(data); position(0) }
}

private fun sphereMesh(rings: Int, sectors: Int): Triple<FloatArray, FloatArray, ShortArray> {
    val vertexCount = (rings + 1) * (sectors + 1)
    val positions = FloatArray(vertexCount * 3)
    val normals = FloatArray(vertexCount * 3)
    var p = 0
    for (r in 0..rings) {
        val phi = PI.toFloat() * r / rings
        val y = cos(phi)
        val radius = sin(phi)
        for (s in 0..sectors) {
            val theta = 2f * PI.toFloat() * s / sectors
            val x = radius * cos(theta)
            val z = radius * sin(theta)
            positions[p] = x
            positions[p + 1] = y
            positions[p + 2] = z
            normals[p] = x
            normals[p + 1] = y
            normals[p + 2] = z
            p += 3
        }
    }
    val indices = ShortArray(rings * sectors * 6)
    var i = 0
    for (r in 0 until rings) {
        for (s in 0 until sectors) {
            val a = (r * (sectors + 1) + s).toShort()
            val b = ((r + 1) * (sectors + 1) + s).toShort()
            val c = (r * (sectors + 1) + s + 1).toShort()
            val d = ((r + 1) * (sectors + 1) + s + 1).toShort()
            indices[i++] = a
            indices[i++] = b
            indices[i++] = c
            indices[i++] = c
            indices[i++] = b
            indices[i++] = d
        }
    }
    return Triple(positions, normals, indices)
}

private fun torusMesh(major: Float, minor: Float, majorSeg: Int, minorSeg: Int): Triple<FloatArray, FloatArray, ShortArray> {
    val vertexCount = (majorSeg + 1) * (minorSeg + 1)
    val positions = FloatArray(vertexCount * 3)
    val normals = FloatArray(vertexCount * 3)
    var p = 0
    for (i in 0..majorSeg) {
        val u = 2f * PI.toFloat() * i / majorSeg
        val cu = cos(u)
        val su = sin(u)
        for (j in 0..minorSeg) {
            val v = 2f * PI.toFloat() * j / minorSeg
            val cv = cos(v)
            val sv = sin(v)
            val rr = major + minor * cv
            positions[p] = rr * cu
            positions[p + 1] = rr * su
            positions[p + 2] = minor * sv
            normals[p] = cv * cu
            normals[p + 1] = cv * su
            normals[p + 2] = sv
            p += 3
        }
    }
    val indices = ShortArray(majorSeg * minorSeg * 6)
    var k = 0
    for (i in 0 until majorSeg) {
        for (j in 0 until minorSeg) {
            val a = (i * (minorSeg + 1) + j).toShort()
            val b = ((i + 1) * (minorSeg + 1) + j).toShort()
            val c = (i * (minorSeg + 1) + j + 1).toShort()
            val d = ((i + 1) * (minorSeg + 1) + j + 1).toShort()
            indices[k++] = a
            indices[k++] = b
            indices[k++] = c
            indices[k++] = c
            indices[k++] = b
            indices[k++] = d
        }
    }
    return Triple(positions, normals, indices)
}
