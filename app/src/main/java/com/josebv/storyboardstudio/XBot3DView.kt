package com.josebv.storyboardstudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.opengl.Matrix
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.google.android.filament.View as FilamentView
import com.google.android.filament.utils.ModelViewer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Mixamo character viewer. Filament handles the real skinned GLB mesh; this view
 * provides camera gestures, selectable joints, and XYZ pose controls.
 *
 * The TextureView is transparent, so the storyboard canvas remains visible below.
 */
class XBot3DView(context: Context) : FrameLayout(context) {

    private data class JointPoint(
        val name: String,
        val x: Float,
        val y: Float,
        val parent: String?
    )

    private val density = resources.displayMetrics.density
    private val modelSurface = TextureView(context).apply {
        isOpaque = false
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = "Visor 3D del personaje X Bot"
    }
    private val jointOverlay = JointOverlayView(context)
    private val controlPanel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply {
            setColor(Color.argb(224, 28, 33, 40))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.argb(150, 135, 148, 162))
        }
        elevation = dp(5).toFloat()
    }

    private var modelViewer: ModelViewer? = null
    private var pendingModelFile: File? = null
    private var currentModelFile: File? = null
    private var rendering = false
    private var stylusManipulationEnabled = false
    private var skeletonVisible = true
    private var selectedJoint: String? = null
    private var jointEntities = LinkedHashMap<String, Int>()
    private val baseLocalTransforms = HashMap<String, FloatArray>()
    private val jointRotations = HashMap<String, FloatArray>()
    private var jointPoints = emptyList<JointPoint>()
    private var jointNameList = emptyList<String>()
    private var bindingControls = false

    private var jointSpinner: Spinner? = null
    private var axisSeekBars = arrayOfNulls<SeekBar>(3)
    private var axisValueLabels = arrayOfNulls<TextView>(3)
    private var statusLabel: TextView? = null
    private val axisColors = intArrayOf(
        Color.rgb(238, 92, 86),
        Color.rgb(97, 204, 133),
        Color.rgb(91, 157, 246)
    )

    private val renderCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!rendering || !isAttachedToWindow || visibility != View.VISIBLE) {
                rendering = false
                return
            }
            try {
                modelViewer?.render(frameTimeNanos)
                updateJointPositions()
                jointOverlay.invalidate()
            } catch (error: Exception) {
                statusLabel?.text = "Error de visualización 3D"
                rendering = false
                return
            }
            Choreographer.getInstance().postFrameCallbackDelayed(this, 16L)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)

        addView(modelSurface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(jointOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buildControls()
        addView(controlPanel, LayoutParams(dp(246), LayoutParams.WRAP_CONTENT, android.view.Gravity.RIGHT or android.view.Gravity.TOP).apply {
            rightMargin = dp(12)
            topMargin = dp(48)
        })

        modelSurface.setOnTouchListener { view, event ->
            val stylus = isStylusEvent(event)
            if (stylus && !stylusManipulationEnabled) {
                false
            } else {
                val viewer = ensureViewer()
                if (viewer != null) {
                    viewer.onTouch(view, event)
                    true
                } else {
                    false
                }
            }
        }
        jointOverlay.setOnJointSelected { name -> selectJoint(name) }
        jointOverlay.setOnJointDragged { name, dx, dy ->
            val current = rotationFor(name)
            setJointRotation(
                name,
                (current[0] - dy * 0.55f).coerceIn(-180f, 180f),
                current[1],
                (current[2] + dx * 0.55f).coerceIn(-180f, 180f)
            )
        }
    }

    private fun buildControls() {
        val title = TextView(context).apply {
            text = "X BOT  ·  POSE"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            includeFontPadding = false
        }
        controlPanel.addView(title, LinearLayout.LayoutParams(-1, dp(22)))

        statusLabel = TextView(context).apply {
            text = "Carga un modelo GLB"
            setTextColor(Color.rgb(180, 191, 203))
            textSize = 9f
            includeFontPadding = false
        }
        controlPanel.addView(statusLabel, LinearLayout.LayoutParams(-1, dp(18)))

        val selectorLabel = TextView(context).apply {
            text = "ARTICULACIÓN"
            setTextColor(Color.rgb(174, 187, 200))
            textSize = 8f
            includeFontPadding = false
        }
        controlPanel.addView(selectorLabel, LinearLayout.LayoutParams(-1, dp(15)))

        jointSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Sin modelo")
            )
            setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (!bindingControls && position in jointNameList.indices) {
                        selectJoint(jointNameList[position], updateSpinner = false)
                    }
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            })
        }
        controlPanel.addView(jointSpinner, LinearLayout.LayoutParams(-1, dp(34)))

        val axisNames = arrayOf("X", "Y", "Z")
        for (axis in 0..2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val axisLabel = TextView(context).apply {
                text = axisNames[axis]
                setTextColor(axisColors[axis])
                textSize = 11f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
            row.addView(axisLabel, LinearLayout.LayoutParams(dp(16), dp(27)))
            val seek = SeekBar(context).apply {
                max = 360
                progress = 180
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser || bindingControls) return
                        val selected = selectedJoint ?: return
                        val current = rotationFor(selected)
                        val value = progress - 180f
                        val next = current.copyOf()
                        next[axis] = value
                        setJointRotation(selected, next[0], next[1], next[2])
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) {}
                })
            }
            axisSeekBars[axis] = seek
            row.addView(seek, LinearLayout.LayoutParams(0, dp(27), 1f))
            val valueLabel = TextView(context).apply {
                text = "0°"
                setTextColor(Color.WHITE)
                textSize = 9f
                gravity = android.view.Gravity.RIGHT or android.view.Gravity.CENTER_VERTICAL
                includeFontPadding = false
            }
            axisValueLabels[axis] = valueLabel
            row.addView(valueLabel, LinearLayout.LayoutParams(dp(38), dp(27)))
            controlPanel.addView(row, LinearLayout.LayoutParams(-1, dp(28)))
        }

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val skeletonButton = smallButton("Huesos ✓") {
            skeletonVisible = !skeletonVisible
            jointOverlay.showSkeleton = skeletonVisible
            jointOverlay.invalidate()
        }
        buttons.addView(skeletonButton, LinearLayout.LayoutParams(0, dp(31), 1f).apply {
            rightMargin = dp(4)
        })
        val resetButton = smallButton("Restablecer") {
            selectedJoint?.let { name -> setJointRotation(name, 0f, 0f, 0f) }
        }
        buttons.addView(resetButton, LinearLayout.LayoutParams(0, dp(31), 1f))
        controlPanel.addView(buttons, LinearLayout.LayoutParams(-1, dp(34)))
    }

    private fun smallButton(label: String, action: () -> Unit): Button =
        Button(context).apply {
            text = label
            textSize = 9f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.rgb(59, 68, 78))
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1), Color.rgb(95, 108, 122))
            }
            setPadding(dp(3), 0, dp(3), 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            stateListAnimator = null
            setOnClickListener { action() }
        }

    fun isModelLoaded(): Boolean = currentModelFile?.isFile == true

    fun setStylusManipulationEnabled(enabled: Boolean) {
        stylusManipulationEnabled = enabled
    }

    fun isStylusManipulationEnabled(): Boolean = stylusManipulationEnabled

    fun setStatusText(message: String) {
        statusLabel?.text = message
    }

    fun loadModel(file: File) {
        require(file.isFile && file.length() > 20) { "El archivo GLB no existe o está vacío" }
        pendingModelFile = file
        currentModelFile = file
        val viewer = ensureViewer() ?: run {
            statusLabel?.text = "Esperando superficie 3D…"
            return
        }
        loadModelIntoViewer(viewer, file)
    }

    private fun ensureViewer(): ModelViewer? {
        if (modelViewer != null) return modelViewer
        if (!isAttachedToWindow || modelSurface.width <= 0 || modelSurface.height <= 0) return null
        return try {
            val viewer = ModelViewer(modelSurface)
            viewer.view.blendMode = FilamentView.BlendMode.TRANSLUCENT
            viewer.scene.skybox = null
            val clear = viewer.renderer.clearOptions
            clear.clear = true
            clear.clearColor[0] = 0f
            clear.clearColor[1] = 0f
            clear.clearColor[2] = 0f
            clear.clearColor[3] = 0f
            viewer.renderer.clearOptions = clear
            modelViewer = viewer
            pendingModelFile?.let { loadModelIntoViewer(viewer, it) }
            startRendering()
            viewer
        } catch (error: Exception) {
            statusLabel?.text = "No se pudo iniciar Filament"
            null
        }
    }

    private fun loadModelIntoViewer(viewer: ModelViewer, file: File) {
        try {
            val bytes = file.readBytes()
            if (bytes.size < 20 || bytes[0] != 'g'.code.toByte() ||
                bytes[1] != 'l'.code.toByte() || bytes[2] != 'T'.code.toByte() ||
                bytes[3] != 'F'.code.toByte()) {
                throw IllegalArgumentException("El archivo no es un GLB válido")
            }
            val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            buffer.put(bytes)
            buffer.flip()
            viewer.loadModelGlb(buffer)
            viewer.transformToUnitCube()
            baseLocalTransforms.clear()
            jointRotations.clear()
            jointEntities.clear()
            jointNameList = emptyList()
            selectedJoint = null
            statusLabel?.text = "Cargando personaje…"
            postDelayed({ collectSkeleton(viewer) }, 250L)
        } catch (error: Exception) {
            statusLabel?.text = "Error al cargar el modelo: ${error.message ?: "GLB"}"
        }
    }

    private fun collectSkeleton(viewer: ModelViewer) {
        val asset = viewer.asset ?: run {
            statusLabel?.text = "No se pudo leer el esqueleto"
            return
        }
        try {
            val instance = asset.instance
            val skinCount = instance.skinCount
            if (skinCount <= 0) throw IllegalStateException("El modelo no contiene un esqueleto")
            val transformManager = viewer.engine.transformManager
            val jointArray = instance.getJointsAt(0)
            jointArray.forEach { entity ->
                val name = asset.getName(entity) ?: return@forEach
                if (!transformManager.hasComponent(entity)) return@forEach
                val transformInstance = transformManager.getInstance(entity)
                jointEntities[name] = entity
                baseLocalTransforms[name] = transformManager.getTransform(transformInstance, FloatArray(16)).copyOf()
                jointRotations[name] = floatArrayOf(0f, 0f, 0f)
            }
            jointNameList = jointEntities.keys.toList()
            if (jointNameList.isEmpty()) throw IllegalStateException("No se encontraron articulaciones")
            jointOverlay.setJointNames(jointNameList)
            jointSpinner?.adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                jointNameList.map { it.removePrefix("mixamorig:") }
            )
            // Seed the initial skinning matrices once; auto-play stays disabled for posing.
            viewer.animator?.updateBoneMatrices()
            val preferred = jointNameList.indexOfFirst { it.endsWith("Spine2") }
                .takeIf { it >= 0 } ?: 0
            selectJoint(jointNameList[preferred])
            statusLabel?.text = "Personaje listo · ${jointNameList.size} huesos"
            updateJointPositions()
        } catch (error: Exception) {
            statusLabel?.text = "Error de esqueleto: ${error.message ?: "desconocido"}"
        }
    }

    private fun rotationFor(name: String): FloatArray =
        jointRotations[name]?.copyOf() ?: floatArrayOf(0f, 0f, 0f)

    private fun setJointRotation(name: String, x: Float, y: Float, z: Float) {
        val base = baseLocalTransforms[name] ?: return
        val entity = jointEntities[name] ?: return
        val viewer = modelViewer ?: return
        val rx = FloatArray(16)
        val ry = FloatArray(16)
        val rz = FloatArray(16)
        val rotation = FloatArray(16)
        val partial = FloatArray(16)
        Matrix.setIdentityM(rx, 0)
        Matrix.setIdentityM(ry, 0)
        Matrix.setIdentityM(rz, 0)
        Matrix.setRotateM(rx, 0, x, 1f, 0f, 0f)
        Matrix.setRotateM(ry, 0, y, 0f, 1f, 0f)
        Matrix.setRotateM(rz, 0, z, 0f, 0f, 1f)
        Matrix.multiplyMM(partial, 0, rx, 0, ry, 0)
        Matrix.multiplyMM(rotation, 0, partial, 0, rz, 0)
        val result = FloatArray(16)
        Matrix.multiplyMM(result, 0, base, 0, rotation, 0)
        val tm = viewer.engine.transformManager
        tm.setTransform(tm.getInstance(entity), result)
        // Filament's ModelViewer skips automatic bone updates while animations are disabled.
        // Recompute the skinning matrices immediately after a manual joint edit.
        viewer.animator?.updateBoneMatrices()
        jointRotations[name] = floatArrayOf(x, y, z)
        if (selectedJoint == name) updateRotationControls()
        updateJointPositions()
        jointOverlay.invalidate()
    }

    private fun selectJoint(name: String, updateSpinner: Boolean = true) {
        if (!jointEntities.containsKey(name)) return
        selectedJoint = name
        jointOverlay.selectedJoint = name
        if (updateSpinner) {
            val index = jointNameList.indexOf(name)
            if (index >= 0 && jointSpinner?.selectedItemPosition != index) {
                bindingControls = true
                jointSpinner?.setSelection(index, false)
                bindingControls = false
            }
        }
        updateRotationControls()
        jointOverlay.invalidate()
    }

    private fun updateRotationControls() {
        val selected = selectedJoint ?: return
        val values = rotationFor(selected)
        bindingControls = true
        for (axis in 0..2) {
            val value = values[axis].toInt().coerceIn(-180, 180)
            axisSeekBars[axis]?.progress = value + 180
            axisValueLabels[axis]?.text = "${value}°"
        }
        bindingControls = false
    }

    private fun updateJointPositions() {
        val viewer = modelViewer ?: return
        if (jointEntities.isEmpty() || modelSurface.width <= 0 || modelSurface.height <= 0) return
        val tm = viewer.engine.transformManager
        val viewMatrix = viewer.camera.getViewMatrix(FloatArray(16))
        val projectionMatrix = viewer.camera.getProjectionMatrix(DoubleArray(16)).map { it.toFloat() }.toFloatArray()
        val viewProjection = FloatArray(16)
        Matrix.multiplyMM(viewProjection, 0, projectionMatrix, 0, viewMatrix, 0)

        val namesByEntity = jointEntities.entries.associate { it.value to it.key }
        val points = ArrayList<JointPoint>(jointEntities.size)
        val world = FloatArray(16)
        val point = FloatArray(4)
        val clip = FloatArray(4)
        jointEntities.forEach { (name, entity) ->
            if (!tm.hasComponent(entity)) return@forEach
            val instance = tm.getInstance(entity)
            tm.getWorldTransform(instance, world)
            point[0] = world[12]
            point[1] = world[13]
            point[2] = world[14]
            point[3] = 1f
            Matrix.multiplyMV(clip, 0, viewProjection, 0, point, 0)
            if (clip[3] <= 0.0001f) return@forEach
            val ndcX = clip[0] / clip[3]
            val ndcY = clip[1] / clip[3]
            if (ndcX !in -1.2f..1.2f || ndcY !in -1.2f..1.2f) return@forEach
            val sx = (ndcX * 0.5f + 0.5f) * width
            val sy = (1f - (ndcY * 0.5f + 0.5f)) * height
            val parentEntity = tm.getParent(instance)
            val parentName = namesByEntity[parentEntity]
            points.add(JointPoint(name, sx, sy, parentName))
        }
        jointPoints = points
        jointOverlay.updatePoints(points)
    }

    private fun isStylusEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_STYLUS)) return true
        for (index in 0 until event.pointerCount) {
            val type = event.getToolType(index)
            if (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER) return true
        }
        return false
    }

    fun clearJointSelection() {
        selectedJoint = null
        jointOverlay.selectedJoint = null
        jointOverlay.invalidate()
    }

    fun resetCamera() {
        // Restore the character's bind pose; the orbit camera remains under direct touch control.
        jointEntities.keys.forEach { setJointRotation(it, 0f, 0f, 0f) }
    }

    fun pause3D() {
        stopRendering()
    }

    fun resume3D() {
        if (visibility == View.VISIBLE) {
            ensureViewer()
            startRendering()
        }
    }

    private fun startRendering() {
        if (rendering || !isAttachedToWindow || visibility != View.VISIBLE) return
        rendering = true
        Choreographer.getInstance().postFrameCallback(renderCallback)
    }

    private fun stopRendering() {
        rendering = false
        Choreographer.getInstance().removeFrameCallback(renderCallback)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { ensureViewer(); startRendering() }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE) {
            post { ensureViewer(); startRendering() }
        } else {
            stopRendering()
        }
    }

    override fun onDetachedFromWindow() {
        stopRendering()
        modelViewer = null // ModelViewer destroys itself from TextureView's detach callback.
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private inner class JointOverlayView(context: Context) : View(context) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(165, 90, 190, 228)
            strokeWidth = dp(1).toFloat()
            style = Paint.Style.STROKE
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private var points = emptyList<JointPoint>()
        var selectedJoint: String? = null
        var showSkeleton = true
        private var activeDragJoint: String? = null
        private var lastX = 0f
        private var lastY = 0f
        private var jointSelected: ((String) -> Unit)? = null
        private var jointDragged: ((String, Float, Float) -> Unit)? = null

        fun setOnJointSelected(callback: (String) -> Unit) { jointSelected = callback }
        fun setOnJointDragged(callback: (String, Float, Float) -> Unit) { jointDragged = callback }
        fun setJointNames(names: List<String>) { invalidate() }
        fun updatePoints(value: List<JointPoint>) { points = value }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (showSkeleton) {
                val byName = points.associateBy { it.name }
                points.forEach { point ->
                    val parent = point.parent?.let { byName[it] } ?: return@forEach
                    linePaint.color = Color.argb(150, 99, 182, 220)
                    canvas.drawLine(point.x, point.y, parent.x, parent.y, linePaint)
                }
            }
            points.forEach { point ->
                val selected = point.name == selectedJoint
                dotPaint.color = if (selected) Color.rgb(255, 190, 75) else Color.argb(220, 230, 239, 247)
                canvas.drawCircle(point.x, point.y, if (selected) dp(5.5f) else dp(3.3f), dotPaint)
                if (selected) {
                    ringPaint.color = Color.rgb(255, 190, 75)
                    canvas.drawCircle(point.x, point.y, dp(10f), ringPaint)
                }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (isStylusEvent(event) && !stylusManipulationEnabled) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = findJoint(event.x, event.y) ?: return false
                    activeDragJoint = hit
                    lastX = event.x
                    lastY = event.y
                    selectedJoint = hit
                    jointSelected?.invoke(hit)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val active = activeDragJoint ?: return false
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    jointDragged?.invoke(active, dx, dy)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeDragJoint = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return activeDragJoint != null
        }

        private fun findJoint(x: Float, y: Float): String? {
            var nearest: String? = null
            var nearestDistance = dp(20f) * dp(20f)
            points.forEach { point ->
                val dx = point.x - x
                val dy = point.y - y
                val distance = dx * dx + dy * dy
                if (distance <= nearestDistance) {
                    nearestDistance = distance
                    nearest = point.name
                }
            }
            return nearest
        }
    }

    private fun dp(value: Float): Float = value * density
}
