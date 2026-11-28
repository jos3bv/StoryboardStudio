package com.josebv.storyboardstudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.opengl.Matrix
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Articulated mannequin rendered into the normal Android view hierarchy.
 * The view stays transparent so the drawing canvas remains visible underneath.
 */
class Mannequin3DView(context: Context) : View(context) {
    private data class Vec3(val x: Float, val y: Float, val z: Float)
    private data class JointRotation(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f)
    private data class Face(
        val x1: Float, val y1: Float, val invZ1: Float,
        val x2: Float, val y2: Float, val invZ2: Float,
        val x3: Float, val y3: Float, val invZ3: Float,
        val color: Int
    )
    private data class JointHandle(
        val key: String,
        var point: Vec3,
        var screenX: Float = 0f,
        var screenY: Float = 0f,
        var visible: Boolean = false
    )
    private data class BonePose(val position: Vec3, val rotation: JointRotation)
    private data class GizmoPoint(val x: Float, val y: Float)

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sphere = Mesh.createSphere()
    private val capsule = Mesh.createCapsule()
    private val bodyMesh = Mesh.createBody()
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val modelViewMatrix = FloatArray(16)
    private val cameraPoint = FloatArray(4)
    private val transformPoint = FloatArray(4)
    private val faces = ArrayList<Face>(22000)
    private var depthBuffer = FloatArray(0)
    private var colorBuffer = IntArray(0)
    private var transformedX = FloatArray(0)
    private var transformedY = FloatArray(0)
    private var transformedZ = FloatArray(0)
    private var depthBitmap: Bitmap? = null
    private var depthBitmapWidth = 0
    private var depthBitmapHeight = 0
    private val depthBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val depthBitmapRect = RectF()
    private val rasterScale = 1.0f
    private val jointHandles = linkedMapOf<String, JointHandle>()
    private val jointRotations = HashMap<String, JointRotation>()
    private val boneSpecs = XBotRig.bones.associateBy { it.name }
    // The full FBX hierarchy still drives the shape, but only these principal joints
    // receive visible/selectable handles. Fingers pivot at their base, not every phalanx.
    private val controllerBoneNames = setOf(
        "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
        "RightShoulder", "RightArm", "RightForeArm", "RightHand",
        "LeftShoulder", "LeftArm", "LeftForeArm", "LeftHand",
        "RightHandThumb1", "RightHandIndex1", "RightHandMiddle1",
        "RightHandRing1", "RightHandPinky1",
        "LeftHandThumb1", "LeftHandIndex1", "LeftHandMiddle1",
        "LeftHandRing1", "LeftHandPinky1",
        "RightUpLeg", "RightLeg", "RightFoot",
        "LeftUpLeg", "LeftLeg", "LeftFoot"
    )
    private val bonePose = HashMap<String, BonePose>()
    private val gizmoRings = HashMap<Char, List<GizmoPoint>>()
    private val skinnedBodyMesh = Mesh(FloatArray(bodyMesh.vertices.size), bodyMesh.indices)

    private var cameraYaw = -18f
    private var cameraPitch = 5f
    private var cameraDistance = 3.65f
    private var targetX = 0f
    private var targetY = 0.91f
    private var targetZ = 0f
    private var focalLength = 1f

    private var selectedJoint: String? = null
    private var activeJoint: String? = null
    private var activeControlAxis: Char? = null
    private var gizmoCenterX = 0f
    private var gizmoCenterY = 0f
    private var lastGizmoPointerAngle = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var previousPointerDistance = 0f
    private var previousPointerCenterX = 0f
    private var previousPointerCenterY = 0f
    private var multiTouchActive = false
    private var lastTapUptime = 0L
    private var stylusManipulationEnabled = false

    private val cameraFovRadians = Math.toRadians(38.0).toFloat()
    // Neutral lead-gray materials with subtle light and shadow variation.
    private val modelTint = Color.rgb(142, 147, 154)
    private val modelLight = Color.rgb(181, 185, 192)
    private val modelShade = Color.rgb(94, 100, 108)
    private val jointTint = Color.rgb(65, 70, 78)
    private val selectedTint = Color.rgb(255, 183, 65)
    private val axisXColor = Color.rgb(235, 91, 87)
    private val axisYColor = Color.rgb(96, 206, 131)
    private val axisZColor = Color.rgb(91, 157, 245)

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        isFocusable = false
        setWillNotDraw(false)
        XBotRig.bones.forEach { spec ->
            jointRotations[spec.name] = JointRotation()
            if (spec.name in controllerBoneNames) {
                jointHandles[spec.name] = JointHandle(spec.name, Vec3(spec.x, spec.y, spec.z))
            }
        }
    }

    fun setStylusManipulationEnabled(enabled: Boolean) {
        stylusManipulationEnabled = enabled
        if (!enabled) {
            activeJoint = null
            activeControlAxis = null
        }
    }

    fun isStylusManipulationEnabled(): Boolean = stylusManipulationEnabled

    fun clearJointSelection() {
        selectedJoint = null
        activeJoint = null
        activeControlAxis = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        depthBitmap?.let { if (!it.isRecycled) it.recycle() }
        depthBitmap = null
        depthBitmapWidth = 0
        depthBitmapHeight = 0
        colorBuffer = IntArray(0)
        depthBuffer = FloatArray(0)
        transformedX = FloatArray(0)
        transformedY = FloatArray(0)
        transformedZ = FloatArray(0)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        faces.clear()
        jointHandles.values.forEach { it.visible = false }
        focalLength = (height * 0.5f) / max(0.25f, kotlin.math.tan(cameraFovRadians * 0.5f))
        updateCameraMatrix()
        buildHumanModel()

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        drawDepthBufferedFaces(canvas)
        drawJointHandles(canvas)
        drawRotationGizmo(canvas)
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

    private fun rotation(key: String): JointRotation = jointRotations[key] ?: JointRotation()

    private fun combined(first: JointRotation, second: JointRotation): JointRotation =
        JointRotation(first.x + second.x, first.y + second.y, first.z + second.z)

    private fun rotateVector(vector: Vec3, rotation: JointRotation): Vec3 {
        val rx = Math.toRadians(rotation.x.toDouble()).toFloat()
        val ry = Math.toRadians(rotation.y.toDouble()).toFloat()
        val rz = Math.toRadians(rotation.z.toDouble()).toFloat()

        val cy = cos(rx); val sy = sin(rx)
        val y1 = vector.y * cy - vector.z * sy
        val z1 = vector.y * sy + vector.z * cy

        val cp = cos(ry); val sp = sin(ry)
        val x2 = vector.x * cp + z1 * sp
        val z2 = -vector.x * sp + z1 * cp

        val cz = cos(rz); val sz = sin(rz)
        val x3 = x2 * cz - y1 * sz
        val y3 = x2 * sz + y1 * cz
        return Vec3(x3, y3, z2)
    }

    private fun add(first: Vec3, second: Vec3): Vec3 =
        Vec3(first.x + second.x, first.y + second.y, first.z + second.z)

    private fun limbEnd(start: Vec3, length: Float, rotation: JointRotation): Vec3 {
        val direction = rotateVector(Vec3(0f, -length, 0f), rotation)
        return add(start, direction)
    }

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

    /**
     * Builds the lightweight gray mannequin from the supplied X Bot bind pose.
     * The FBX is used only as a source of proportions and the 65-bone hierarchy:
     * no FBX geometry, textures or runtime loader are included in the application.
     */
    private fun buildHumanModel() {
        buildBonePose()

        // The torso is a low-poly loft sampled from the X Bot body silhouette.
        // Vertex skinning is blended over the four spine/hip pivots.
        Matrix.setIdentityM(modelMatrix, 0)
        addSkinnedBodyFaces(modelTint)

        val spine2 = bonePosition("Spine2")
        val neck = bonePosition("Neck")
        val head = bonePosition("Head")
        drawSegment(spine2, neck, 0.062f, 0.052f, modelShade)
        drawSegment(neck, head, 0.052f, 0.052f, modelTint)

        val headRotation = rotation("Head")
        val headCenter = add(head, rotateVector(Vec3(0f, 0.072f, 0f), headRotation))
        drawEllipsoid(headCenter, 0.088f, 0.116f, 0.103f, modelLight,
            headRotation.x, headRotation.y, headRotation.z)
        val jawCenter = add(head, rotateVector(Vec3(0f, -0.035f, 0.012f), headRotation))
        drawEllipsoid(jawCenter, 0.071f, 0.052f, 0.082f, modelTint,
            headRotation.x, headRotation.y, headRotation.z)

        // Keep the complete limb and finger geometry, but expose only principal controls:
        // pelvis, three spine sections, neck/head, arm chains, finger bases and leg/foot.
        XBotRig.bones.forEach { spec ->
            val pose = bonePose[spec.name] ?: return@forEach
            if (spec.name in controllerBoneNames) rememberJoint(spec.name, pose.position)

            val parentName = spec.parent
            if (parentName != null && shouldDrawBoneSegment(spec.name)) {
                val parentPose = bonePose[parentName]
                val parentSpec = boneSpecs[parentName]
                if (parentPose != null) {
                    val startRadius = parentSpec?.radius?.takeIf { it > 0.004f }
                        ?: max(0.012f, spec.radius * 1.08f)
                    val endRadius = max(0.006f, spec.radius)
                    val color = boneMaterial(spec.name)
                    drawSegment(parentPose.position, pose.position, startRadius, endRadius, color)
                }
            }

            if (spec.name in controllerBoneNames) {
                if (spec.radius >= 0.018f && spec.name !in setOf("Head", "Neck")) {
                    val jointRadius = spec.radius * if (spec.name.contains("Hand")) 0.72f else 0.84f
                    drawEllipsoid(
                        pose.position,
                        jointRadius, jointRadius, jointRadius,
                        jointTint
                    )
                } else if (spec.radius in 0.008f..0.0179f) {
                    val jointRadius = spec.radius * 0.78f
                    drawEllipsoid(pose.position, jointRadius, jointRadius, jointRadius, jointTint)
                }
            }
        }

        // Palms use the FBX wrist and finger-root locations; finger chains are individual bones.
        drawPalm("Left")
        drawPalm("Right")
    }

    private fun shouldDrawBoneSegment(name: String): Boolean {
        return name !in setOf("Hips", "Spine", "Spine1", "Spine2", "HeadTop_End")
    }

    private fun boneMaterial(name: String): Int = when {
        name.contains("Thumb") || name.contains("Index") ||
            name.contains("Middle") || name.contains("Ring") || name.contains("Pinky") -> modelLight
        name.contains("ForeArm") || name.contains("Leg") -> modelTint
        name.contains("Foot") || name.contains("Toe") -> modelShade
        name.contains("Shoulder") || name == "Neck" -> modelLight
        else -> modelTint
    }

    private fun drawPalm(side: String) {
        val hand = bonePose["${side}Hand"]?.position ?: return
        val fingerNames = listOf("Thumb1", "Index1", "Middle1", "Ring1", "Pinky1")
        val roots = fingerNames.mapNotNull { bonePose["${side}Hand$it"]?.position }
        if (roots.isEmpty()) return
        val rootCenter = Vec3(
            roots.map { it.x }.average().toFloat(),
            roots.map { it.y }.average().toFloat(),
            roots.map { it.z }.average().toFloat()
        )
        val center = Vec3(
            hand.x * 0.46f + rootCenter.x * 0.54f,
            hand.y * 0.46f + rootCenter.y * 0.54f,
            hand.z * 0.46f + rootCenter.z * 0.54f
        )
        val handRotation = rotation("${side}Hand")
        drawEllipsoid(
            center, 0.066f, 0.036f, 0.031f, modelLight,
            handRotation.x, handRotation.y, handRotation.z
        )
    }

    private fun boneBindPosition(name: String): Vec3 {
        val spec = boneSpecs[name] ?: return Vec3(0f, 0f, 0f)
        return Vec3(spec.x, spec.y, spec.z)
    }

    private fun bonePosition(name: String): Vec3 =
        bonePose[name]?.position ?: boneBindPosition(name)

    private fun buildBonePose() {
        bonePose.clear()
        XBotRig.bones.forEach { spec ->
            val bindPosition = Vec3(spec.x, spec.y, spec.z)
            val localRotation = rotation(spec.name)
            val parentName = spec.parent
            if (parentName == null) {
                bonePose[spec.name] = BonePose(bindPosition, localRotation)
            } else {
                val parentSpec = boneSpecs[parentName]
                val parentPose = bonePose[parentName]
                if (parentSpec == null || parentPose == null) {
                    bonePose[spec.name] = BonePose(bindPosition, localRotation)
                } else {
                    val bindOffset = Vec3(
                        spec.x - parentSpec.x,
                        spec.y - parentSpec.y,
                        spec.z - parentSpec.z
                    )
                    val posedOffset = rotateVector(bindOffset, parentPose.rotation)
                    val worldPosition = add(parentPose.position, posedOffset)
                    bonePose[spec.name] = BonePose(
                        worldPosition,
                        combined(parentPose.rotation, localRotation)
                    )
                }
            }
        }
    }

    private fun transformBodyPoint(point: Vec3, boneName: String): Vec3 {
        val spec = boneSpecs[boneName] ?: return point
        val pose = bonePose[boneName] ?: return point
        val offset = Vec3(point.x - spec.x, point.y - spec.y, point.z - spec.z)
        return add(pose.position, rotateVector(offset, pose.rotation))
    }

    private fun blendPoint(a: Vec3, b: Vec3, amount: Float): Vec3 {
        val t = amount.coerceIn(0f, 1f)
        return Vec3(
            a.x + (b.x - a.x) * t,
            a.y + (b.y - a.y) * t,
            a.z + (b.z - a.z) * t
        )
    }

    private fun skinBodyPoint(point: Vec3): Vec3 {
        val y = point.y
        val pair = when {
            y < 1.14456f -> Triple("Hips", "Spine", ((y - 1.04275f) / 0.10181f))
            y < 1.24350f -> Triple("Spine", "Spine1", ((y - 1.14456f) / 0.09894f))
            y < 1.33571f -> Triple("Spine1", "Spine2", ((y - 1.24350f) / 0.09221f))
            else -> null
        }

        if (pair != null) {
            val first = transformBodyPoint(point, pair.first)
            val second = transformBodyPoint(point, pair.second)
            return blendPoint(first, second, pair.third)
        }

        val spinePoint = transformBodyPoint(point, "Spine2")
        val absX = abs(point.x)
        if (absX < 0.075f || y < 1.34f) return spinePoint
        val shoulderName = if (point.x < 0f) "RightShoulder" else "LeftShoulder"
        val shoulderPoint = transformBodyPoint(point, shoulderName)
        val shoulderWeight = ((absX - 0.075f) / 0.18f).coerceIn(0f, 0.58f)
        return blendPoint(spinePoint, shoulderPoint, shoulderWeight)
    }

    private fun addSkinnedBodyFaces(color: Int) {
        val source = bodyMesh.vertices
        val target = skinnedBodyMesh.vertices
        var offset = 0
        while (offset < source.size) {
            val point = skinBodyPoint(Vec3(source[offset], source[offset + 1], source[offset + 2]))
            target[offset] = point.x
            target[offset + 1] = point.y
            target[offset + 2] = point.z
            target[offset + 3] = source[offset + 3]
            target[offset + 4] = source[offset + 4]
            target[offset + 5] = source[offset + 5]
            offset += 6
        }
        Matrix.setIdentityM(modelMatrix, 0)
        addMeshFaces(skinnedBodyMesh, color)
    }

    private fun drawEllipsoid(
        center: Vec3,
        sx: Float,
        sy: Float,
        sz: Float,
        color: Int,
        rotateX: Float = 0f,
        rotateY: Float = 0f,
        rotateZ: Float = 0f
    ) {
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, center.x, center.y, center.z)
        if (abs(rotateX) > 0.01f) Matrix.rotateM(modelMatrix, 0, rotateX, 1f, 0f, 0f)
        if (abs(rotateY) > 0.01f) Matrix.rotateM(modelMatrix, 0, rotateY, 0f, 1f, 0f)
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
        Matrix.translateM(modelMatrix, 0,
            (start.x + end.x) * 0.5f,
            (start.y + end.y) * 0.5f,
            (start.z + end.z) * 0.5f)
        val axisX = dz
        val axisZ = -dx
        val axisLength = sqrt(axisX * axisX + axisZ * axisZ)
        val dot = (dy / length).coerceIn(-1f, 1f)
        val angle = Math.toDegrees(acos(dot).toDouble()).toFloat()
        if (axisLength > 0.0001f) {
            Matrix.rotateM(modelMatrix, 0, angle, axisX, 0f, axisZ)
        } else if (dy < 0f) {
            Matrix.rotateM(modelMatrix, 0, 180f, 1f, 0f, 0f)
        }
        val maximumRadius = max(radiusStart, radiusEnd)
        Matrix.scaleM(modelMatrix, 0, maximumRadius, length + radiusStart + radiusEnd, maximumRadius)
        addMeshFaces(capsule, color, radiusStart / maximumRadius, radiusEnd / maximumRadius)
    }

    private fun addMeshFaces(
        mesh: Mesh,
        color: Int,
        startTaper: Float = 1f,
        endTaper: Float = startTaper
    ) {
        Matrix.multiplyMM(modelViewMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        val vertexCount = mesh.vertices.size / 6
        if (transformedX.size < vertexCount) transformedX = FloatArray(vertexCount)
        if (transformedY.size < vertexCount) transformedY = FloatArray(vertexCount)
        if (transformedZ.size < vertexCount) transformedZ = FloatArray(vertexCount)
        for (vertexIndex in 0 until vertexCount) {
            val offset = vertexIndex * 6
            val along = (mesh.vertices[offset + 1] + 0.5f).coerceIn(0f, 1f)
            val radialScale = startTaper + (endTaper - startTaper) * along
            transformPoint[0] = mesh.vertices[offset] * radialScale
            transformPoint[1] = mesh.vertices[offset + 1]
            transformPoint[2] = mesh.vertices[offset + 2] * radialScale
            transformPoint[3] = 1f
            Matrix.multiplyMV(cameraPoint, 0, modelViewMatrix, 0, transformPoint, 0)
            transformedX[vertexIndex] = cameraPoint[0]
            transformedY[vertexIndex] = cameraPoint[1]
            transformedZ[vertexIndex] = cameraPoint[2]
        }

        val lightX = -0.38f
        val lightY = 0.74f
        val lightZ = 0.55f
        var index = 0
        while (index + 2 < mesh.indices.size) {
            val ia = mesh.indices[index]
            val ib = mesh.indices[index + 1]
            val ic = mesh.indices[index + 2]
            index += 3
            val ax = transformedX[ia]; val ay = transformedY[ia]; val az = transformedZ[ia]
            val bx = transformedX[ib]; val by = transformedY[ib]; val bz = transformedZ[ib]
            val cx = transformedX[ic]; val cy = transformedY[ic]; val cz = transformedZ[ic]
            val depthA = -az; val depthB = -bz; val depthC = -cz
            if (depthA <= 0.08f || depthB <= 0.08f || depthC <= 0.08f) continue

            val abx = bx - ax; val aby = by - ay; val abz = bz - az
            val acx = cx - ax; val acy = cy - ay; val acz = cz - az
            var nx = aby * acz - abz * acy
            var ny = abz * acx - abx * acz
            var nz = abx * acy - aby * acx
            val normalLength = sqrt(nx * nx + ny * ny + nz * nz)
            if (normalLength < 0.000001f) continue
            nx /= normalLength; ny /= normalLength; nz /= normalLength
            val diffuse = abs(nx * lightX + ny * lightY + nz * lightZ).coerceIn(0f, 1f)
            val shade = (0.39f + diffuse * 0.61f).coerceIn(0.34f, 1f)
            val faceColor = shadeColor(color, shade)

            val screenA = projectCamera(ax, ay, az) ?: continue
            val screenB = projectCamera(bx, by, bz) ?: continue
            val screenC = projectCamera(cx, cy, cz) ?: continue
            faces.add(
                Face(
                    screenA.first, screenA.second, 1f / depthA,
                    screenB.first, screenB.second, 1f / depthB,
                    screenC.first, screenC.second, 1f / depthC,
                    faceColor
                )
            )
        }
    }

    /**
     * Rasterizes the model with a per-pixel depth buffer.
     *
     * Sorting triangles by their average depth is not sufficient for intersecting
     * surfaces: when the camera rotates, triangles from the torso, joints and limbs
     * overlap in different ways and the painter's order creates missing polygons.
     * This small software Z-buffer keeps the nearest face at every pixel while
     * preserving the lightweight Canvas-based view and transparent drawing overlay.
     */
    private fun drawDepthBufferedFaces(canvas: Canvas) {
        if (faces.isEmpty()) return

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        faces.forEach { face ->
            minX = min(minX, min(face.x1, min(face.x2, face.x3)))
            minY = min(minY, min(face.y1, min(face.y2, face.y3)))
            maxX = max(maxX, max(face.x1, max(face.x2, face.x3)))
            maxY = max(maxY, max(face.y1, max(face.y2, face.y3)))
        }

        val left = kotlin.math.floor(minX).toInt().coerceIn(0, width)
        val top = kotlin.math.floor(minY).toInt().coerceIn(0, height)
        val right = kotlin.math.ceil(maxX).toInt().coerceIn(0, width)
        val bottom = kotlin.math.ceil(maxY).toInt().coerceIn(0, height)
        val sourceWidth = right - left
        val sourceHeight = bottom - top
        if (sourceWidth <= 0 || sourceHeight <= 0) return

        val bitmapWidth = max(1, (sourceWidth * rasterScale).toInt())
        val bitmapHeight = max(1, (sourceHeight * rasterScale).toInt())
        val pixelCount = bitmapWidth * bitmapHeight

        if (colorBuffer.size < pixelCount) colorBuffer = IntArray(pixelCount)
        if (depthBuffer.size < pixelCount) depthBuffer = FloatArray(pixelCount)
        java.util.Arrays.fill(colorBuffer, 0, pixelCount, Color.TRANSPARENT)
        java.util.Arrays.fill(depthBuffer, 0, pixelCount, 0f)

        val scale = rasterScale
        val widthLimit = bitmapWidth - 1
        val heightLimit = bitmapHeight - 1

        faces.forEach { face ->
            val x1 = (face.x1 - left) * scale
            val y1 = (face.y1 - top) * scale
            val x2 = (face.x2 - left) * scale
            val y2 = (face.y2 - top) * scale
            val x3 = (face.x3 - left) * scale
            val y3 = (face.y3 - top) * scale

            val denominator =
                (y2 - y3) * (x1 - x3) + (x3 - x2) * (y1 - y3)
            if (abs(denominator) < 0.0001f) return@forEach

            val minPixelX = kotlin.math.floor(min(x1, min(x2, x3))).toInt().coerceIn(0, widthLimit)
            val maxPixelX = kotlin.math.ceil(max(x1, max(x2, x3))).toInt().coerceIn(0, widthLimit)
            val minPixelY = kotlin.math.floor(min(y1, min(y2, y3))).toInt().coerceIn(0, heightLimit)
            val maxPixelY = kotlin.math.ceil(max(y1, max(y2, y3))).toInt().coerceIn(0, heightLimit)
            if (minPixelX > maxPixelX || minPixelY > maxPixelY) return@forEach

            val inverseDenominator = 1f / denominator
            val edge1Y = y2 - y3
            val edge1X = x3 - x2
            val edge2Y = y3 - y1
            val edge2X = x1 - x3

            for (py in minPixelY..maxPixelY) {
                val sampleY = py + 0.5f
                val rowOffset = py * bitmapWidth
                for (px in minPixelX..maxPixelX) {
                    val sampleX = px + 0.5f
                    val w1 = (edge1Y * (sampleX - x3) + edge1X * (sampleY - y3)) * inverseDenominator
                    if (w1 < -0.001f) continue
                    val w2 = (edge2Y * (sampleX - x3) + edge2X * (sampleY - y3)) * inverseDenominator
                    if (w2 < -0.001f) continue
                    val w3 = 1f - w1 - w2
                    if (w3 < -0.001f) continue

                    // Reciprocal depth is linear in screen space and larger means nearer.
                    val inverseDepth = w1 * face.invZ1 + w2 * face.invZ2 + w3 * face.invZ3
                    val pixelIndex = rowOffset + px
                    if (inverseDepth > depthBuffer[pixelIndex]) {
                        depthBuffer[pixelIndex] = inverseDepth
                        colorBuffer[pixelIndex] = face.color
                    }
                }
            }
        }

        if (depthBitmap == null || depthBitmapWidth != bitmapWidth || depthBitmapHeight != bitmapHeight) {
            depthBitmap?.recycle()
            depthBitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            depthBitmapWidth = bitmapWidth
            depthBitmapHeight = bitmapHeight
        }

        depthBitmap?.setPixels(colorBuffer, 0, bitmapWidth, 0, 0, bitmapWidth, bitmapHeight)
        depthBitmapRect.set(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        depthBitmap?.let { canvas.drawBitmap(it, null, depthBitmapRect, depthBitmapPaint) }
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
        val screenY = height * 0.5f - y * focalLength / depth
        return Pair(screenX, screenY)
    }

    private fun drawJointHandles(canvas: Canvas) {
        jointHandles.values.forEach { handle ->
            if (!handle.visible) return@forEach
            val selected = handle.key == selectedJoint
            val spec = boneSpecs[handle.key]
            val markerRadius = when {
                selected -> 5.4f * density
                spec == null || spec.radius <= 0.009f -> 2.0f * density
                spec.radius < 0.02f -> 2.5f * density
                else -> 3.1f * density
            }
            paint.style = Paint.Style.FILL
            paint.color = if (selected) selectedTint else Color.argb(225, 210, 215, 221)
            canvas.drawCircle(handle.screenX, handle.screenY, markerRadius, paint)
            if (selected) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.8f * density
                paint.color = selectedTint
                canvas.drawCircle(handle.screenX, handle.screenY, 8.4f * density, paint)
            }
        }
        paint.style = Paint.Style.FILL
    }

    /**
     * Three orthogonal wire rings form a compact XYZ rotation gizmo.
     * It is projected at the selected FBX bone's actual posed pivot, not in a side panel.
     */
    private fun drawRotationGizmo(canvas: Canvas) {
        gizmoRings.clear()
        val joint = selectedJoint ?: return
        val pose = bonePose[joint] ?: return
        val center = project(pose.position) ?: return
        gizmoCenterX = center.first
        gizmoCenterY = center.second

        transformPoint[0] = pose.position.x
        transformPoint[1] = pose.position.y
        transformPoint[2] = pose.position.z
        transformPoint[3] = 1f
        Matrix.multiplyMV(cameraPoint, 0, viewMatrix, 0, transformPoint, 0)
        val depth = -cameraPoint[2]
        if (depth <= 0.08f) return

        // A screen-stable size keeps the small rings usable at different camera distances.
        val radius = (38f * density * depth / max(1f, focalLength)).coerceIn(0.075f, 0.19f)
        val axes = listOf(
            'X' to axisXColor, // circle in the YZ plane
            'Y' to axisYColor, // circle in the XZ plane
            'Z' to axisZColor  // circle in the XY plane
        )

        axes.forEach { (axis, color) ->
            val points = ArrayList<GizmoPoint>(65)
            val path = Path()
            for (step in 0..64) {
                val angle = (step.toFloat() / 64f) * (Math.PI * 2.0).toFloat()
                val cosine = cos(angle) * radius
                val sine = sin(angle) * radius
                val local = when (axis) {
                    'X' -> Vec3(0f, cosine, sine)
                    'Y' -> Vec3(cosine, 0f, sine)
                    else -> Vec3(cosine, sine, 0f)
                }
                val world = add(pose.position, rotateVector(local, pose.rotation))
                val screen = project(world) ?: continue
                val point = GizmoPoint(screen.first, screen.second)
                points.add(point)
                if (points.size == 1) path.moveTo(point.x, point.y)
                else path.lineTo(point.x, point.y)
            }
            if (points.size < 8) return@forEach
            gizmoRings[axis] = points

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (activeControlAxis == axis) 3.2f * density else 2.2f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = color
            canvas.drawPath(path, paint)

            val labelPoint = points[0]
            paint.style = Paint.Style.FILL
            paint.textSize = 10f * density
            paint.typeface = android.graphics.Typeface.create("sans-serif-bold", android.graphics.Typeface.NORMAL)
            paint.color = color
            canvas.drawCircle(labelPoint.x, labelPoint.y, 3.2f * density, paint)
            canvas.drawText(axis.toString(), labelPoint.x + 4f * density,
                labelPoint.y - 4f * density, paint)
        }

        paint.style = Paint.Style.FILL
        paint.color = Color.argb(238, 247, 248, 250)
        canvas.drawCircle(gizmoCenterX, gizmoCenterY, 3.6f * density, paint)
        paint.color = Color.argb(190, 28, 32, 38)
        canvas.drawCircle(gizmoCenterX, gizmoCenterY, 1.8f * density, paint)
        paint.style = Paint.Style.FILL
    }

    private fun hitGizmoAxis(x: Float, y: Float): Char? {
        if (selectedJoint == null || gizmoRings.isEmpty()) return null
        val maxDistanceSquared = (13f * density) * (13f * density)
        var nearestAxis: Char? = null
        var nearestDistance = maxDistanceSquared

        gizmoRings.forEach { (axis, points) ->
            for (index in 0 until points.lastIndex) {
                val a = points[index]
                val b = points[index + 1]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val lengthSquared = dx * dx + dy * dy
                if (lengthSquared <= 0.0001f) continue
                val t = (((x - a.x) * dx + (y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
                val nearestX = a.x + t * dx
                val nearestY = a.y + t * dy
                val distanceX = x - nearestX
                val distanceY = y - nearestY
                val distanceSquared = distanceX * distanceX + distanceY * distanceY
                if (distanceSquared < nearestDistance) {
                    nearestDistance = distanceSquared
                    nearestAxis = axis
                }
            }
        }
        return nearestAxis
    }

    private fun updateGizmoRotation(axis: Char, pointerX: Float, pointerY: Float) {
        val joint = selectedJoint ?: return
        val currentAngle = kotlin.math.atan2(
            pointerY - gizmoCenterY,
            pointerX - gizmoCenterX
        )
        var delta = Math.toDegrees((currentAngle - lastGizmoPointerAngle).toDouble()).toFloat()
        while (delta > 180f) delta -= 360f
        while (delta < -180f) delta += 360f
        if (abs(delta) < 0.01f) return

        val old = rotation(joint)
        jointRotations[joint] = when (axis) {
            'X' -> old.copy(x = (old.x + delta).coerceIn(-180f, 180f))
            'Y' -> old.copy(y = (old.y + delta).coerceIn(-180f, 180f))
            else -> old.copy(z = (old.z + delta).coerceIn(-180f, 180f))
        }
        lastGizmoPointerAngle = currentAngle
        invalidate()
    }

    private fun drawGestureHint(canvas: Canvas) {
        val text = if (selectedJoint == null) {
            "Toca un hueso para seleccionar · arrastra fuera del modelo para girar la cámara"
        } else {
            "Gizmo XYZ en el hueso seleccionado · arrastra un anillo para rotar"
        }
        paint.color = Color.argb(155, 24, 29, 35)
        paint.textSize = 9.5f * density
        paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        val textWidth = paint.measureText(text)
        val left = max(8f * density, width * 0.5f - textWidth * 0.5f)
        val top = height - 17f * density
        paint.color = Color.argb(112, 20, 24, 30)
        canvas.drawRoundRect(left - 8f * density, top - 12f * density,
            min(width - 6f * density, left + textWidth + 8f * density), top + 5f * density,
            7f * density, 7f * density, paint)
        paint.color = Color.argb(225, 244, 247, 250)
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

    private fun isStylusEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_STYLUS)) return true
        for (index in 0 until event.pointerCount) {
            val type = event.getToolType(index)
            if (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER) return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val stylusEvent = isStylusEvent(event)
        if (stylusEvent && !stylusManipulationEnabled) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouchActive = false
                activeControlAxis = null
                val axis = hitGizmoAxis(event.x, event.y)
                if (axis != null) {
                    activeControlAxis = axis
                    lastGizmoPointerAngle = kotlin.math.atan2(
                        event.y - gizmoCenterY,
                        event.x - gizmoCenterX
                    )
                    return true
                }

                val joint = hitJoint(event.x, event.y)
                activeJoint = joint
                if (joint != null) {
                    selectedJoint = joint
                } else {
                    selectedJoint = null
                    val now = event.eventTime
                    if (now - lastTapUptime < 280L) resetCamera()
                    lastTapUptime = now
                }
                lastTouchX = event.x
                lastTouchY = event.y
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouchActive = true
                activeJoint = null
                activeControlAxis = null
                if (event.pointerCount >= 2) {
                    previousPointerDistance = pointerDistance(event)
                    previousPointerCenterX = (event.getX(0) + event.getX(1)) * 0.5f
                    previousPointerCenterY = (event.getY(0) + event.getY(1)) * 0.5f
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeControlAxis != null) {
                    updateGizmoRotation(activeControlAxis!!, event.x, event.y)
                } else if (event.pointerCount >= 2) {
                    val currentDistance = pointerDistance(event)
                    if (previousPointerDistance > 1f && currentDistance > 1f) {
                        cameraDistance = (cameraDistance * previousPointerDistance / currentDistance).coerceIn(0.58f, 7.2f)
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
                        val old = rotation(joint)
                        jointRotations[joint] = old.copy(
                            x = (old.x - deltaY * 0.58f).coerceIn(-180f, 180f),
                            z = (old.z + deltaX * 0.58f).coerceIn(-180f, 180f),
                            y = (old.y + deltaX * 0.18f).coerceIn(-180f, 180f)
                        )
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
                activeControlAxis = null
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
                activeControlAxis = null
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
        cameraDistance = 3.65f
        targetX = 0f
        targetY = 0.91f
        targetZ = 0f
        invalidate()
    }

    private data class Mesh(val vertices: FloatArray, val indices: IntArray) {
        companion object {
            fun createSphere(): Mesh {
                val rows = 10
                val columns = 14
                val vertices = ArrayList<Float>((rows + 1) * (columns + 1) * 6)
                val indices = ArrayList<Int>(rows * columns * 6)
                for (row in 0..rows) {
                    val v = row.toFloat() / rows
                    val latitude = (v - 0.5f) * Math.PI.toFloat()
                    val ring = cos(latitude)
                    val y = sin(latitude)
                    for (column in 0..columns) {
                        val longitude = column.toFloat() / columns * (Math.PI * 2.0).toFloat()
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
                val rows = 10
                val columns = 14
                val vertices = ArrayList<Float>((rows + 1) * (columns + 1) * 6)
                val indices = ArrayList<Int>(rows * columns * 6)
                for (row in 0..rows) {
                    val t = row.toFloat() / rows
                    val y = t - 0.5f
                    val capRadius = when {
                        t < 0.22f -> sqrt(max(0f, 1f - ((0.22f - t) / 0.22f) * ((0.22f - t) / 0.22f)))
                        t > 0.78f -> sqrt(max(0f, 1f - ((t - 0.78f) / 0.22f) * ((t - 0.78f) / 0.22f)))
                        else -> 1f
                    }
                    for (column in 0..columns) {
                        val angle = column.toFloat() / columns * (Math.PI * 2.0).toFloat()
                        val x = cos(angle) * capRadius
                        val z = sin(angle) * capRadius
                        vertices.add(x); vertices.add(y); vertices.add(z)
                        vertices.add(x); vertices.add(0f); vertices.add(z)
                    }
                }
                for (row in 0 until rows) {
                    for (column in 0 until columns) {
                        val first = row * (columns + 1) + column
                        val second = first + columns + 1
                        indices.add(first); indices.add(first + 1); indices.add(second)
                        indices.add(first + 1); indices.add(second + 1); indices.add(second)
                    }
                }
                return Mesh(vertices.toFloatArray(), indices.toIntArray())
            }

            fun createBody(): Mesh {
                // Cross-sections measured from the supplied X Bot Beta_Surface FBX mesh.
                // Each row is [height, half-width, half-depth, depth-centre] in metres.
                val profiles = arrayOf(
                    floatArrayOf(0.700f, 0.145f, 0.075f, 0.015f),
                    floatArrayOf(0.725f, 0.178f, 0.078f, 0.015f),
                    floatArrayOf(0.775f, 0.189f, 0.094f, 0.008f),
                    floatArrayOf(0.825f, 0.202f, 0.104f, 0.005f),
                    floatArrayOf(0.875f, 0.206f, 0.105f, 0.005f),
                    floatArrayOf(0.925f, 0.204f, 0.127f, -0.010f),
                    floatArrayOf(0.975f, 0.199f, 0.137f, -0.012f),
                    floatArrayOf(1.025f, 0.170f, 0.131f, -0.014f),
                    floatArrayOf(1.075f, 0.159f, 0.100f, -0.034f),
                    floatArrayOf(1.140f, 0.130f, 0.102f, -0.008f),
                    floatArrayOf(1.205f, 0.080f, 0.120f, 0.011f),
                    floatArrayOf(1.245f, 0.104f, 0.129f, 0.014f),
                    floatArrayOf(1.295f, 0.139f, 0.129f, 0.014f),
                    floatArrayOf(1.345f, 0.190f, 0.130f, -0.004f),
                    floatArrayOf(1.395f, 0.205f, 0.119f, -0.021f),
                    floatArrayOf(1.445f, 0.180f, 0.096f, -0.040f),
                    floatArrayOf(1.475f, 0.130f, 0.080f, -0.020f)
                )
                val ringCount = 30
                val columns = 24
                val vertices = ArrayList<Float>(ringCount * (columns + 1) * 6)
                val indices = ArrayList<Int>((ringCount - 1) * columns * 6)
                for (row in 0 until ringCount) {
                    val normalized = row.toFloat() / (ringCount - 1)
                    val profilePosition = normalized * (profiles.size - 1)
                    val profileIndex = profilePosition.toInt().coerceAtMost(profiles.size - 2)
                    val blend = profilePosition - profileIndex
                    val y = profiles[profileIndex][0] +
                        (profiles[profileIndex + 1][0] - profiles[profileIndex][0]) * blend
                    val rx = profiles[profileIndex][1] +
                        (profiles[profileIndex + 1][1] - profiles[profileIndex][1]) * blend
                    val rz = profiles[profileIndex][2] +
                        (profiles[profileIndex + 1][2] - profiles[profileIndex][2]) * blend
                    val centerZ = profiles[profileIndex][3] +
                        (profiles[profileIndex + 1][3] - profiles[profileIndex][3]) * blend
                    for (column in 0..columns) {
                        val angle = column.toFloat() / columns * (Math.PI * 2.0).toFloat()
                        val x = cos(angle) * rx
                        val z = centerZ + sin(angle) * rz
                        vertices.add(x); vertices.add(y); vertices.add(z)
                        vertices.add(cos(angle)); vertices.add(0f); vertices.add(sin(angle))
                    }
                }
                for (row in 0 until ringCount - 1) {
                    for (column in 0 until columns) {
                        val first = row * (columns + 1) + column
                        val second = first + columns + 1
                        indices.add(first); indices.add(second); indices.add(first + 1)
                        indices.add(second); indices.add(second + 1); indices.add(first + 1)
                    }
                }
                return Mesh(vertices.toFloatArray(), indices.toIntArray())
            }
        }
    }
}