package app.rawgrade

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

private const val VS = """#version 300 es
in vec2 aPos;
out vec2 vUv;
uniform vec4 uRect; // x0,y0,x1,y1 in NDC
void main() {
    vUv = vec2(aPos.x, 1.0 - aPos.y);
    gl_Position = vec4(mix(uRect.xy, uRect.zw, aPos), 0.0, 1.0);
}"""

// GLSL port of grade_px() in grade.h — keep in sync.
private const val FS = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 oColor;
uniform sampler2D uTex;
uniform float uK;
uniform vec3 uWb;
uniform float uContrast, uHi, uSh, uSat, uVib;
const mat3 M2020to709 = mat3(1.6605, -0.1246, -0.0182,
                             -0.5876, 1.1329, -0.1006,
                             -0.0728, -0.0083, 1.1187);
float oetf(float x) { x = clamp(x, 0.0, 1.0); return x <= 0.0031308 ? 12.92 * x : 1.055 * pow(x, 1.0 / 2.4) - 0.055; }
void main() {
    vec3 c = texture(uTex, vUv).rgb * uK * uWb;
    c = max(M2020to709 * c, 0.0);
    float Y = dot(c, vec3(0.2126, 0.7152, 0.0722));
    if (Y > 1e-7) {
        float L = log2(Y / 0.18);
        L *= 1.0 + 0.6 * uContrast;
        float ws = 1.0 / (1.0 + exp((L + 2.0) * 1.5));
        float wh = 1.0 / (1.0 + exp(-(L - 1.0) * 1.5));
        L += uSh * 1.5 * ws + uHi * 1.5 * wh;
        float s = 0.18 * exp2(L) / Y;
        c *= s; Y *= s;
    }
    float mx = max(c.r, max(c.g, c.b)), mn = min(c.r, min(c.g, c.b));
    float cs = mx > 1e-7 ? (mx - mn) / mx : 0.0;
    float f = max((1.0 + uSat) * (1.0 + uVib * (1.0 - cs)), 0.0);
    c = max(vec3(Y) + (c - vec3(Y)) * f, 0.0);
    c *= 0.8;
    c = (c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14);
    oColor = vec4(oetf(c.r), oetf(c.g), oetf(c.b), 1.0);
}"""

/**
 * Live preview: the linear proxy lives on the GPU as RGBA16F and every slider
 * change is one full-screen fragment pass. Params are "latest value wins":
 * setParams just swaps the array and requests a frame.
 */
class GradeSurface(ctx: Context) : GLSurfaceView(ctx) {
    private val r = R()

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setRenderer(r)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setImage(pixels: ByteBuffer, w: Int, h: Int) {
        imgW = w; imgH = h
        zoom = 1f; cx = 0f; cy = 0f; pushView()
        r.pending = Triple(pixels, w, h)
        requestRender()
    }

    // ---- zoom / pan (UI thread). View state = scale over fit + centre in NDC.
    private var imgW = 1; private var imgH = 1
    private var zoom = 1f; private var cx = 0f; private var cy = 0f
    val zoomed get() = zoom > 1.01f

    private fun fit(): Pair<Float, Float> {
        val ia = imgW.toFloat() / imgH; val va = width.toFloat().coerceAtLeast(1f) / height.coerceAtLeast(1)
        return if (ia > va) 1f to va / ia else ia / va to 1f
    }

    /** Pinch/pan: centroid & pan in view pixels, zoom = scale factor of this event. */
    fun transform(gx: Float, gy: Float, dx: Float, dy: Float, f: Float) {
        if (width == 0 || height == 0) return
        val nz = (zoom * f).coerceIn(1f, MAX_ZOOM); val k = nz / zoom
        val nx = 2f * gx / width - 1f; val ny = 1f - 2f * gy / height
        cx = nx + (cx - nx) * k + 2f * dx / width
        cy = ny + (cy - ny) * k - 2f * dy / height
        zoom = nz; clampView(); pushView()
    }

    /** Double-tap: zoom to 3x around the tap, or back to fit. */
    fun toggleZoom(gx: Float, gy: Float) {
        if (zoomed) { zoom = 1f; cx = 0f; cy = 0f; pushView() } else transform(gx, gy, 0f, 0f, 3f)
    }

    private fun clampView() {
        val (sx, sy) = fit(); val hx = sx * zoom; val hy = sy * zoom
        cx = if (hx <= 1f) 0f else cx.coerceIn(1f - hx, hx - 1f)
        cy = if (hy <= 1f) 0f else cy.coerceIn(1f - hy, hy - 1f)
    }

    private fun pushView() { r.view = floatArrayOf(zoom, cx, cy); requestRender() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh); clampView(); pushView()
    }

    companion object { const val MAX_ZOOM = 8f }

    fun setParams(p: FloatArray) {
        r.params = p.copyOf()
        requestRender()
    }

    private class R : Renderer {
        @Volatile var pending: Triple<ByteBuffer, Int, Int>? = null
        @Volatile var params = FloatArray(P.COUNT)
        @Volatile var view = floatArrayOf(1f, 0f, 0f) // zoom, cx, cy
        private var image: Triple<ByteBuffer, Int, Int>? = null
        private var prog = 0; private var tex = 0; private var vbo = 0
        private var vw = 1; private var vh = 1
        private val loc = HashMap<String, Int>()

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            prog = link(VS, FS)
            for (n in listOf("uRect", "uTex", "uK", "uWb", "uContrast", "uHi", "uSh", "uSat", "uVib"))
                loc[n] = glGetUniformLocation(prog, n)
            val quad = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
            val b = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(quad)
            b.position(0)
            val ids = IntArray(1); glGenBuffers(1, ids, 0); vbo = ids[0]
            glBindBuffer(GL_ARRAY_BUFFER, vbo)
            glBufferData(GL_ARRAY_BUFFER, quad.size * 4, b, GL_STATIC_DRAW)
            glGenTextures(1, ids, 0); tex = ids[0]
            // context (re)created: re-upload whatever image we had
            if (pending == null) pending = image
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { vw = w; vh = h; glViewport(0, 0, w, h) }

        override fun onDrawFrame(gl: GL10?) {
            pending?.let { img ->
                pending = null; image = img
                glBindTexture(GL_TEXTURE_2D, tex)
                glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
                img.first.position(0)
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, img.second, img.third, 0, GL_RGBA, GL_HALF_FLOAT, img.first)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            }
            glClearColor(0.07f, 0.07f, 0.08f, 1f)
            glClear(GL_COLOR_BUFFER_BIT)
            val img = image ?: return
            // letterbox fit
            val ia = img.second.toFloat() / img.third; val va = vw.toFloat() / vh
            val (sx, sy) = if (ia > va) 1f to va / ia else ia / va to 1f
            val u = GradeUniforms(params)
            glUseProgram(prog)
            val (z, ox, oy) = view.let { Triple(it[0], it[1], it[2]) }
            glUniform4f(loc["uRect"]!!, ox - sx * z, oy - sy * z, ox + sx * z, oy + sy * z)
            glUniform1i(loc["uTex"]!!, 0)
            glUniform1f(loc["uK"]!!, u.k)
            glUniform3f(loc["uWb"]!!, u.wb[0], u.wb[1], u.wb[2])
            glUniform1f(loc["uContrast"]!!, u.contrast)
            glUniform1f(loc["uHi"]!!, u.highlights)
            glUniform1f(loc["uSh"]!!, u.shadows)
            glUniform1f(loc["uSat"]!!, u.sat)
            glUniform1f(loc["uVib"]!!, u.vib)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, tex)
            glBindBuffer(GL_ARRAY_BUFFER, vbo)
            val a = glGetAttribLocation(prog, "aPos")
            glEnableVertexAttribArray(a)
            glVertexAttribPointer(a, 2, GL_FLOAT, false, 0, 0)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun compile(type: Int, src: String): Int {
            val s = glCreateShader(type)
            glShaderSource(s, src); glCompileShader(s)
            val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw RuntimeException("shader: " + glGetShaderInfoLog(s))
            return s
        }

        private fun link(vs: String, fs: String): Int {
            val p = glCreateProgram()
            glAttachShader(p, compile(GL_VERTEX_SHADER, vs))
            glAttachShader(p, compile(GL_FRAGMENT_SHADER, fs))
            glLinkProgram(p)
            val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) throw RuntimeException("link: " + glGetProgramInfoLog(p))
            return p
        }
    }
}
