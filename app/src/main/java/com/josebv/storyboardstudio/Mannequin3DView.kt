package com.josebv.storyboardstudio

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Transparent, input-pass-through 3D reference layer.
 *
 * The view deliberately does not consume touch events: drawing gestures continue to
 * reach DrawingView underneath it. Camera and pose are controlled from the floating
 * Android controls panel hosted by MainActivity.
 */
class Mannequin3DView(context: Context) : GLSurfaceView(context) {
    private val jointAngles = ConcurrentHashMap<String, Float>()
    private val mannequinRenderer = MannequinRenderer(jointAngles)

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderMediaOverlay(true)
        setRenderer(mannequinRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        preserveEGLContextOnPause = true
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    fun orbitCamera(deltaYaw: Float, deltaPitch: Float) {
        mannequinRenderer.orbitCamera(deltaYaw, deltaPitch)
        requestRender()
    }

    fun zoomCamera(factor: Float) {
        mannequinRenderer.zoomCamera(factor)
        requestRender()
    }

    fun resetCamera() {
        mannequinRenderer.resetCamera()
        requestRender()
    }

    fun setJointAngle(joint: String, angle: Float) {
        jointAngles[joint] = angle.coerceIn(-135f, 135f)
        requestRender()
    }

    fun jointAngle(joint: String): Float = jointAngles[joint] ?: 0f

    fun resetPose() {
        jointAngles.clear()
        requestRender()
    }

    private class MannequinRenderer(
        private val angles: ConcurrentHashMap<String, Float>
    ) : Renderer {
        @Volatile private var cameraYaw = -12f
        @Volatile private var cameraPitch = 3f
        @Volatile private var cameraDistance = 4.1f

        private var program = 0
        private var positionLocation = -1
        private var normalLocation = -1
        private var mvpLocation = -1
        private var modelLocation = -1
        private var colorLocation = -1
        private lateinit var sphere: Mesh
        private lateinit var cylinder: Mesh
        private val viewMatrix = FloatArray(16)
        private val projectionMatrix = FloatArray(16)
        private val viewProjectionMatrix = FloatArray(16)
        private val modelMatrix = FloatArray(16)
        private val mvpMatrix = FloatArray(16)

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            positionLocation = GLES20.glGetAttribLocation(program, "aPosition")
            normalLocation = GLES20.glGetAttribLocation(program, "aNormal")
            mvpLocation = GLES20.glGetUniformLocation(program, "uMvpMatrix")
            modelLocation = GLES20.glGetUniformLocation(program, "uModelMatrix")
            colorLocation = GLES20.glGetUniformLocation(program, "uColor")
            sphere = Mesh.createSphere()
            cylinder = Mesh.createCylinder()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            val safeHeight = max(1, height)
            Matrix.perspectiveM(
                projectionMatrix, 0, 34f,
                width.toFloat() / safeHeight.toFloat(), 0.08f, 50f
            )
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val yaw = Math.toRadians(cameraYaw.toDouble()).toFloat()
            val pitch = Math.toRadians(cameraPitch.toDouble()).toFloat()
            val horizontal = cameraDistance * cos(pitch)
            val eyeX = sin(yaw) * horizontal
            val eyeY = 0.10f + sin(pitch) * cameraDistance
            val eyeZ = cos(yaw) * horizontal

            Matrix.setLookAtM(
                viewMatrix, 0,
                eyeX, eyeY, eyeZ,
                0f, 0.02f, 0f,
                0f, 1f, 0f
            )
            Matrix.multiplyMM(viewProjectionMatrix, 0, projectionMatrix, 0, viewMatrix, 0)
            GLES20.glUseProgram(program)
            drawMannequin()
        }

        @Synchronized
        fun orbitCamera(deltaYaw: Float, deltaPitch: Float) {
            cameraYaw = ((cameraYaw + deltaYaw) % 360f)
            cameraPitch = (cameraPitch + deltaPitch).coerceIn(-65f, 65f)
        }

        @Synchronized
        fun zoomCamera(factor: Float) {
            cameraDistance = (cameraDistance * factor).coerceIn(2.7f, 8.5f)
        }

        @Synchronized
        fun resetCamera() {
            cameraYaw = -12f
            cameraPitch = 3f
            cameraDistance = 4.1f
        }

        private fun angle(name: String): Float = angles[name] ?: 0f

        private data class Point3(val x: Float, val y: Float, val z: Float)

        private fun limbEnd(start: Point3, length: Float, angle: Float, side: Float): Point3 {
            val radians = Math.toRadians(angle.toDouble()).toFloat()
            return Point3(
                start.x + sin(radians) * length * side,
                start.y - cos(radians) * length,
                start.z
            )
        }

        private fun drawMannequin() {
            val body = floatArrayOf(0.72f, 0.76f, 0.80f, 1f)
            val bodyLight = floatArrayOf(0.84f, 0.87f, 0.90f, 1f)
            val joint = floatArrayOf(0.48f, 0.54f, 0.60f, 1f)
            val dark = floatArrayOf(0.35f, 0.41f, 0.47f, 1f)

            // Torso and pelvis.
            drawSphere(0f, 0.34f, 0f, 0.235f, 0.365f, 0.145f, body)
            drawSphere(0f, -0.045f, 0f, 0.245f, 0.17f, 0.15f, body)
            drawSegment(Point3(0f, 0.66f, 0f), Point3(0f, 0.82f, 0f), 0.075f, joint)
            drawSphere(0f, 0.665f, 0f, 0.23f, 0.085f, 0.14f, bodyLight)

            // Head with a small neck pivot.
            val headAngle = angle("head")
            val headX = sin(Math.toRadians(headAngle.toDouble())).toFloat() * 0.11f
            val headY = 1.035f - (1f - cos(Math.toRadians(headAngle.toDouble())).toFloat()) * 0.08f
            drawSegment(Point3(0f, 0.80f, 0f), Point3(headX, headY - 0.12f, 0f), 0.055f, joint)
            drawSphere(headX, headY, 0f, 0.145f, 0.19f, 0.135f, bodyLight)
            drawSphere(headX, headY + 0.035f, 0.012f, 0.125f, 0.13f, 0.13f, body)

            // Arms. Each joint is independently adjustable from the right panel.
            for (side in listOf(-1f, 1f)) {
                val suffix = if (side < 0f) "L" else "R"
                val shoulder = Point3(side * 0.235f, 0.625f, 0f)
                val shoulderAngle = angle("shoulder$suffix")
                val elbowAngle = angle("elbow$suffix")
                val elbow = limbEnd(shoulder, 0.39f, shoulderAngle, side)
                val wrist = limbEnd(elbow, 0.34f, shoulderAngle + elbowAngle, side)
                val hand = limbEnd(wrist, 0.105f, shoulderAngle + elbowAngle, side)

                drawSphere(shoulder.x, shoulder.y, shoulder.z, 0.105f, 0.105f, 0.105f, joint)
                drawSegment(shoulder, elbow, 0.075f, body)
                drawSphere(elbow.x, elbow.y, elbow.z, 0.069f, 0.069f, 0.069f, joint)
                drawSegment(elbow, wrist, 0.061f, bodyLight)
                drawSphere(wrist.x, wrist.y, wrist.z, 0.052f, 0.052f, 0.052f, joint)
                drawSegment(wrist, hand, 0.052f, bodyLight)
                drawSphere(hand.x, hand.y, hand.z, 0.057f, 0.075f, 0.045f, dark)
            }

            // Legs. Hip controls swing the whole leg; knee controls bend the lower leg.
            for (side in listOf(-1f, 1f)) {
                val suffix = if (side < 0f) "L" else "R"
                val hip = Point3(side * 0.135f, -0.12f, 0f)
                val hipAngle = angle("hip$suffix")
                val kneeAngle = angle("knee$suffix")
                val knee = limbEnd(hip, 0.49f, hipAngle, side)
                val ankle = limbEnd(knee, 0.47f, hipAngle + kneeAngle, side)
                val toe = Point3(ankle.x + side * 0.025f, ankle.y - 0.06f, 0.09f)

                drawSphere(hip.x, hip.y, hip.z, 0.105f, 0.105f, 0.11f, joint)
                drawSegment(hip, knee, 0.095f, body)
                drawSphere(knee.x, knee.y, knee.z, 0.078f, 0.078f, 0.078f, joint)
                drawSegment(knee, ankle, 0.066f, bodyLight)
                drawSphere(ankle.x, ankle.y, ankle.z, 0.06f, 0.06f, 0.06f, joint)
                drawSegment(ankle, toe, 0.065f, dark)
                drawSphere(toe.x, toe.y, toe.z, 0.075f, 0.045f, 0.12f, body)
            }

            // Subtle centreline details help read the pose without adding clothing or texture.
            drawSphere(0f, 0.51f, 0.146f, 0.018f, 0.025f, 0.012f, joint)
            drawSphere(0f, 0.31f, 0.146f, 0.018f, 0.025f, 0.012f, joint)
        }

        private fun drawSphere(
            x: Float, y: Float, z: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, x, y, z)
            Matrix.scaleM(modelMatrix, 0, sx, sy, sz)
            drawMesh(sphere, color)
        }

        private fun drawSegment(
            start: Point3,
            end: Point3,
            radius: Float,
            color: FloatArray
        ) {
            val dx = end.x - start.x
            val dy = end.y - start.y
            val dz = end.z - start.z
            val length = sqrt(dx * dx + dy * dy + dz * dz)
            if (length <= 0.0001f) return

            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(
                modelMatrix, 0,
                (start.x + end.x) * 0.5f,
                (start.y + end.y) * 0.5f,
                (start.z + end.z) * 0.5f
            )

            val axisX = dz
            val axisZ = -dx
            val axisLength = sqrt(axisX * axisX + axisZ * axisZ)
            val dot = (dy / length).coerceIn(-1f, 1f)
            val rotation = Math.toDegrees(acos(dot).toDouble()).toFloat()
            if (axisLength > 0.0001f) {
                Matrix.rotateM(modelMatrix, 0, rotation, axisX, 0f, axisZ)
            } else if (dy < 0f) {
                Matrix.rotateM(modelMatrix, 0, 180f, 1f, 0f, 0f)
            }
            Matrix.scaleM(modelMatrix, 0, radius, length, radius)
            drawMesh(cylinder, color)
        }

        private fun drawMesh(mesh: Mesh, color: FloatArray) {
            Matrix.multiplyMM(mvpMatrix, 0, viewProjectionMatrix, 0, modelMatrix, 0)
            GLES20.glUniformMatrix4fv(mvpLocation, 1, false, mvpMatrix, 0)
            GLES20.glUniformMatrix4fv(modelLocation, 1, false, modelMatrix, 0)
            GLES20.glUniform4fv(colorLocation, 1, color, 0)
            mesh.draw(positionLocation, normalLocation)
        }

        private fun createProgram(vertexSource: String, fragmentSource: String): Int {
            val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
            val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
            val result = GLES20.glCreateProgram()
            GLES20.glAttachShader(result, vertex)
            GLES20.glAttachShader(result, fragment)
            GLES20.glLinkProgram(result)
            val status = IntArray(1)
            GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val error = GLES20.glGetProgramInfoLog(result)
                GLES20.glDeleteProgram(result)
                throw IllegalStateException("No se pudo iniciar el visor 3D: $error")
            }
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            return result
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val error = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Error del sombreado 3D: $error")
            }
            return shader
        }

        private companion object {
            private const val VERTEX_SHADER = """
                attribute vec3 aPosition;
                attribute vec3 aNormal;
                uniform mat4 uMvpMatrix;
                uniform mat4 uModelMatrix;
                varying vec3 vNormal;
                void main() {
                    vNormal = normalize(mat3(uModelMatrix) * aNormal);
                    gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
                }
            """

            private const val FRAGMENT_SHADER = """
                precision mediump float;
                uniform vec4 uColor;
                varying vec3 vNormal;
                void main() {
                    vec3 lightDirection = normalize(vec3(-0.35, 0.62, 0.72));
                    float diffuse = max(dot(normalize(vNormal), lightDirection), 0.0);
                    float shade = 0.30 + 0.70 * diffuse;
                    gl_FragColor = vec4(uColor.rgb * shade, uColor.a);
                }
            """
        }
    }

    private class Mesh(
        private val vertexBuffer: FloatBuffer,
        private val indexBuffer: ShortBuffer,
        private val indexCount: Int
    ) {
        fun draw(positionLocation: Int, normalLocation: Int) {
            vertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(positionLocation)
            GLES20.glVertexAttribPointer(
                positionLocation, 3, GLES20.GL_FLOAT, false, 6 * 4, vertexBuffer
            )
            vertexBuffer.position(3)
            GLES20.glEnableVertexAttribArray(normalLocation)
            GLES20.glVertexAttribPointer(
                normalLocation, 3, GLES20.GL_FLOAT, false, 6 * 4, vertexBuffer
            )
            vertexBuffer.position(0)
            indexBuffer.position(0)
            GLES20.glDrawElements(
                GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indexBuffer
            )
            GLES20.glDisableVertexAttribArray(positionLocation)
            GLES20.glDisableVertexAttribArray(normalLocation)
        }

        companion object {
            fun createSphere(): Mesh {
                val rows = 16
                val columns = 20
                val vertices = ArrayList<Float>()
                val indices = ArrayList<Short>()
                for (row in 0..rows) {
                    val v = row.toFloat() / rows
                    val latitude = (v - 0.5f) * Math.PI.toFloat()
                    val ring = cos(latitude)
                    val y = sin(latitude)
                    for (column in 0..columns) {
                        val u = column.toFloat() / columns
                        val longitude = u * (Math.PI * 2.0).toFloat()
                        val x = ring * cos(longitude)
                        val z = ring * sin(longitude)
                        vertices.add(x); vertices.add(y); vertices.add(z)
                        vertices.add(x); vertices.add(y); vertices.add(z)
                    }
                }
                for (row in 0 until rows) {
                    for (column in 0 until columns) {
                        val first = (row * (columns + 1) + column).toShort()
                        val second = (first.toInt() + columns + 1).toShort()
                        indices.add(first); indices.add(second); indices.add((first.toInt() + 1).toShort())
                        indices.add(second); indices.add((second.toInt() + 1).toShort()); indices.add((first.toInt() + 1).toShort())
                    }
                }
                return fromLists(vertices, indices)
            }

            fun createCylinder(): Mesh {
                val segments = 20
                val vertices = ArrayList<Float>()
                val indices = ArrayList<Short>()
                for (i in 0..segments) {
                    val angle = i.toFloat() / segments * (Math.PI * 2.0).toFloat()
                    val x = cos(angle)
                    val z = sin(angle)
                    vertices.add(x); vertices.add(-0.5f); vertices.add(z)
                    vertices.add(x); vertices.add(0f); vertices.add(z)
                    vertices.add(x); vertices.add(0.5f); vertices.add(z)
                    vertices.add(x); vertices.add(0f); vertices.add(z)
                }
                for (i in 0 until segments) {
                    val base = (i * 4).toShort()
                    val next = ((i + 1) * 4).toShort()
                    indices.add(base); indices.add((base.toInt() + 2).toShort()); indices.add(next)
                    indices.add(next); indices.add((base.toInt() + 2).toShort()); indices.add((next.toInt() + 2).toShort())
                }
                return fromLists(vertices, indices)
            }

            private fun fromLists(vertices: List<Float>, indices: List<Short>): Mesh {
                val vertexData = ByteBuffer.allocateDirect(vertices.size * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer()
                vertices.forEach { vertexData.put(it) }
                vertexData.position(0)
                val indexData = ByteBuffer.allocateDirect(indices.size * 2)
                    .order(ByteOrder.nativeOrder()).asShortBuffer()
                indices.forEach { indexData.put(it) }
                indexData.position(0)
                return Mesh(vertexData, indexData, indices.size)
            }
        }
    }
}
