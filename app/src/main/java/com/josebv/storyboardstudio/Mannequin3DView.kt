package com.josebv.storyboardstudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.opengl.Matrix
import android.os.Build
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight articulated 3D mannequin rendered into the normal Android view hierarchy.
 *
 * Unlike GLSurfaceView, this is not a separate Surface. Its transparent pixels reveal the
 * drawing canvas below it. Finger gestures manipulate the mannequin; stylus events are
 * deliberately passed through to DrawingView.
 */
class Mannequin3DView(context: Context) : View(context) {
    private data class Vec3(val x: Float, val y: Float, val z: Float)

    private data class Face(
        val depth: Float,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val x3: Float,
        val y3: Float,
        val color: Int
    )

    private data class JointHandle(
        val key: String,
        var point: Vec3,
        var screenX: Float = 0f,
        var screenY: Float = 0f,
        var visible: Boolean = false
    )

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val sphere = Mesh.createSphere()
    private val capsule = Mesh.createCapsule()
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val modelViewMatrix = FloatArray(16)
    private val cameraPoint = FloatArray(4)
    private val transformPoint = FloatArray(4)

    private val faces = ArrayList<Face>(9000)
    private var batchVertices = FloatArray(0)
    private var batchColors = IntArray(0)
    private val jointHandles = linkedMapOf<String, JointHandle>()
    private val jointAngles = HashMap<String, Float>()
    private val jointDepthAngles = HashMap<String, Float>()

    private var cameraYaw = -18f
    private var cameraPitch = 5f
    private var cameraDistance = 3.55f
    private var targetX = 0f
    private var targetY = 0.04f
    private var targetZ = 0f
    private var focalLength = 1f

    private var activeJoint: String? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var previousPointerDistance = 0f
    private var previousPointerCenterX = 0f
    private var previousPointerCenterY = 0f
    private var multiTouchActive = false

    private var lastTapUptime = 0L
    private val cameraFovRadians = Math.toRadians(38.0).toFloat()
    private val modelTint = Color.rgb(192, 199, 205)
    private val modelLight = Color.rgb(218, 223, 228)
    private val modelShade = Color.rgb(164, 173, 182)
    private val jointTint = Color.rgb(141, 151, 161)
    private val selectedTint = Color.rgb(255, 188, 74)

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        isFocusable = false
        setWillNotDraw(false)
        jointAngles["head"] = 0f
        jointAngles["shoulderL"] = 0f
        jointAngles["elbowL"] = 0f
        jointAngles["shoulderR"] = 0f
        jointAngles["elbowR"] = 0f
        jointAngles["hipL"] = 0f
        jointAngles["kneeL"] = 0f
        jointAngles["hipR"] = 0f
        jointAngles["kneeR"] = 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        faces.clear()
        jointHandles.values.forEach { it.visible = false }
        focalLength = (height * 0.5f) / max(0.25f, kotlin.math.tan(cameraFovRadians * 0.5f))

        updateCameraMatrix()
        buildHumanModel()
        faces.sortByDescending { it.depth }

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        if (Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated) {
            drawFacesBatched(canvas)
        } else {
            faces.forEach { face ->
                paint.color = face.color
                val path = Path().apply {
                    moveTo(face.x1, face.y1)
                    lineTo(face.x2, face.y2)
                    lineTo(face.x3, face.y3)
                    close()
                }
                canvas.drawPath(path, paint)
            }
        }
        drawJointHandles(canvas)
        drawGestureHint(canvas)
        canvas.restore()
    }

    private fun updateCameraMatrix() {
        val yaw = Math.toRadians(cameraYaw.toDouble()).toFloat()
        val pitch = Math.toRadians(cameraPitch.toDouble()).toFloat()
        val horizontal = cameraDistance * cos(pitch)
        val eyeX = targetX + sin(yaw) * horizontal
        val eyeY = targetY + sin(pitch) * cameraDistance
        val eyeZ = targetZ + cos(yaw) * horizontal

        Matrix.setLookAtM(
            viewMatrix, 0,
            eyeX, eyeY, eyeZ,
            targetX, targetY, targetZ,
            0f, 1f, 0f
        )
    }

    private fun angle(key: String): Float = jointAngles[key] ?: 0f

    private fun rememberJoint(key: String, point: Vec3) {
        val handle = jointHandles.getOrPut(key) { JointHandle(key, point) }
        handle.point = point
        val screen = project(point)
        handle.visible = screen != null
        if (screen != null) {
            handle.screenX = screen.first
            handle.screenY = screen.second
        }
    }

    private fun buildHumanModel() {
        val skin = modelTint
        val light = modelLight
        val shadow = modelShade
        val joints = jointTint

        // Main body mass: overlapping smooth forms create a continuous human silhouette.
        drawEllipsoid(Vec3(0f, 0.56f, 0f), 0.315f, 0.285f, 0.175f, light, 0f)
        drawEllipsoid(Vec3(0f, 0.37f, 0f), 0.285f, 0.255f, 0.155f, skin, 0f)
        drawEllipsoid(Vec3(0f, 0.145f, 0f), 0.225f, 0.245f, 0.145f, skin, 0f)
        drawEllipsoid(Vec3(0f, -0.075f, 0f), 0.295f, 0.195f, 0.18f, shadow, 0f)
        drawEllipsoid(Vec3(0f, -0.055f, 0.025f), 0.275f, 0.17f, 0.175f, skin, 0f)

        // Subtle pectoral masses and shoulder caps help the figure read as a mannequin.
        drawEllipsoid(Vec3(-0.145f, 0.58f, 0.115f), 0.165f, 0.135f, 0.075f, skin, -5f)
        drawEllipsoid(Vec3(0.145f, 0.58f, 0.115f), 0.165f, 0.135f, 0.075f, skin, 5f)

        // Neck, jaw and head.
        drawSegment(Vec3(0f, 0.745f, 0f), Vec3(0f, 0.91f, 0f), 0.09f, 0.085f, skin)
        val headRadians = Math.toRadians(angle("head").toDouble()).toFloat()
        val headOffsetX = sin(headRadians) * 0.075f
        val headOffsetY = (cos(headRadians) - 1f) * 0.055f
        drawEllipsoid(Vec3(headOffsetX, 1.045f + headOffsetY, 0f), 0.15f, 0.195f, 0.137f, light, angle("head"))
        drawEllipsoid(Vec3(headOffsetX, 0.963f + headOffsetY, 0.012f), 0.125f, 0.105f, 0.126f, skin, angle("head"))
        drawEllipsoid(Vec3(-0.151f, 1.025f, 0f), 0.027f, 0.057f, 0.037f, shadow, angle("head"))
        drawEllipsoid(Vec3(0.151f, 1.025f, 0f), 0.027f, 0.057f, 0.037f, shadow, angle("head"))

        val headPivot = Vec3(0f, 0.89f, 0f)
        rememberJoint("head", headPivot)

        // Arms: shoulder and elbow angles are articulated independently.
        for (side in listOf(-1f, 1f)) {
            val suffix = if (side < 0f) "L" else "R"
            val shoulder = Vec3(side * 0.315f, 0.69f, 0f)
            val shoulderAngle = angle("shoulder$suffix")
            val elbowAngle = angle("elbow$suffix")
            val shoulderDepth = depthAngle("shoulder$suffix")
            val elbowDepth = depthAngle("elbow$suffix")
            val elbow = limbEnd3D(shoulder, 0.385f, shoulderAngle, shoulderDepth, side)
            val wrist = limbEnd3D(elbow, 0.335f, shoulderAngle + elbowAngle,
                shoulderDepth + elbowDepth, side)
            val palm = limbEnd3D(wrist, 0.105f, shoulderAngle + elbowAngle,
                shoulderDepth + elbowDepth, side)

            drawEllipsoid(shoulder, 0.135f, 0.145f, 0.13f, light, shoulderAngle)
            drawSegment(shoulder, elbow, 0.112f, 0.087f, skin)
            drawEllipsoid(elbow, 0.078f, 0.078f, 0.078f, joints, 0f)
            drawSegment(elbow, wrist, 0.086f, 0.057f, light)
            drawEllipsoid(wrist, 0.057f, 0.06f, 0.058f, joints, 0f)
            drawSegment(wrist, palm, 0.059f, 0.052f, skin)
            drawEllipsoid(palm, 0.078f, 0.105f, 0.052f, shadow, shoulderAngle + elbowAngle)

            // Four fingers and a thumb give the hand a recognizably human shape.
            val fingerLengths = floatArrayOf(0.108f, 0.13f, 0.125f, 0.103f)
            for (finger in 0..3) {
                val spread = (finger - 1.5f) * 0.034f
                val start = Vec3(palm.x + spread, palm.y - 0.055f, palm.z + 0.008f)
                val end = Vec3(start.x + spread * 0.08f, start.y - fingerLengths[finger], start.z + 0.004f)
                drawSegment(start, end, 0.021f, 0.014f, skin)
                drawEllipsoid(end, 0.015f, 0.022f, 0.016f, light, 0f)
            }
            val thumbStart = Vec3(palm.x + side * 0.055f, palm.y + 0.01f, palm.z + 0.025f)
            val thumbEnd = Vec3(thumbStart.x + side * 0.075f, thumbStart.y - 0.075f, thumbStart.z + 0.015f)
            drawSegment(thumbStart, thumbEnd, 0.026f, 0.018f, light)

            rememberJoint("shoulder$suffix", shoulder)
            rememberJoint("elbow$suffix", elbow)
        }

        // Legs: broad thighs, defined knees, tapered calves, ankles and feet.
        for (side in listOf(-1f, 1f)) {
            val suffix = if (side < 0f) "L" else "R"
            val hip = Vec3(side * 0.145f, -0.105f, 0f)
            val hipAngle = angle("hip$suffix")
            val kneeAngle = angle("knee$suffix")
            val hipDepth = depthAngle("hip$suffix")
            val kneeDepth = depthAngle("knee$suffix")
            val knee = limbEnd3D(hip, 0.495f, hipAngle, hipDepth, 1f)
            val ankle = limbEnd3D(knee, 0.47f, hipAngle + kneeAngle, hipDepth + kneeDepth, 1f)
            val footCenter = Vec3(ankle.x, ankle.y - 0.052f, ankle.z + 0.085f)

            drawEllipsoid(hip, 0.15f, 0.14f, 0.14f, joints, 0f)
            drawSegment(hip, knee, 0.145f, 0.105f, skin)
            drawEllipsoid(knee, 0.091f, 0.09f, 0.095f, light, 0f)
            drawEllipsoid(Vec3(knee.x, knee.y, knee.z + 0.055f), 0.067f, 0.074f, 0.05f, shadow, 0f)
            drawSegment(knee, ankle, 0.105f, 0.063f, light)
            drawEllipsoid(ankle, 0.065f, 0.065f, 0.067f, joints, 0f)
            drawEllipsoid(footCenter, 0.09f, 0.075f, 0.19f, shadow, 0f)
            drawEllipsoid(Vec3(footCenter.x, footCenter.y - 0.012f, footCenter.z + 0.105f),
                0.087f, 0.052f, 0.105f, skin, 0f)

            rememberJoint("hip$suffix", hip)
            rememberJoint("knee$suffix", knee)
        }
    }

    private fun depthAngle(key: String): Float = jointDepthAngles[key] ?: 0f

    private fun limbEnd3D(
        start: Vec3,
        length: Float,
        angleZ: Float,
        angleX: Float,
        side: Float
    ): Vec3 {
        val zRadians = Math.toRadians(angleZ.toDouble()).toFloat()
        val xRadians = Math.toRadians(angleX.toDouble()).toFloat()
        val planarLength = cos(xRadians) * length
        return Vec3(
            start.x + side * sin(zRadians) * planarLength,
            start.y - cos(zRadians) * planarLength,
            start.z - sin(xRadians) * length
        )
    }

    private fun drawEllipsoid(center: Vec3, sx: Float, sy: Float, sz: Float, color: Int, rotateZ: Float) {
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, center.x, center.y, center.z)
        if (abs(rotateZ) > 0.01f) Matrix.rotateM(modelMatrix, 0, rotateZ, 0f, 0f, 1f)
        Matrix.scaleM(modelMatrix, 0, sx, sy, sz)
        addMeshFaces(sphere, color)
    }

    private fun drawSegment(start: Vec3, end: Vec3, radiusStart: Float, radiusEnd: Float, color: Int) {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val dz = end.z - start.z
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (length < 0.0001f) return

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
        val maximumRadius = max(radiusStart, radiusEnd)
        Matrix.scaleM(modelMatrix, 0, maximumRadius, length + radiusStart + radiusEnd, maximumRadius)
        addMeshFaces(
            capsule, color,
            radiusStart / maximumRadius,
            radiusEnd / maximumRadius
        )
    }

    private fun addMeshFaces(
        mesh: Mesh,
        color: Int,
        startTaper: Float = 1f,
        endTaper: Float = startTaper
    ) {
        Matrix.multiplyMM(modelViewMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        val v = mesh.vertices
        val indices = mesh.indices
        val transformedX = FloatArray(v.size / 6)
        val transformedY = FloatArray(v.size / 6)
        val transformedZ = FloatArray(v.size / 6)
        for (vertexIndex in transformedX.indices) {
            val offset = vertexIndex * 6
            val along = (v[offset + 1] + 0.5f).coerceIn(0f, 1f)
            val radialScale = startTaper + (endTaper - startTaper) * along
            transformPoint[0] = v[offset] * radialScale
            transformPoint[1] = v[offset + 1]
            transformPoint[2] = v[offset + 2] * radialScale
            transformPoint[3] = 1f
            Matrix.multiplyMV(cameraPoint, 0, modelViewMatrix, 0, transformPoint, 0)
            transformedX[vertexIndex] = cameraPoint[0]
            transformedY[vertexIndex] = cameraPoint[1]
            transformedZ[vertexIndex] = cameraPoint[2]
        }

        val lightX = -0.34f
        val lightY = 0.72f
        val lightZ = 0.61f
        var index = 0
        while (index + 2 < indices.size) {
            val ia = indices[index]
            val ib = indices[index + 1]
            val ic = indices[index + 2]
            index += 3

            val ax = transformedX[ia]; val ay = transformedY[ia]; val az = transformedZ[ia]
            val bx = transformedX[ib]; val by = transformedY[ib]; val bz = transformedZ[ib]
            val cx = transformedX[ic]; val cy = transformedY[ic]; val cz = transformedZ[ic]
            val depthA = -az
            val depthB = -bz
            val depthC = -cz
            if (depthA <= 0.08f || depthB <= 0.08f || depthC <= 0.08f) continue

            val abx = bx - ax; val aby = by - ay; val abz = bz - az
            val acx = cx - ax; val acy = cy - ay; val acz = cz - az
            var nx = aby * acz - abz * acy
            var ny = abz * acx - abx * acz
            var nz = abx * acy - aby * acx
            val normalLength = sqrt(nx * nx + ny * ny + nz * nz)
            if (normalLength < 0.000001f) continue
            nx /= normalLength; ny /= normalLength; nz /= normalLength

            // Double-sided lighting is intentional: it keeps a smooth silhouette from
            // disappearing when a low-poly triangle's winding faces away from the camera.
            val diffuse = abs(nx * lightX + ny * lightY + nz * lightZ).coerceIn(0f, 1f)
            val shade = (0.43f + diffuse * 0.57f).coerceIn(0.38f, 1f)
            val faceColor = shadeColor(color, shade)

            val screenA = projectCamera(ax, ay, az) ?: continue
            val screenB = projectCamera(bx, by, bz) ?: continue
            val screenC = projectCamera(cx, cy, cz) ?: continue

            faces.add(
                Face(
                    (depthA + depthB + depthC) / 3f,
                    screenA.first, screenA.second,
                    screenB.first, screenB.second,
                    screenC.first, screenC.second,
                    faceColor
                )
            )
        }
    }

    private fun drawFacesBatched(canvas: Canvas) {
        val triangleCount = faces.size
        val vertexCount = triangleCount * 3
        val floatCount = vertexCount * 2
        if (batchVertices.size < floatCount) batchVertices = FloatArray(floatCount)
        if (batchColors.size < vertexCount) batchColors = IntArray(vertexCount)

        var v = 0
        var colorIndex = 0
        faces.forEach { face ->
            batchVertices[v++] = face.x1
            batchVertices[v++] = face.y1
            batchVertices[v++] = face.x2
            batchVertices[v++] = face.y2
            batchVertices[v++] = face.x3
            batchVertices[v++] = face.y3
            batchColors[colorIndex++] = face.color
            batchColors[colorIndex++] = face.color
            batchColors[colorIndex++] = face.color
        }

        paint.color = Color.WHITE
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES,
            vertexCount,
            batchVertices,
            0,
            null,
            0,
            batchColors,
            0,
            null,
            0,
            0,
            paint
        )
    }

    private fun shadeColor(color: Int, shade: Float): Int = Color.rgb(
        (Color.red(color) * shade).toInt().coerceIn(0, 255),
        (Color.green(color) * shade).toInt().coerceIn(0, 255),
        (Color.blue(color) * shade).toInt().coerceIn(0, 255)
    )

    private fun project(point: Vec3): Pair<Float, Float>? {
        transformPoint[0] = point.x
        transformPoint[1] = point.y
        transformPoint[2] = point.z
        transformPoint[3] = 1f
        Matrix.multiplyMV(cameraPoint, 0, viewMatrix, 0, transformPoint, 0)
        return projectCamera(cameraPoint[0], cameraPoint[1], cameraPoint[2])
    }

    private fun projectCamera(x: Float, y: Float, z: Float): Pair<Float, Float>? {
        val depth = -z
        if (depth <= 0.08f) return null
        val screenX = width * 0.5f + x * focalLength / depth
        val screenY = height * 0.5f - (y - targetY * 0f) * focalLength / depth
        return Pair(screenX, screenY)
    }

    private fun drawJointHandles(canvas: Canvas) {
        val radius = 5.5f * density
        val ringRadius = 11f * density
        jointHandles.values.forEach { handle ->
            if (!handle.visible) return@forEach
            val selected = handle.key == activeJoint
            paint.style = Paint.Style.FILL
            paint.color = if (selected) selectedTint else Color.argb(185, 222, 229, 235)
            canvas.drawCircle(handle.screenX, handle.screenY, if (selected) radius + 1.5f * density else radius, paint)
            if (selected) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f * density
                paint.color = selectedTint
                canvas.drawCircle(handle.screenX, handle.screenY, ringRadius, paint)
            }
        }
        paint.style = Paint.Style.FILL
    }

    private fun drawGestureHint(canvas: Canvas) {
        if (activeJoint != null) return
        val text = "Arrastra una articulación para posar · arrastra fuera para girar · pellizca para acercar"
        paint.color = Color.argb(155, 35, 42, 50)
        paint.textSize = 10f * density
        paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        val textWidth = paint.measureText(text)
        val left = max(8f * density, width * 0.5f - textWidth * 0.5f)
        val top = height - 18f * density
        paint.color = Color.argb(120, 20, 24, 30)
        canvas.drawRoundRect(
            left - 8f * density, top - 13f * density,
            min(width - 6f * density, left + textWidth + 8f * density), top + 5f * density,
            7f * density, 7f * density, paint
        )
        paint.color = Color.argb(220, 242, 245, 248)
        canvas.drawText(text, left, top, paint)
    }

    private fun hitJoint(x: Float, y: Float): String? {
        val radius = 34f * density
        var best: String? = null
        var bestDistance = radius * radius
        jointHandles.values.forEach { handle ->
            if (!handle.visible) return@forEach
            val dx = x - handle.screenX
            val dy = y - handle.screenY
            val distance = dx * dx + dy * dy
            if (distance < bestDistance) {
                bestDistance = distance
                best = handle.key
            }
        }
        return best
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex.coerceIn(0, max(0, event.pointerCount - 1))
        val toolType = if (event.pointerCount > 0) event.getToolType(actionIndex) else MotionEvent.TOOL_TYPE_UNKNOWN

        // The S Pen must continue directly to the drawing view below this transparent view.
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouchActive = false
                activeJoint = hitJoint(event.x, event.y)
                lastTouchX = event.x
                lastTouchY = event.y
                if (activeJoint == null) {
                    val now = event.eventTime
                    if (now - lastTapUptime < 280L) resetCamera()
                    lastTapUptime = now
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouchActive = true
                activeJoint = null
                if (event.pointerCount >= 2) {
                    previousPointerDistance = pointerDistance(event)
                    previousPointerCenterX = (event.getX(0) + event.getX(1)) * 0.5f
                    previousPointerCenterY = (event.getY(0) + event.getY(1)) * 0.5f
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val currentDistance = pointerDistance(event)
                    if (previousPointerDistance > 1f && currentDistance > 1f) {
                        cameraDistance = (cameraDistance * previousPointerDistance / currentDistance).coerceIn(2.1f, 7.0f)
                    }
                    val centerX = (event.getX(0) + event.getX(1)) * 0.5f
                    val centerY = (event.getY(0) + event.getY(1)) * 0.5f
                    val deltaX = centerX - previousPointerCenterX
                    val deltaY = centerY - previousPointerCenterY
                    val worldPerPixel = cameraDistance / max(1f, focalLength)
                    targetX -= deltaX * worldPerPixel
                    targetY += deltaY * worldPerPixel
                    previousPointerDistance = currentDistance
                    previousPointerCenterX = centerX
                    previousPointerCenterY = centerY
                    multiTouchActive = true
                } else if (!multiTouchActive) {
                    val deltaX = event.x - lastTouchX
                    val deltaY = event.y - lastTouchY
                    val joint = activeJoint
                    if (joint != null) {
                        val planarChange = deltaX * 0.72f
                        val depthChange = -deltaY * 0.72f
                        jointAngles[joint] = (angle(joint) + planarChange).coerceIn(-125f, 125f)
                        jointDepthAngles[joint] =
                            (depthAngle(joint) + depthChange).coerceIn(-100f, 100f)
                    } else {
                        cameraYaw = (cameraYaw + deltaX * 0.58f) % 360f
                        cameraPitch = (cameraPitch + deltaY * 0.48f).coerceIn(-65f, 65f)
                    }
                    lastTouchX = event.x
                    lastTouchY = event.y
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                multiTouchActive = false
                activeJoint = null
                val remainingIndex = if (event.actionIndex == 0) 1 else 0
                if (remainingIndex < event.pointerCount) {
                    lastTouchX = event.getX(remainingIndex)
                    lastTouchY = event.getY(remainingIndex)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeJoint = null
                multiTouchActive = false
                invalidate()
                return true
            }
        }
        return true
    }

    private fun pointerDistance(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return sqrt(dx * dx + dy * dy)
    }

    fun resetCamera() {
        cameraYaw = -18f
        cameraPitch = 5f
        cameraDistance = 3.55f
        targetX = 0f
        targetY = 0.04f
        targetZ = 0f
        invalidate()
    }

    private data class Mesh(
        val vertices: FloatArray,
        val indices: IntArray
    ) {
        companion object {
            fun createSphere(): Mesh {
                val rows = 8
                val columns = 12
                val vertices = ArrayList<Float>((rows + 1) * (columns + 1) * 6)
                val indices = ArrayList<Int>(rows * columns * 6)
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
                        val first = row * (columns + 1) + column
                        val second = first + columns + 1
                        indices.add(first); indices.add(second); indices.add(first + 1)
                        indices.add(second); indices.add(second + 1); indices.add(first + 1)
                    }
                }
                return Mesh(vertices.toFloatArray(), indices.toIntArray())
            }

            fun createCapsule(): Mesh {
                val profiles = floatArrayOf(0.04f, 0.52f, 0.82f, 1.0f, 0.94f, 0.74f, 0.42f, 0.04f)
                val rows = profiles.size
                val columns = 10
                val vertices = ArrayList<Float>(rows * (columns + 1) * 6)
                val indices = ArrayList<Int>((rows - 1) * columns * 6)
                for (row in 0 until rows) {
                    val y = -0.5f + row.toFloat() / (rows - 1) * 1f
                    val radius = profiles[row]
                    for (column in 0..columns) {
                        val angle = column.toFloat() / columns * (Math.PI * 2.0).toFloat()
                        val x = cos(angle) * radius
                        val z = sin(angle) * radius
                        vertices.add(x); vertices.add(y); vertices.add(z)
                        vertices.add(x); vertices.add(0f); vertices.add(z)
                    }
                }
                for (row in 0 until rows - 1) {
                    for (column in 0 until columns) {
                        val first = row * (columns + 1) + column
                        val second = first + columns + 1
                        indices.add(first); indices.add(first + 1); indices.add(second)
                        indices.add(first + 1); indices.add(second + 1); indices.add(second)
                    }
                }
                return Mesh(vertices.toFloatArray(), indices.toIntArray())
            }
        }
    }
}
