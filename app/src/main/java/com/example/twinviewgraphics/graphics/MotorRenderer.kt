package com.example.twinviewgraphics.graphics

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class MotorRenderer : GLSurfaceView.Renderer {

    private var program = 0
    private var positionHandle = 0
    private var colorHandle = 0
    private var mvpHandle = 0

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)

    private var surfaceWidth = 1
    private var surfaceHeight = 1

    var angleX = -20f
    var angleY = 25f
    var zoom = 1f
    // Slider value: separates only the currently selected component.
    var explodedAmount = 0f

    // Separate value: separates all movable components together.
    var explodeAllAmount = 0f

    var selectedComponent: String? = null

    // Demo animation state; this is a visual simulation, not a real motor controller.
    var motorRunning = false
    private var motorRotationDegrees = 0f
    private var lastFrameNanos = 0L

    private val vertexShader = """
        attribute vec4 aPosition;
        attribute vec4 aColor;
        uniform mat4 uMVPMatrix;
        varying vec4 vColor;

        void main() {
            gl_Position = uMVPMatrix * aPosition;
            vColor = aColor;
        }
    """

    private val fragmentShader = """
        precision mediump float;
        varying vec4 vColor;

        void main() {
            gl_FragColor = vColor;
        }
    """

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.94f, 0.96f, 0.98f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)

        program = createProgram(vertexShader, fragmentShader)

        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        colorHandle = GLES20.glGetAttribLocation(program, "aColor")
        mvpHandle = GLES20.glGetUniformLocation(program, "uMVPMatrix")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)

        GLES20.glViewport(0, 0, width, height)

        val ratio = surfaceWidth.toFloat() / surfaceHeight

        Matrix.frustumM(
            projection, 0,
            -ratio, ratio, -1f, 1f, 2f, 20f
        )
    }

    private fun updateMatrices() {
        Matrix.setLookAtM(
            view, 0,
            0f, 0f, 7f,
            0f, 0f, 0f,
            0f, 1f, 0f
        )

        Matrix.setIdentityM(model, 0)
        Matrix.scaleM(model, 0, zoom, zoom, zoom)
        Matrix.rotateM(model, 0, angleX, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, angleY, 0f, 1f, 0f)

        Matrix.multiplyMM(mvp, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, mvp, 0)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        if (lastFrameNanos == 0L) lastFrameNanos = now
        val deltaSeconds = ((now - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.05f)
        lastFrameNanos = now
        if (motorRunning) {
            motorRotationDegrees = (motorRotationDegrees + 720f * deltaSeconds) % 360f
        }

        GLES20.glClear(
            GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT
        )

        GLES20.glUseProgram(program)
        updateMatrices()
        val all = explodeAllAmount.coerceIn(0f, 1f)
        fun amountFor(component: String): Float {
            val selected = if (selectedComponent == component) explodedAmount else 0f
            return (all + selected).coerceIn(0f, 1f)
        }

        val terminalE = amountFor("Terminal Box")
        val frontE = amountFor("Front Cover")
        val shaftE = amountFor("Motor Shaft")
        val rearE = amountFor("Rear Cover")
        val feetE = amountFor("Mounting Feet")

        val terminalOffset = 0.55f * terminalE
        val frontOffset = 0.50f * frontE
        val shaftOffset = 0.90f * shaftE
        val rearOffset = 0.60f * rearE
        val feetOffset = 0.40f * feetE

        val terminalY = 0.88f + terminalOffset
        val terminalLidY = 1.08f + terminalOffset
        val frontCoverZ = 1.02f + frontOffset
        val shaftZ = 1.20f + shaftOffset
        val rearCoverZ = -1f - rearOffset
        val rearGuardZ = -1.16f - rearOffset
        val grilleZ = -1.225f - rearOffset
        val hubZ = -1.23f - rearOffset
        val feetY = -0.88f - feetOffset

        // Main motor housing
        drawCylinder(
            0f, 0f, 1f, 0.78f, 2f,
            if (selectedComponent == "Motor Housing") 0.95f else 0.25f,
            if (selectedComponent == "Motor Housing") 0.65f else 0.38f,
            if (selectedComponent == "Motor Housing") 0.15f else 0.48f
        )

        // Cooling fins
        for (i in 0 until 16) {
            val angle = 2f * Math.PI.toFloat() * i / 16

            val finX = cos(angle) * 0.76f
            val finY = sin(angle) * 0.76f

            drawCylinder(
                finX, finY, 0.82f,
                0.045f, 1.64f,
                if (selectedComponent == "Motor Housing") 0.95f else 0.16f,
                if (selectedComponent == "Motor Housing") 0.65f else 0.29f,
                if (selectedComponent == "Motor Housing") 0.15f else 0.38f
            )
        }

        // Terminal box body
        drawBox(
            0f, terminalY, 0.10f,
            0.58f, 0.35f, 0.65f,
            if (selectedComponent == "Terminal Box") 1f else 0.20f,
            if (selectedComponent == "Terminal Box") 0.55f else 0.25f,
            if (selectedComponent == "Terminal Box") 0.10f else 0.30f
        )

        // Terminal box lid
        drawBox(
            0f, terminalLidY, 0.10f,
            0.62f, 0.08f, 0.69f,
            if (selectedComponent == "Terminal Box") 1f else 0.35f,
            if (selectedComponent == "Terminal Box") 0.65f else 0.40f,
            if (selectedComponent == "Terminal Box") 0.15f else 0.45f
        )

        // Front cover
        drawCylinder(
            0f, 0f, frontCoverZ, 0.82f, 0.16f,
            if (selectedComponent == "Front Cover") 1f else 0.65f,
            if (selectedComponent == "Front Cover") 0.55f else 0.68f,
            if (selectedComponent == "Front Cover") 0.10f else 0.72f
        )

        // Front shaft
        drawCylinder(
            0f, 0f, shaftZ, 0.18f, 0.75f,
            if (selectedComponent == "Motor Shaft") 1f else 0.75f,
            if (selectedComponent == "Motor Shaft") 0.55f else 0.75f,
            if (selectedComponent == "Motor Shaft") 0.10f else 0.78f
        )
        // A visible key/marker on the shaft makes its rotation apparent from the front.
        drawRotatingBar(
            centerX = 0f, centerY = 0f, z = shaftZ + 0.018f,
            length = 0.25f, width = 0.035f,
            angleDegrees = motorRotationDegrees,
            red = 0.95f, green = 0.35f, blue = 0.08f
        )

        // Six front-cover bolts
        for (i in 0 until 6) {
            val angle = 2f * Math.PI.toFloat() * i / 6

            val boltX = cos(angle) * 0.68f
            val boltY = sin(angle) * 0.68f

            drawCylinder(
                boltX, boltY, 1.075f + frontOffset,
                0.045f, 0.055f,
                0.82f, 0.84f, 0.87f
            )
        }

        // Rear cover
        val rearSelected = selectedComponent == "Rear Cover"

        drawCylinder(
            0f, 0f, rearCoverZ, 0.78f, 0.16f,
            if (rearSelected) 0.95f else 0.35f,
            if (rearSelected) 0.65f else 0.43f,
            if (rearSelected) 0.15f else 0.50f
        )

        // Rear ventilation fan guard - dark backing
        drawCylinder(
            0f, 0f, rearGuardZ,
            0.62f, 0.045f,
            if (rearSelected) 0.75f else 0.12f,
            if (rearSelected) 0.42f else 0.16f,
            if (rearSelected) 0.12f else 0.20f
        )

        // Outer rim of ventilation guard
        drawCylinder(
            0f, 0f, rearGuardZ - 0.01f,
            0.65f, 0.055f,
            if (rearSelected) 1f else 0.65f,
            if (rearSelected) 0.65f else 0.68f,
            if (rearSelected) 0.15f else 0.72f
        )

        // Protective grille bars
        val grilleColorR = if (rearSelected) 1f else 0.78f
        val grilleColorG = if (rearSelected) 0.65f else 0.80f
        val grilleColorB = if (rearSelected) 0.15f else 0.84f

        // Vertical grille bar
        drawBox(
            0f, 0f, grilleZ,
            0.045f, 1.12f, 0.035f,
            grilleColorR, grilleColorG, grilleColorB
        )

        // Horizontal grille bar
        drawBox(
            0f, 0f, grilleZ - 0.001f,
            1.12f, 0.045f, 0.035f,
            grilleColorR, grilleColorG, grilleColorB
        )

        // Centre hub of ventilation fan
        drawCylinder(
            0f, 0f, hubZ,
            0.19f, 0.065f,
            if (rearSelected) 1f else 0.48f,
            if (rearSelected) 0.65f else 0.52f,
            if (rearSelected) 0.15f else 0.58f
        )
        // Four simple fan blades rotate with the shaft. They are easiest to see
        // when the user rotates the 3D model to its rear side.
        for (i in 0 until 4) {
            drawRotatingBar(
                centerX = 0f, centerY = 0f, z = hubZ - 0.045f,
                length = 0.48f, width = 0.105f,
                angleDegrees = motorRotationDegrees + i * 90f,
                red = 0.28f, green = 0.42f, blue = 0.58f
            )
        }

        // Mounting feet
        val footSelected = selectedComponent == "Mounting Feet"

        drawBox(
            -0.42f, feetY, 0f,
            0.32f, 0.22f, 1.65f,
            if (footSelected) 0.95f else 0.35f,
            if (footSelected) 0.65f else 0.39f,
            if (footSelected) 0.15f else 0.44f
        )

        drawBox(
            0.42f, feetY, 0f,
            0.32f, 0.22f, 1.65f,
            if (footSelected) 0.95f else 0.35f,
            if (footSelected) 0.65f else 0.39f,
            if (footSelected) 0.15f else 0.44f
        )
    }

    fun pickComponent(screenX: Float, screenY: Float): String? {
        val inverseMvp = FloatArray(16)

        if (!Matrix.invertM(inverseMvp, 0, mvp, 0)) {
            return null
        }

        val ndcX = (2f * screenX / surfaceWidth) - 1f
        val ndcY = 1f - (2f * screenY / surfaceHeight)

        val nearPoint = floatArrayOf(ndcX, ndcY, -1f, 1f)
        val farPoint = floatArrayOf(ndcX, ndcY, 1f, 1f)

        val nearWorld = FloatArray(4)
        val farWorld = FloatArray(4)

        Matrix.multiplyMV(nearWorld, 0, inverseMvp, 0, nearPoint, 0)
        Matrix.multiplyMV(farWorld, 0, inverseMvp, 0, farPoint, 0)

        for (i in 0..2) {
            nearWorld[i] /= nearWorld[3]
            farWorld[i] /= farWorld[3]
        }

        val origin = floatArrayOf(
            nearWorld[0], nearWorld[1], nearWorld[2]
        )

        val direction = floatArrayOf(
            farWorld[0] - nearWorld[0],
            farWorld[1] - nearWorld[1],
            farWorld[2] - nearWorld[2]
        )

        val length = sqrt(
            direction[0] * direction[0] +
                    direction[1] * direction[1] +
                    direction[2] * direction[2]
        )

        if (length == 0f) return null

        for (i in 0..2) {
            direction[i] /= length
        }

        fun amountForPick(component: String): Float {
            val selected = if (selectedComponent == component) explodedAmount else 0f
            return (explodeAllAmount + selected).coerceIn(0f, 1f)
        }

        val components = listOf(
            Component("Motor Shaft", 0f, 0f, 1.55f + 0.90f * amountForPick("Motor Shaft"), 0.30f),
            Component("Terminal Box", 0f, 0.92f + 0.55f * amountForPick("Terminal Box"), 0.10f, 0.48f),
            Component("Front Cover", 0f, 0f, 0.94f + 0.50f * amountForPick("Front Cover"), 0.82f),
            Component("Motor Housing", 0f, 0f, 0f, 0.90f),
            Component("Rear Cover", 0f, 0f, -1.08f - 0.60f * amountForPick("Rear Cover"), 0.78f),
            Component("Mounting Feet", 0f, -0.88f - 0.40f * amountForPick("Mounting Feet"), 0f, 0.70f)
        )

        var closestDistance = Float.MAX_VALUE
        var closestComponent: String? = null

        for (component in components) {
            val distance = raySphereIntersection(
                origin,
                direction,
                component.x,
                component.y,
                component.z,
                component.radius
            )

            if (distance != null && distance < closestDistance) {
                closestDistance = distance
                closestComponent = component.name
            }
        }

        return closestComponent
    }

    private data class Component(
        val name: String,
        val x: Float,
        val y: Float,
        val z: Float,
        val radius: Float
    )

    private fun raySphereIntersection(
        origin: FloatArray,
        direction: FloatArray,
        cx: Float,
        cy: Float,
        cz: Float,
        radius: Float
    ): Float? {

        val ox = origin[0] - cx
        val oy = origin[1] - cy
        val oz = origin[2] - cz

        val b = ox * direction[0] +
                oy * direction[1] +
                oz * direction[2]

        val c = ox * ox + oy * oy + oz * oz - radius * radius
        val discriminant = b * b - c

        if (discriminant < 0f) return null

        val t1 = -b - sqrt(discriminant)
        val t2 = -b + sqrt(discriminant)

        return when {
            t1 >= 0f -> t1
            t2 >= 0f -> t2
            else -> null
        }
    }


    /** Draws a flat rectangular bar rotated around the motor's Z axis. */
    private fun drawRotatingBar(
        centerX: Float,
        centerY: Float,
        z: Float,
        length: Float,
        width: Float,
        angleDegrees: Float,
        red: Float,
        green: Float,
        blue: Float
    ) {
        val radians = Math.toRadians(angleDegrees.toDouble())
        val c = cos(radians).toFloat()
        val si = sin(radians).toFloat()
        val halfL = length / 2f
        val halfW = width / 2f
        val corners = arrayOf(
            floatArrayOf(-halfL, -halfW),
            floatArrayOf( halfL, -halfW),
            floatArrayOf( halfL,  halfW),
            floatArrayOf(-halfL,  halfW)
        )
        val points = corners.map { point ->
            val x = point[0]
            val y = point[1]
            floatArrayOf(
                centerX + x * c - y * si,
                centerY + x * si + y * c,
                z
            )
        }
        val vertices = floatArrayOf(
            points[0][0], points[0][1], points[0][2],
            points[1][0], points[1][1], points[1][2],
            points[2][0], points[2][1], points[2][2],
            points[0][0], points[0][1], points[0][2],
            points[2][0], points[2][1], points[2][2],
            points[3][0], points[3][1], points[3][2]
        )
        val data = FloatArray(6 * 7)
        for (i in 0 until 6) {
            val src = i * 3
            val dst = i * 7
            data[dst] = vertices[src]
            data[dst + 1] = vertices[src + 1]
            data[dst + 2] = vertices[src + 2]
            data[dst + 3] = red
            data[dst + 4] = green
            data[dst + 5] = blue
            data[dst + 6] = 1f
        }
        drawVertices(data, 6)
    }

    private fun drawCylinder(
        x: Float, y: Float, z: Float,
        radius: Float, length: Float,
        r: Float, g: Float, b: Float
    ) {
        val vertices = ArrayList<Float>()
        val segments = 48

        fun vertex(px: Float, py: Float, pz: Float) {
            vertices.add(px)
            vertices.add(py)
            vertices.add(pz)
        }

        for (i in 0 until segments) {
            val a = 2f * Math.PI.toFloat() * i / segments
            val next = 2f * Math.PI.toFloat() * (i + 1) / segments

            val x1 = cos(a) * radius
            val y1 = sin(a) * radius
            val x2 = cos(next) * radius
            val y2 = sin(next) * radius

            vertex(x + x1, y + y1, z)
            vertex(x + x2, y + y2, z)
            vertex(x + x2, y + y2, z - length)

            vertex(x + x1, y + y1, z)
            vertex(x + x2, y + y2, z - length)
            vertex(x + x1, y + y1, z - length)

            vertex(x, y, z)
            vertex(x + x1, y + y1, z)
            vertex(x + x2, y + y2, z)

            vertex(x, y, z - length)
            vertex(x + x2, y + y2, z - length)
            vertex(x + x1, y + y1, z - length)
        }

        val data = FloatArray(vertices.size / 3 * 7)

        for (i in 0 until vertices.size / 3) {
            val p = i * 3
            val d = i * 7

            data[d] = vertices[p]
            data[d + 1] = vertices[p + 1]
            data[d + 2] = vertices[p + 2]
            data[d + 3] = r
            data[d + 4] = g
            data[d + 5] = b
            data[d + 6] = 1f
        }

        drawVertices(data, vertices.size / 3)
    }

    private fun drawBox(
        x: Float, y: Float, z: Float,
        width: Float, height: Float, length: Float,
        r: Float, g: Float, b: Float
    ) {
        val x1 = x - width / 2
        val x2 = x + width / 2
        val y1 = y - height / 2
        val y2 = y + height / 2
        val z1 = z - length / 2
        val z2 = z + length / 2

        val vertices = floatArrayOf(
            x1,y1,z2, x2,y1,z2, x2,y2,z2,
            x1,y1,z2, x2,y2,z2, x1,y2,z2,

            x2,y1,z1, x1,y1,z1, x1,y2,z1,
            x2,y1,z1, x1,y2,z1, x2,y2,z1,

            x1,y1,z1, x1,y1,z2, x1,y2,z2,
            x1,y1,z1, x1,y2,z2, x1,y2,z1,

            x2,y1,z2, x2,y1,z1, x2,y2,z1,
            x2,y1,z2, x2,y2,z1, x2,y2,z2,

            x1,y2,z2, x2,y2,z2, x2,y2,z1,
            x1,y2,z2, x2,y2,z1, x1,y2,z1,

            x1,y1,z1, x2,y1,z1, x2,y1,z2,
            x1,y1,z1, x2,y1,z2, x1,y1,z2
        )

        val data = FloatArray(vertices.size / 3 * 7)

        for (i in 0 until vertices.size / 3) {
            val p = i * 3
            val d = i * 7

            data[d] = vertices[p]
            data[d + 1] = vertices[p + 1]
            data[d + 2] = vertices[p + 2]
            data[d + 3] = r
            data[d + 4] = g
            data[d + 5] = b
            data[d + 6] = 1f
        }

        drawVertices(data, vertices.size / 3)
    }

    private fun drawVertices(data: FloatArray, count: Int) {
        val buffer = ByteBuffer
            .allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        buffer.put(data)
        buffer.position(0)

        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)

        GLES20.glEnableVertexAttribArray(positionHandle)

        GLES20.glVertexAttribPointer(
            positionHandle, 3, GLES20.GL_FLOAT,
            false, 28, buffer
        )

        buffer.position(3)
        GLES20.glEnableVertexAttribArray(colorHandle)

        GLES20.glVertexAttribPointer(
            colorHandle, 4, GLES20.GL_FLOAT,
            false, 28, buffer
        )

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)

        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(colorHandle)
    }

    private fun createProgram(vertex: String, fragment: String): Int {

        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)

            val status = IntArray(1)

            GLES20.glGetShaderiv(
                shader, GLES20.GL_COMPILE_STATUS, status, 0
            )

            if (status[0] == 0) {
                throw RuntimeException(GLES20.glGetShaderInfoLog(shader))
            }

            return shader
        }

        val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)

        val result = GLES20.glCreateProgram()

        GLES20.glAttachShader(result, vs)
        GLES20.glAttachShader(result, fs)
        GLES20.glLinkProgram(result)

        val status = IntArray(1)

        GLES20.glGetProgramiv(
            result, GLES20.GL_LINK_STATUS, status, 0
        )

        if (status[0] == 0) {
            throw RuntimeException(GLES20.glGetProgramInfoLog(result))
        }

        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)

        return result
    }
}
