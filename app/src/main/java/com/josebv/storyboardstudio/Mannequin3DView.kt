package com.josebv.storyboardstudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.opengl.Matrix
import android.os.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.TextureView
import android.widget.FrameLayout
import com.google.android.filament.Filament
import com.google.android.filament.Renderer
import com.google.android.filament.View as FilamentView
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.Manipulator
import com.google.android.filament.utils.ModelViewer
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Filament viewport for locally imported GLB characters.
 * Keeps the drawing canvas visible beneath a transparent TextureView.
 */
class Mannequin3DView(context: Context) : FrameLayout(context) {
    private data class Bone(
        val entity: Int,
        val name: String,
        val parentEntity: Int,
        var sx: Float = 0f,
        var sy: Float = 0f,
        var visible: Boolean = false
    )
    private data class Rotation(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f)

    private val density = resources.displayMetrics.density
    private val textureView = TextureView(context).apply {
        setOpaque(false)
        setBackgroundColor(Color.TRANSPARENT)
        isFocusable = false
    }
    private val overlay = OverlayView(context)
    private var viewer: ModelViewer? = null
    private var cameraManipulator: Manipulator? = null
    private var pendingBytes: ByteArray? = null
    private var modelLoaded = false
    private var stylusManipulationEnabled = false
    private var showSkeleton = false
    private var selectedBone: String? = null
    private var activeBone: String? = null
    private var activeAxis: Char? = null
    private var lastX = 0f
    private var lastY = 0f
    private var rendering = false
    private var framePosted = false
    private val bones = LinkedHashMap<String, Bone>()
    private val baseTransforms = HashMap<String, FloatArray>()
    private val rotations = HashMap<String, Rotation>()

    private val projection = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val worldMatrix = FloatArray(16)
    private val clip = FloatArray(4)

    var onRequestModelImport: (() -> Unit)? = null
    var onModelStatus: ((String) -> Unit)? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            framePosted = false
            val current = viewer
            if (!rendering || !isShown || current == null) return
            try {
                current.render(frameTimeNanos)
                if (modelLoaded) {
                    updateBoneScreenPositions()
                    overlay.invalidate()
                }
            } catch (e: Exception) {
                onModelStatus?.invoke("Error de renderizado 3D: " + e.message)
                stopRendering()
                return
            }
            postFrame()
        }
    }

    init {
        clipChildren = true
        clipToPadding = true
        setBackgroundColor(Color.TRANSPARENT)
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        overlay.isClickable = true
        textureView.setOnTouchListener { _, event ->
            if (isStylusEvent(event) && !stylusManipulationEnabled) {
                false
            } else {
                viewer?.onTouchEvent(event)
                true
            }
        }
    }

    fun setStylusManipulationEnabled(enabled: Boolean) {
        stylusManipulationEnabled = enabled
        if (!enabled) {
            activeBone = null
            activeAxis = null
        }
    }

    fun isStylusManipulationEnabled(): Boolean = stylusManipulationEnabled
    fun hasModelLoaded(): Boolean = modelLoaded

    fun clearJointSelection() {
        selectedBone = null
        activeBone = null
        activeAxis = null
        overlay.invalidate()
    }

    fun loadModelBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) {
            onModelStatus?.invoke("El archivo GLB está vacío")
            return
        }
        pendingBytes = bytes.copyOf()
        if (viewer == null) {
            onModelStatus?.invoke("Modelo recibido; preparando el visor 3D…")
        } else {
            loadPendingModel()
        }
    }

    private fun ensureViewer() {
        if (viewer != null || !isAttachedToWindow) return
        try {
            val helper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply { isOpaque = false }
            val manipulator = Manipulator.Builder()
                .targetPosition(0f, 0f, -4f)
                .build(Manipulator.Mode.ORBIT)
            val current = ModelViewer(textureView, uiHelper = helper, manipulator = manipulator)
            cameraManipulator = manipulator
            current.view.blendMode = FilamentView.BlendMode.TRANSLUCENT
            current.view.isPostProcessingEnabled = false
            current.scene.skybox = null
            current.renderer.clearOptions = Renderer.ClearOptions().apply {
                setClearColor(0.0, 0.0, 0.0, 0.0)
                clear = true
                discard = false
            }
            viewer = current
            if (pendingBytes != null) loadPendingModel()
            startRendering()
        } catch (e: Exception) {
            viewer = null
            onModelStatus?.invoke("No se pudo iniciar el visor 3D: " + e.message)
        }
    }

    private fun loadPendingModel() {
        val current = viewer ?: return
        val bytes = pendingBytes ?: return
        try {
            current.destroyModel()
            bones.clear()
            baseTransforms.clear()
            rotations.clear()
            selectedBone = null
            activeBone = null
            activeAxis = null
            modelLoaded = false

            val buffer = ByteBuffer.allocateDirect(bytes.size)
            buffer.put(bytes)
            buffer.flip()
            current.loadModelGlb(buffer)
            current.animator?.let {
                if (it.animationCount > 0) {
                    it.applyAnimation(0, 0f)
                    it.updateBoneMatrices()
                }
            }
            current.transformToUnitCube()
            captureRig()
            pendingBytes = null
            modelLoaded = bones.isNotEmpty()
            overlay.invalidate()
            startRendering()
            onModelStatus?.invoke(
                if (modelLoaded) "X Bot cargado · " + bones.size + " huesos disponibles"
                else "Modelo cargado, pero no se reconoció el esqueleto Mixamo"
            )
        } catch (e: Exception) {
            modelLoaded = false
            pendingBytes = null
            onModelStatus?.invoke("No se pudo cargar el GLB: " + e.message)
        }
    }

    private fun captureRig() {
        val asset = viewer?.asset ?: return
        val tm = viewer?.engine?.transformManager ?: return
        asset.entities.forEach { entity ->
            if (!tm.hasComponent(entity)) return@forEach
            val name = asset.getName(entity) ?: return@forEach
            if (!name.startsWith("mixamorig:", ignoreCase = true)) return@forEach
            val instance = tm.getInstance(entity)
            val base = tm.getTransform(instance, FloatArray(16))
            bones[name] = Bone(entity, name, tm.getParent(instance))
            baseTransforms[name] = base
            rotations[name] = Rotation()
        }
    }

    private fun startRendering() {
        if (!isAttachedToWindow || !isShown || rendering || viewer == null) return
        rendering = true
        postFrame()
    }

    private fun stopRendering() {
        rendering = false
        if (framePosted) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            framePosted = false
        }
    }

    private fun postFrame() {
        if (rendering && !framePosted) {
            framePosted = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { ensureViewer() }
    }

    override fun onDetachedFromWindow() {
        stopRendering()
        // ModelViewer destroys its engine through its TextureView detach listener.
        viewer = null
        cameraManipulator = null
        modelLoaded = false
        bones.clear()
        baseTransforms.clear()
        rotations.clear()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown) startRendering() else if (!isShown) stopRendering()
    }

    fun resetCamera() {
        val manipulator = cameraManipulator
        if (manipulator != null) manipulator.jumpToBookmark(manipulator.homeBookmark)
        overlay.invalidate()
    }

    private fun isStylusEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_STYLUS)) return true
        for (i in 0 until event.pointerCount) {
            val type = event.getToolType(i)
            if (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER) return true
        }
        return false
    }

    private fun updateBoneScreenPositions() {
        val current = viewer ?: return
        val asset = current.asset ?: return
        val tm = current.engine.transformManager
        val p = current.camera.getProjectionMatrix(DoubleArray(16))
        val v = current.camera.getViewMatrix(DoubleArray(16))
        for (i in 0 until 16) {
            projection[i] = p[i].toFloat()
            viewMatrix[i] = v[i].toFloat()
        }
        Matrix.multiplyMM(viewProjection, 0, projection, 0, viewMatrix, 0)
        bones.values.forEach { bone ->
            if (!tm.hasComponent(bone.entity)) {
                bone.visible = false
                return@forEach
            }
            tm.getWorldTransform(tm.getInstance(bone.entity), worldMatrix)
            val point = floatArrayOf(worldMatrix[12], worldMatrix[13], worldMatrix[14], 1f)
            Matrix.multiplyMV(clip, 0, viewProjection, 0, point, 0)
            val w = clip[3]
            if (w <= 0.001f) {
                bone.visible = false
            } else {
                val nx = clip[0] / w
                val ny = clip[1] / w
                bone.sx = (nx + 1f) * width * 0.5f
                bone.sy = (1f - ny) * height * 0.5f
                bone.visible = bone.sx >= -30f * density && bone.sx <= width + 30f * density &&
                    bone.sy >= -30f * density && bone.sy <= height + 30f * density
            }
        }
    }

    private fun boneName(name: String): String {
        var s = name.substringAfter(':')
        s = s.replace("Left", "Izq. ").replace("Right", "Der. ")
            .replace("UpLeg", "Muslo").replace("ForeArm", "Antebrazo")
            .replace("Shoulder", "Hombro").replace("Arm", "Brazo")
            .replace("Hand", "Mano").replace("Foot", "Pie")
            .replace("Hips", "Cadera").replace("Spine", "Columna ")
            .replace("Neck", "Cuello").replace("Head", "Cabeza")
        return s.replace(Regex("([a-z])([A-Z])"), "$1 $2").trim()
    }

    private fun isMainBone(name: String): Boolean {
        return name.substringAfter(':') in setOf(
            "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
            "LeftShoulder", "LeftArm", "LeftForeArm", "RightShoulder", "RightArm", "RightForeArm",
            "LeftUpLeg", "LeftLeg", "LeftFoot", "RightUpLeg", "RightLeg", "RightFoot"
        )
    }

    private fun hitBone(x: Float, y: Float): Bone? {
        val radius = 23f * density
        var hit: Bone? = null
        var best = radius * radius
        bones.values.forEach { bone ->
            if (!bone.visible || (!showSkeleton && !isMainBone(bone.name))) return@forEach
            val dx = x - bone.sx
            val dy = y - bone.sy
            val d = dx * dx + dy * dy
            if (d < best) { best = d; hit = bone }
        }
        return hit
    }

    private fun applyBoneRotation(name: String, value: Rotation) {
        val current = viewer ?: return
        val bone = bones[name] ?: return
        val base = baseTransforms[name] ?: return
        val tm = current.engine.transformManager
        if (!tm.hasComponent(bone.entity)) return

        val rx = FloatArray(16)
        val ry = FloatArray(16)
        val rz = FloatArray(16)
        val temp = FloatArray(16)
        val delta = FloatArray(16)
        val result = FloatArray(16)
        Matrix.setRotateM(rx, 0, value.x, 1f, 0f, 0f)
        Matrix.setRotateM(ry, 0, value.y, 0f, 1f, 0f)
        Matrix.setRotateM(rz, 0, value.z, 0f, 0f, 1f)
        Matrix.multiplyMM(temp, 0, ry, 0, rx, 0)
        Matrix.multiplyMM(delta, 0, rz, 0, temp, 0)
        Matrix.multiplyMM(result, 0, base, 0, delta, 0)
        tm.setTransform(tm.getInstance(bone.entity), result)
        current.animator?.updateBoneMatrices()
        rotations[name] = value
        overlay.invalidate()
    }

    private fun updateAxis(axis: Char, x: Float) {
        val name = selectedBone ?: return
        val bounds = overlay.rotationPanelBounds()
        val start = bounds[0] + 70f * density
        val end = bounds[0] + 196f * density
        val amount = ((x - start) / (end - start)).coerceIn(0f, 1f)
        val degrees = amount * 360f - 180f
        val old = rotations[name] ?: Rotation()
        val next = when (axis) {
            'X' -> old.copy(x = degrees)
            'Y' -> old.copy(y = degrees)
            else -> old.copy(z = degrees)
        }
        applyBoneRotation(name, next)
    }

    private fun handleOverlayTouch(event: MotionEvent): Boolean {
        val stylus = isStylusEvent(event)
        if (stylus && !stylusManipulationEnabled) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y
                if (overlay.isImportHit(x, y)) {
                    onRequestModelImport?.invoke()
                    return true
                }
                if (overlay.isSkeletonHit(x, y)) {
                    showSkeleton = !showSkeleton
                    overlay.invalidate()
                    return true
                }
                val axis = overlay.hitAxis(x, y)
                if (axis != null) {
                    activeAxis = axis
                    updateAxis(axis, x)
                    return true
                }
                val bone = hitBone(x, y)
                if (bone != null) {
                    selectedBone = bone.name
                    activeBone = bone.name
                    lastX = x
                    lastY = y
                    overlay.invalidate()
                    return true
                }
                selectedBone = null
                activeBone = null
                activeAxis = null
                viewer?.onTouchEvent(event)
                overlay.invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                activeBone = null
                activeAxis = null
                selectedBone = null
                viewer?.onTouchEvent(event)
                overlay.invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val axis = activeAxis
                if (axis != null) {
                    updateAxis(axis, event.x)
                } else {
                    val name = activeBone
                    if (name != null && event.pointerCount == 1) {
                        val dx = event.x - lastX
                        val dy = event.y - lastY
                        val old = rotations[name] ?: Rotation()
                        applyBoneRotation(name, old.copy(
                            x = (old.x - dy * 0.72f).coerceIn(-180f, 180f),
                            z = (old.z + dx * 0.72f).coerceIn(-180f, 180f)
                        ))
                        lastX = event.x
                        lastY = event.y
                    } else {
                        viewer?.onTouchEvent(event)
                    }
                }
                overlay.invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                viewer?.onTouchEvent(event)
                activeBone = null
                activeAxis = null
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeBone = null
                activeAxis = null
                return true
            }
        }
        return true
    }

    private inner class OverlayView(context: Context) : android.view.View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var importBounds = FloatArray(4)
        private var skeletonBounds = FloatArray(4)
        private val axisColors = intArrayOf(
            Color.rgb(238, 83, 80), Color.rgb(90, 205, 130), Color.rgb(84, 153, 250)
        )

        init { setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null) }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!modelLoaded) {
                drawEmptyState(canvas)
                drawTopButtons(canvas)
                return
            }
            drawGroundGrid(canvas)
            if (showSkeleton) drawSkeleton(canvas)
            drawBoneHandles(canvas)
            drawTopButtons(canvas)
            drawRotationPanel(canvas)
            drawHint(canvas)
        }

        private fun project(x: Float, y: Float, z: Float): Pair<Float, Float>? {
            val point = floatArrayOf(x, y, z, 1f)
            val result = FloatArray(4)
            Matrix.multiplyMV(result, 0, viewProjection, 0, point, 0)
            if (result[3] <= 0.001f) return null
            return Pair(
                (result[0] / result[3] + 1f) * width * 0.5f,
                (1f - result[1] / result[3]) * height * 0.5f
            )
        }

        private fun drawGroundGrid(canvas: Canvas) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 0.8f * density
            p.color = Color.argb(78, 188, 207, 225)
            val y = -1.02f
            var x = -1.5f
            while (x <= 1.501f) {
                val a = project(x, y, -5.55f)
                val b = project(x, y, -2.45f)
                if (a != null && b != null) canvas.drawLine(a.first, a.second, b.first, b.second, p)
                x += 0.25f
            }
            var z = -5.55f
            while (z <= -2.449f) {
                val a = project(-1.5f, y, z)
                val b = project(1.5f, y, z)
                if (a != null && b != null) canvas.drawLine(a.first, a.second, b.first, b.second, p)
                z += 0.25f
            }
            p.style = Paint.Style.FILL
        }

        private fun drawEmptyState(canvas: Canvas) {
            p.color = Color.argb(170, 18, 24, 31)
            canvas.drawRoundRect(18f * density, 60f * density, width - 18f * density,
                126f * density, 12f * density, 12f * density, p)
            p.color = Color.WHITE
            p.textSize = 15f * density
            p.typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            canvas.drawText("VISUALIZADOR 3D", 32f * density, 88f * density, p)
            p.color = Color.rgb(195, 207, 220)
            p.textSize = 10.5f * density
            p.typeface = android.graphics.Typeface.create("sans-serif", 0)
            canvas.drawText("Carga un personaje GLB con esqueleto para comenzar.", 32f * density, 111f * density, p)
        }

        private fun setButtonBounds() {
            val l = 12f * density
            val t = 12f * density
            importBounds = floatArrayOf(l, t, l + 132f * density, t + 34f * density)
            skeletonBounds = floatArrayOf(importBounds[2] + 8f * density, t,
                importBounds[2] + 110f * density, t + 34f * density)
        }

        private fun drawTopButtons(canvas: Canvas) {
            setButtonBounds()
            p.style = Paint.Style.FILL
            p.color = Color.argb(225, 32, 41, 51)
            canvas.drawRoundRect(importBounds[0], importBounds[1], importBounds[2], importBounds[3],
                7f * density, 7f * density, p)
            p.color = Color.argb(if (showSkeleton) 245 else 184, 44, 56, 69)
            canvas.drawRoundRect(skeletonBounds[0], skeletonBounds[1], skeletonBounds[2],
                skeletonBounds[3], 7f * density, 7f * density, p)
            p.color = Color.WHITE
            p.textSize = 10f * density
            p.typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            canvas.drawText(if (modelLoaded) "CAMBIAR MODELO" else "CARGAR MODELO",
                importBounds[0] + 10f * density, importBounds[1] + 22f * density, p)
            canvas.drawText(if (showSkeleton) "OCULTAR RIG" else "MOSTRAR RIG",
                skeletonBounds[0] + 10f * density, skeletonBounds[1] + 22f * density, p)
        }

        private fun drawSkeleton(canvas: Canvas) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.3f * density
            p.color = Color.argb(190, 42, 206, 229)
            bones.values.forEach { bone ->
                if (!bone.visible) return@forEach
                val parent = bones.values.firstOrNull { it.entity == bone.parentEntity }
                if (parent != null && parent.visible) {
                    canvas.drawLine(bone.sx, bone.sy, parent.sx, parent.sy, p)
                }
            }
            p.style = Paint.Style.FILL
        }

        private fun drawBoneHandles(canvas: Canvas) {
            bones.values.forEach { bone ->
                if (!bone.visible || (!showSkeleton && !isMainBone(bone.name))) return@forEach
                val selected = bone.name == selectedBone
                p.color = if (selected) Color.rgb(255, 185, 75)
                    else if (showSkeleton) Color.argb(215, 225, 244, 250)
                    else Color.argb(190, 210, 221, 232)
                canvas.drawCircle(bone.sx, bone.sy,
                    if (selected) 6f * density else if (showSkeleton) 3.2f * density else 4f * density, p)
                if (selected) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 2f * density
                    canvas.drawCircle(bone.sx, bone.sy, 12f * density, p)
                    p.style = Paint.Style.FILL
                }
            }
        }

        fun rotationPanelBounds(): FloatArray {
            val panelWidth = 252f * density
            val panelHeight = 139f * density
            val left = max(8f * density, width - panelWidth - 14f * density)
            val top = 58f * density
            return floatArrayOf(left, top, left + panelWidth, top + panelHeight)
        }

        private fun drawRotationPanel(canvas: Canvas) {
            val name = selectedBone ?: return
            val b = rotationPanelBounds()
            val l = b[0]
            val t = b[1]
            val r = b[2]
            p.style = Paint.Style.FILL
            p.color = Color.argb(228, 24, 30, 38)
            canvas.drawRoundRect(l, t, r, t + 139f * density, 11f * density, 11f * density, p)
            p.color = Color.argb(255, 55, 68, 82)
            canvas.drawRoundRect(l, t, r, t + 30f * density, 10f * density, 10f * density, p)
            p.color = Color.WHITE
            p.textSize = 11.5f * density
            p.typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            canvas.drawText(boneName(name), l + 12f * density, t + 20f * density, p)
            p.color = Color.rgb(180, 194, 208)
            p.textSize = 8.4f * density
            canvas.drawText("ROTACIÓN LOCAL · GRADOS", l + 12f * density, t + 43f * density, p)

            val rot = rotations[name] ?: Rotation()
            val values = floatArrayOf(rot.x, rot.y, rot.z)
            val labels = charArrayOf('X', 'Y', 'Z')
            val start = l + 70f * density
            val end = l + 196f * density
            for (i in 0..2) {
                val cy = t + (65f + i * 25f) * density
                p.color = axisColors[i]
                p.textSize = 10f * density
                p.typeface = android.graphics.Typeface.create("sans-serif-bold", 0)
                canvas.drawText(labels[i].toString(), l + 15f * density, cy + 3.5f * density, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3f * density
                p.color = Color.rgb(88, 100, 114)
                canvas.drawLine(start, cy, end, cy, p)
                p.strokeWidth = 1f * density
                p.color = Color.rgb(159, 171, 184)
                canvas.drawLine((start + end) * 0.5f, cy - 5f * density,
                    (start + end) * 0.5f, cy + 5f * density, p)
                p.style = Paint.Style.FILL
                val marker = start + ((values[i] + 180f) / 360f).coerceIn(0f, 1f) * (end - start)
                p.color = axisColors[i]
                canvas.drawCircle(marker, cy, 5.8f * density, p)
                p.color = Color.WHITE
                p.textSize = 9f * density
                p.typeface = android.graphics.Typeface.create("sans-serif", 0)
                canvas.drawText(values[i].toInt().toString() + "°",
                    l + 204f * density, cy + 3f * density, p)
            }
        }

        private fun drawHint(canvas: Canvas) {
            val text = if (selectedBone != null) {
                "Seleccionado: " + boneName(selectedBone!!) + " · ajusta XYZ o arrastra el hueso"
            } else {
                "Arrastra para orbitar · pellizca para zoom · toca una articulación para seleccionarla"
            }
            p.color = Color.argb(155, 19, 25, 32)
            p.textSize = 9.5f * density
            p.typeface = android.graphics.Typeface.create("sans-serif", 0)
            val tw = p.measureText(text)
            val left = max(8f * density, width * 0.5f - tw * 0.5f)
            val top = height - 17f * density
            canvas.drawRoundRect(left - 8f * density, top - 13f * density,
                min(width - 6f * density, left + tw + 8f * density), top + 5f * density,
                7f * density, 7f * density, p)
            p.color = Color.WHITE
            canvas.drawText(text, left, top, p)
        }

        fun isImportHit(x: Float, y: Float): Boolean {
            setButtonBounds()
            return x >= importBounds[0] && x <= importBounds[2] &&
                y >= importBounds[1] && y <= importBounds[3]
        }

        fun isSkeletonHit(x: Float, y: Float): Boolean {
            setButtonBounds()
            return x >= skeletonBounds[0] && x <= skeletonBounds[2] &&
                y >= skeletonBounds[1] && y <= skeletonBounds[3]
        }

        fun hitAxis(x: Float, y: Float): Char? {
            if (selectedBone == null) return null
            val b = rotationPanelBounds()
            if (x < b[0] || x > b[2]) return null
            val relativeY = y - b[1]
            if (relativeY < 52f * density || relativeY > 124f * density) return null
            val row = ((relativeY - 52f * density) / (25f * density)).toInt()
            return when (row) { 0 -> 'X'; 1 -> 'Y'; 2 -> 'Z'; else -> null }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean = handleOverlayTouch(event)
    }

    companion object {
        init { Filament.init() }
    }
}