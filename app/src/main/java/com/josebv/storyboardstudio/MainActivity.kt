package com.josebv.storyboardstudio

// BV Storyboarder 0.9.143 - lasso perspective transform, anchored zoom and fullscreen controls.

import android.graphics.RectF
import com.caverock.androidsvg.SVG
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.FilterOutputStream
import java.io.InputStreamReader
import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.Deflater
import java.util.concurrent.Executors
import java.util.concurrent.Future
import android.util.Base64
import android.util.Base64InputStream
import android.util.JsonReader
import android.util.JsonToken
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class StrokeHistoryPatch(
    val frame: Int,
    val layer: Int,
    val left: Int,
    val top: Int,
    val beforeBitmap: Bitmap,
    val afterBitmap: Bitmap
)

data class StoredStrokeHistoryPatch(
    val frame: Int,
    val layer: Int,
    val left: Int,
    val top: Int,
    val beforeFile: File,
    val afterFile: File
)

private data class HistoryPatchNode(
    val patch: StoredStrokeHistoryPatch,
    val previous: HistoryPatchNode?
)

private data class HistoryCheckpoint(
    val baseFile: File,
    val patchTail: HistoryPatchNode?,
    val lastStrokePatch: StoredStrokeHistoryPatch?
)

internal data class SaveBitmapEntry(val archivePath: String, val bitmap: Bitmap? = null, val file: File? = null)
private data class ProjectSaveSnapshot(val manifest: String, val entries: List<SaveBitmapEntry>, val directory: File) {
    fun dispose() {
        entries.forEach { it.bitmap?.let { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() } }
        directory.deleteRecursively()
    }
}
private data class PendingHistorySnapshot(val file: File, val snapshot: ProjectSaveSnapshot, val generation: Long, val onComplete: () -> Unit)

private fun android.content.Context.showCenteredToast(message: CharSequence, duration: Int = Toast.LENGTH_SHORT) {
    Toast.makeText(this, message, duration).apply {
        setGravity(Gravity.CENTER, 0, 0)
    }.show()
}

class MainActivity : Activity() {
    companion object { private const val REQUEST_IMAGE = 8042; private const val REQUEST_SRT = 8043; private const val REQUEST_SESSION = 8044 }
    private lateinit var drawing: DrawingView
    private lateinit var timelineView: TimelineView
    private lateinit var status: TextView
    private var headerBrandLabel: TextView? = null
    private var brandLoadingAnimator: android.animation.ValueAnimator? = null
    private var activeHeaderLoads = 0
    private lateinit var durationLabel: TextView
    private lateinit var playPauseButton: Button
    private lateinit var shotLabel: TextView
    private lateinit var timelineZoomSeek: HorizontalSliderView
    private var headerStatusMessage: String = ""
    private var paletteDialog: AlertDialog? = null
    private var mediaPlayer: MediaPlayer? = null
    private var sequencePlaying = false
    private var sequenceStartUptime = 0L
    private var sequenceStartPosition = 0
    private val appStorageDirectory by lazy {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "BVStoryBoarder")
    }
    private val sessionFile by lazy { File(appStorageDirectory, "Autosave/session.sbd") }
    private val sessionsDirectory by lazy { File(appStorageDirectory, "sessions") }
    private val exportsDirectory by lazy { File(appStorageDirectory, "Exports/PNG") }
    private val pdfDirectory by lazy { File(appStorageDirectory, "Exports/PDF") }
    private var restoringSession = false
    private var autosaveDirty = false
    private var autosaveScheduled = false
    private var versionAutosaveDirty = false
    private var projectSaveGeneration = 0L
    private var sessionSaveInProgress = false
    private var sessionSaveQueued = false
    private var sessionSaveQueuedShowMessage = false
    private val projectSaveExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "StoryboardProjectSave").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private var versionAutosaveScheduled = false
    private var lastAutosaveChangeUptime = 0L
    private val autosaveIntervalMs = 180_000L
    private val autosaveIdleDelayMs = 5_000L
    private val autosaveVersionsDirectory by lazy { File(appStorageDirectory, "Autosave/Versions") }
    private var audioUri: Uri? = null
    private var audioDurationMs = 0
    private var audioActionButton: View? = null
    private var cutModeButton: Button? = null
    private var activeToolButton: Button? = null
    private var pencilToolButton: Button? = null
    private var eraserToolButton: Button? = null
    private var pressureToolButton: Button? = null
    private var lassoToolButton: Button? = null
    private var referenceImageVisibilityButton: Button? = null
    private var referenceImageTransformButton: Button? = null
    private var referenceTransformActions: View? = null
    private var foregroundVisibilityButton: Button? = null
    private var backgroundVisibilityButton: Button? = null
    private var referenceImageOpacitySlider: HorizontalSliderView? = null
    private var referenceImageOpacityLabel: TextView? = null
    private var backgroundPencilToolButton: Button? = null
    private var backgroundEraserToolButton: Button? = null
    private var thirdPencilToolButton: Button? = null
    private var thirdEraserToolButton: Button? = null
    private var thirdVisibilityButton: Button? = null
    private var foregroundPixelSelectionButton: Button? = null
    private var backgroundPixelSelectionButton: Button? = null
    private var thirdPixelSelectionButton: Button? = null
    private var eyedropperToolButton: Button? = null
    private var paperColorIndicator: View? = null
    private var waveform = FloatArray(0)
    private val recentColors = mutableListOf<Int>()
    private var recentColorContainer: LinearLayout? = null
    private var inlineColorPicker: HueSatValPickerView? = null
    private var selectedColorIndicator: View? = null
    private var selectionActionsView: View? = null
    private var brushSizeSlider: HorizontalSliderView? = null
    private var brushOpacitySlider: HorizontalSliderView? = null
    private var fullscreenMode = false
    private var fullscreenHeader: View? = null
    private var fullscreenSidebar: View? = null
    private var fullscreenTimeline: View? = null
    private var fullscreenSliderRail: View? = null
    private var showPanelsButton: Button? = null
    private var fullscreenCanvasArea: FrameLayout? = null
    private var playbackToolbarParent: LinearLayout? = null
    private var playbackControlsHolder: FrameLayout? = null
    private val fullscreenPencilButtons = mutableListOf<Pair<Int, Button>>()
    private var fullscreenPencilDock: View? = null
    private var fullscreenEyedropperButton: Button? = null
    private var fullscreenColorDock: LinearLayout? = null
    private val pendingHistorySnapshots = ArrayDeque<PendingHistorySnapshot>()
    private var historySnapshotWriteInProgress = false
    private var historyResetGeneration = 0L
    private var stylusSideButtonDown = false

    private val frameDurations = mutableListOf(3000)
    private var currentFrame = 0
    private var projectName = "Mi storyboard"
    private lateinit var projectTitleLabel: TextView
    private var updatingFromPlayback = false
    private val historyDirectory by lazy { File(cacheDir, "storyboard_history").apply { mkdirs() } }
    private val undoHistory = ArrayDeque<HistoryCheckpoint>()
    private val redoHistory = ArrayDeque<HistoryCheckpoint>()
    private var restoringHistory = false
    private var lastHistoryCheckpoint: HistoryCheckpoint? = null
    private var activeSessionAssetDirectory: File? = null
    private var historyFileCounter = 0L
    private val maxHistorySteps = 100
    private val historyExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "StoryboardHistory").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val historyCompactionExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "StoryboardHistoryCompact").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private data class PendingStrokeHistory(
        val patch: StoredStrokeHistoryPatch,
        val future: Future<*>
    )
    private val pendingStrokeHistory = ArrayDeque<PendingStrokeHistory>()
    private var historyRevision = 0L
    private var historyCompactionInProgress = false

    /** History checkpoints are ZIP streams of a small manifest plus PNG files.
     *  No full-project Base64 strings are created in memory. */
    private fun storeHistoryState(): File {
        if (!historyDirectory.exists()) historyDirectory.mkdirs()
        val file = File(historyDirectory, "history_${SystemClock.uptimeMillis()}_${historyFileCounter++}.zip")
        val temp = File(historyDirectory, file.name + ".writing")
        val manifest = JSONObject()
        val durations = JSONArray()
        frameDurations.forEach { durations.put(it) }
        manifest.put("durations", durations)
        manifest.put("drawing", drawing.toJson(includeBitmapData = false))
        ZipOutputStream(FileOutputStream(temp).buffered()).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            drawing.writeFramePngEntries(zip)
        }
        if (!temp.renameTo(file)) {
            temp.delete()
            throw java.io.IOException("No se pudo finalizar el punto de historial")
        }
        return file
    }

    private fun trimHistory(queue: ArrayDeque<HistoryCheckpoint>) {
        while (queue.size > maxHistorySteps) queue.removeFirst()
    }

    private fun clearHistoryFiles(queue: ArrayDeque<HistoryCheckpoint>) {
        queue.clear()
    }

    private fun cleanupHistoryFiles() {
        if (historyCompactionInProgress) return
        val retained = mutableSetOf<String>()
        fun retainPatch(patch: StoredStrokeHistoryPatch) {
            retained.add(patch.beforeFile.absolutePath)
            retained.add(patch.afterFile.absolutePath)
            retained.add(patch.beforeFile.absolutePath + ".writing")
            retained.add(patch.afterFile.absolutePath + ".writing")
        }
        fun retain(checkpoint: HistoryCheckpoint?) {
            if (checkpoint == null) return
            retained.add(checkpoint.baseFile.absolutePath)
            var node = checkpoint.patchTail
            while (node != null) {
                retainPatch(node.patch)
                node = node.previous
            }
        }
        retain(lastHistoryCheckpoint)
        undoHistory.forEach { retain(it) }
        redoHistory.forEach { retain(it) }
        pendingStrokeHistory.forEach { retainPatch(it.patch) }
        historyDirectory.listFiles()?.forEach { file ->
            if (file.absolutePath !in retained) file.delete()
        }
    }

    private fun historyPatches(checkpoint: HistoryCheckpoint): List<StoredStrokeHistoryPatch> {
        val result = mutableListOf<StoredStrokeHistoryPatch>()
        var node = checkpoint.patchTail
        while (node != null) {
            result.add(node.patch)
            node = node.previous
        }
        result.reverse()
        return result
    }

    private fun compactHistoryArchive(baseFile: File, patches: List<StoredStrokeHistoryPatch>): File {
        val stamp = SystemClock.uptimeMillis()
        val workDirectory = File(historyDirectory, "compact_work_$stamp")
        val outputFile = File(historyDirectory, "history_compacted_$stamp.zip")
        val tempFile = File(historyDirectory, outputFile.name + ".writing")
        workDirectory.deleteRecursively()
        if (!workDirectory.mkdirs()) throw java.io.IOException("No se pudo crear el área temporal de compactación")
        try {
            ZipInputStream(baseFile.inputStream().buffered()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val normalized = entry.name.replace('\\', '/')
                    if (normalized.startsWith("/") || normalized.split('/').any { it == ".." }) {
                        throw java.io.IOException("El historial contiene una ruta inválida")
                    }
                    val destination = File(workDirectory, normalized)
                    val rootPath = workDirectory.canonicalPath + File.separator
                    if (!destination.canonicalPath.startsWith(rootPath)) {
                        throw java.io.IOException("Ruta de historial fuera del directorio temporal")
                    }
                    if (entry.isDirectory) destination.mkdirs() else {
                        destination.parentFile?.mkdirs()
                        FileOutputStream(destination).use { output -> input.copyTo(output, 64 * 1024) }
                    }
                    input.closeEntry()
                }
            }
            val patchGroups = patches.groupBy { it.frame to it.layer }
            patchGroups.forEach { (key, layerPatches) ->
                val frameIndex = key.first
                val relativePath = when (key.second) {
                    0 -> "frames/frame_${frameIndex}.png"
                    1 -> "frames/background/frame_${frameIndex}.png"
                    2 -> "frames/third_layer/frame_${frameIndex}.png"
                    else -> throw java.io.IOException("Capa de historial desconocida: ${key.second}")
                }
                val targetFile = File(workDirectory, relativePath)
                targetFile.parentFile?.mkdirs()
                val target = if (targetFile.isFile) {
                    val decoded = BitmapFactory.decodeFile(targetFile.absolutePath)
                        ?: throw java.io.IOException("No se pudo leer la capa base durante la compactación")
                    try {
                        decoded.copy(Bitmap.Config.ARGB_8888, true)
                            ?: throw java.io.IOException("No se pudo preparar la capa base para compactar")
                    } finally {
                        if (!decoded.isRecycled) decoded.recycle()
                    }
                } else {
                    Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
                }
                val paint = Paint().apply {
                    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
                }
                try {
                    layerPatches.forEach { patch ->
                        val image = BitmapFactory.decodeFile(patch.afterFile.absolutePath)
                            ?: throw java.io.IOException("No se pudo leer un parche durante la compactación")
                        try {
                            Canvas(target).drawBitmap(image, patch.left.toFloat(), patch.top.toFloat(), paint)
                        } finally {
                            if (!image.isRecycled) image.recycle()
                        }
                    }
                    val layerTemp = File(targetFile.parentFile, targetFile.name + ".compact")
                    FileOutputStream(layerTemp).use { output ->
                        if (!target.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            throw java.io.IOException("No se pudo compactar una capa del historial")
                        }
                        output.flush()
                    }
                    val backup = File(targetFile.parentFile, targetFile.name + ".compact.bak")
                    if (backup.exists()) backup.delete()
                    if (targetFile.exists() && !targetFile.renameTo(backup)) {
                        layerTemp.delete()
                        throw java.io.IOException("No se pudo proteger una capa durante la compactación")
                    }
                    if (!layerTemp.renameTo(targetFile)) {
                        if (backup.exists()) backup.renameTo(targetFile)
                        layerTemp.delete()
                        throw java.io.IOException("No se pudo finalizar una capa compactada")
                    }
                    backup.delete()
                } finally {
                    paint.xfermode = null
                    if (!target.isRecycled) target.recycle()
                }
            }
            // The original base may not yet declare a background/third-layer PNG
            // when the first stroke on that layer was recorded. Add archive references
            // for every layer image that has just been materialized.
            val manifestFile = File(workDirectory, "manifest.json")
            val manifestRoot = JSONObject(manifestFile.readText(Charsets.UTF_8))
            val drawingManifest = manifestRoot.optJSONObject("drawing")
                ?: throw java.io.IOException("El punto base no contiene los datos del lienzo")
            val frameArray = drawingManifest.optJSONArray("frames") ?: JSONArray().also {
                drawingManifest.put("frames", it)
            }
            patchGroups.keys.forEach { key ->
                val frameIndex = key.first
                var frameObject: JSONObject? = null
                for (index in 0 until frameArray.length()) {
                    val candidate = frameArray.optJSONObject(index) ?: continue
                    if (candidate.optInt("index", -1) == frameIndex) {
                        frameObject = candidate
                        break
                    }
                }
                if (frameObject == null) {
                    frameObject = JSONObject().apply {
                        put("index", frameIndex)
                        put("paperColor", drawingManifest.optInt("paperColor", Color.WHITE))
                        put("foregroundVisible", true)
                        put("backgroundVisible", true)
                        put("thirdVisible", true)
                    }
                    frameArray.put(frameObject)
                }
                when (key.second) {
                    0 -> frameObject.put("bitmapEntry", "frames/frame_${frameIndex}.png")
                    1 -> frameObject.put("backgroundBitmapEntry", "background/frame_${frameIndex}.png")
                    2 -> frameObject.put("thirdLayerBitmapEntry", "third_layer/frame_${frameIndex}.png")
                }
            }
            FileOutputStream(manifestFile).buffered().use { it.write(manifestRoot.toString().toByteArray(Charsets.UTF_8)) }

            ZipOutputStream(FileOutputStream(tempFile).buffered()).use { output ->
                output.setLevel(Deflater.BEST_SPEED)
                workDirectory.walkTopDown().filter { it.isFile }.forEach { file ->
                    val relative = file.relativeTo(workDirectory).invariantSeparatorsPath
                    output.putNextEntry(ZipEntry(relative))
                    file.inputStream().buffered().use { it.copyTo(output, 64 * 1024) }
                    output.closeEntry()
                }
            }
            if (!tempFile.isFile || tempFile.length() <= 0L || !tempFile.renameTo(outputFile)) {
                throw java.io.IOException("No se pudo finalizar el nuevo punto base del historial")
            }
            return outputFile
        } catch (error: Exception) {
            tempFile.delete()
            outputFile.delete()
            throw error
        } finally {
            workDirectory.deleteRecursively()
        }
    }

    private fun maybeScheduleHistoryCompaction() {
        if (historyCompactionInProgress || pendingStrokeHistory.isNotEmpty() ||
            redoHistory.isNotEmpty() || undoHistory.size < maxHistorySteps) return
        val oldest = undoHistory.firstOrNull() ?: return
        val current = lastHistoryCheckpoint ?: return
        val base = oldest.baseFile
        if (current.baseFile != base || oldest.patchTail == null) return
        val retained = undoHistory.toList() + current
        if (retained.any { it.baseFile != base }) return
        var chainLength = 0
        var node = current.patchTail
        while (node != null && chainLength <= maxHistorySteps) {
            chainLength++
            node = node.previous
        }
        if (chainLength <= maxHistorySteps) return
        val cutNode = oldest.patchTail
        fun descendsFromCut(tail: HistoryPatchNode?): Boolean {
            var cursor = tail
            while (cursor != null) {
                if (cursor === cutNode) return true
                cursor = cursor.previous
            }
            return false
        }
        if (retained.any { !descendsFromCut(it.patchTail) }) return
        val prefixPatches = historyPatches(oldest)
        if (prefixPatches.isEmpty()) return
        val revision = historyRevision
        historyCompactionInProgress = true
        try {
            historyCompactionExecutor.execute {
                var compactedBase: File? = null
                var failure: Throwable? = null
                try {
                    compactedBase = compactHistoryArchive(base, prefixPatches)
                } catch (error: Throwable) {
                    failure = error
                    android.util.Log.w("StoryboardStudio", "History compaction skipped", error)
                }
                handler.post {
                    val canCommit = failure == null && compactedBase != null &&
                        historyRevision == revision && !isFinishing && !isDestroyed &&
                        pendingStrokeHistory.isEmpty() && redoHistory.isEmpty() &&
                        undoHistory.firstOrNull() === oldest && lastHistoryCheckpoint === current &&
                        undoHistory.all { it.baseFile == base } && lastHistoryCheckpoint?.baseFile == base
                    if (canCommit) {
                        try {
                            val rebuilt = java.util.IdentityHashMap<HistoryPatchNode, HistoryPatchNode>()
                            fun rebaseTail(source: HistoryPatchNode?): HistoryPatchNode? {
                                if (source == null || source === cutNode) return null
                                rebuilt[source]?.let { return it }
                                val previous = source.previous
                                    ?: throw IllegalStateException("La cadena no comparte el punto de compactación")
                                val rebased = HistoryPatchNode(source.patch, rebaseTail(previous))
                                rebuilt[source] = rebased
                                return rebased
                            }
                            val newBase = compactedBase!!
                            val rebasedUndo = undoHistory.map { checkpoint ->
                                HistoryCheckpoint(
                                    newBase,
                                    rebaseTail(checkpoint.patchTail),
                                    if (checkpoint === oldest) null else checkpoint.lastStrokePatch
                                )
                            }
                            val rebasedCurrent = HistoryCheckpoint(newBase, rebaseTail(current.patchTail), current.lastStrokePatch)
                            undoHistory.clear()
                            rebasedUndo.forEach { undoHistory.addLast(it) }
                            lastHistoryCheckpoint = rebasedCurrent
                            historyRevision++
                        } catch (error: Exception) {
                            compactedBase?.delete()
                            android.util.Log.e("StoryboardStudio", "Could not rebase compacted history", error)
                        }
                    } else {
                        compactedBase?.delete()
                    }
                    historyCompactionInProgress = false
                    cleanupHistoryFiles()
                }
            }
        } catch (error: Exception) {
            historyCompactionInProgress = false
            android.util.Log.w("StoryboardStudio", "Could not schedule history compaction", error)
        }
    }

    private fun clearStaleHistoryFiles() {
        try { historyDirectory.listFiles()?.forEach { if (it.isDirectory) it.deleteRecursively() else it.delete() } }
        catch (e: Exception) {
            android.util.Log.w("StoryboardStudio", "Could not clear temporary history", e)
        }
    }

    private fun extractArchive(archive: File): Pair<JSONObject, File> {
        val directory = File(cacheDir, "session_unpack_${SystemClock.uptimeMillis()}").apply {
            deleteRecursively(); mkdirs()
        }
        var manifest: JSONObject? = null
        try {
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.replace('\\', '/')
                    if (name.startsWith("/") || name.split('/').any { it == ".." }) {
                        throw IllegalArgumentException("El archivo de sesión contiene una ruta inválida")
                    }
                    val out = File(directory, name)
                    if (entry.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        if (name == "manifest.json") {
                            val text = zip.readBytes().toString(Charsets.UTF_8)
                            manifest = JSONObject(text)
                        } else {
                            FileOutputStream(out).use { target -> zip.copyTo(target, 64 * 1024) }
                        }
                    }
                    zip.closeEntry()
                }
            }
            return (manifest ?: throw IllegalArgumentException("El archivo no contiene manifest.json")) to directory
        } catch (e: Exception) {
            directory.deleteRecursively()
            throw e
        }
    }

    private fun createProjectSaveSnapshot(): ProjectSaveSnapshot {
        val directory = File(cacheDir, "project_save_${SystemClock.uptimeMillis()}_${java.util.UUID.randomUUID()}")
        if (!directory.mkdirs()) throw java.io.IOException("No se pudo preparar la instantánea del proyecto")
        return try {
            val manifest = buildSessionJson(includeBitmapData = false).toString()
            ProjectSaveSnapshot(manifest, drawing.createSaveBitmapSnapshot(directory), directory)
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
        }
    }

    private fun writeProjectArchive(destination: File, snapshot: ProjectSaveSnapshot) {
        val parent = destination.parentFile ?: throw IllegalStateException("Carpeta de destino inválida")
        if (!parent.exists() && !parent.mkdirs()) throw IllegalStateException("No se pudo crear la carpeta de guardado")
        val temp = File(parent, destination.name + ".writing")
        if (temp.exists() && !temp.delete()) throw java.io.IOException("No se pudo limpiar el guardado temporal anterior")
        try {
            ZipOutputStream(FileOutputStream(temp).buffered()).use { zip ->
                zip.setLevel(Deflater.BEST_SPEED)
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(snapshot.manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                snapshot.entries.forEach { entry ->
                    zip.putNextEntry(ZipEntry(entry.archivePath))
                    when {
                        entry.bitmap != null && !entry.bitmap.isRecycled -> {
                            if (!entry.bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) {
                                throw java.io.IOException("No se pudo comprimir ${entry.archivePath}")
                            }
                        }
                        entry.file != null && entry.file.isFile -> entry.file.inputStream().buffered().use { it.copyTo(zip, 64 * 1024) }
                        else -> throw java.io.IOException("Falta un recurso de la instantánea: ${entry.archivePath}")
                    }
                    zip.closeEntry()
                }
            }
            if (!temp.isFile || temp.length() <= 0L) throw java.io.IOException("El archivo temporal quedó vacío")
            val backup = File(parent, destination.name + ".bak")
            if (backup.exists() && !backup.delete()) throw java.io.IOException("No se pudo reemplazar el respaldo anterior")
            if (destination.exists() && !destination.renameTo(backup)) throw java.io.IOException("No se pudo proteger la sesión anterior")
            if (!temp.renameTo(destination)) {
                if (backup.exists()) backup.renameTo(destination)
                throw java.io.IOException("No se pudo finalizar el guardado")
            }
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    private fun writeProjectArchiveAsync(destination: File, onComplete: (Exception?) -> Unit) {
        beginHeaderLoading()
        val snapshot = try { createProjectSaveSnapshot() } catch (error: Exception) {
            endHeaderLoading()
            onComplete(error)
            return
        }
        try {
            projectSaveExecutor.execute {
                var failure: Exception? = null
                try { writeProjectArchive(destination, snapshot) } catch (error: Exception) { failure = error }
                finally { snapshot.dispose() }
                handler.post {
                    endHeaderLoading()
                    if (!isDestroyed) onComplete(failure)
                }
            }
        } catch (error: Exception) {
            snapshot.dispose()
            endHeaderLoading()
            onComplete(error)
        }
    }

    private fun readJsonValue(reader: JsonReader): Any? = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            val value = JSONObject(); reader.beginObject()
            while (reader.hasNext()) value.put(reader.nextName(), readJsonValue(reader))
            reader.endObject(); value
        }
        JsonToken.BEGIN_ARRAY -> {
            val value = JSONArray(); reader.beginArray()
            while (reader.hasNext()) value.put(readJsonValue(reader))
            reader.endArray(); value
        }
        JsonToken.STRING -> reader.nextString()
        JsonToken.NUMBER -> {
            val number = reader.nextString()
            if (number.contains('.') || number.contains('e', true)) number.toDoubleOrNull() ?: 0.0
            else number.toLongOrNull() ?: 0L
        }
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
        else -> throw IllegalArgumentException("Contenido JSON inesperado")
    }

    private fun readLegacyFrameArray(reader: JsonReader, framesDirectory: File): JSONArray {
        val frames = JSONArray(); reader.beginArray(); var fallbackIndex = 0
        while (reader.hasNext()) {
            val frame = JSONObject(); var bitmapPayload: String? = null
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (name == "bitmap" && reader.peek() == JsonToken.STRING) bitmapPayload = reader.nextString()
                else frame.put(name, readJsonValue(reader))
            }
            reader.endObject()
            val index = frame.optInt("index", fallbackIndex)
            if (!bitmapPayload.isNullOrBlank()) {
                if (!framesDirectory.exists()) framesDirectory.mkdirs()
                val bitmapFile = File(framesDirectory, "frame_${index}.png")
                val encoded = bitmapPayload!!.toByteArray(Charsets.US_ASCII)
                Base64InputStream(ByteArrayInputStream(encoded), Base64.DEFAULT).use { input ->
                    FileOutputStream(bitmapFile).use { output -> input.copyTo(output, 64 * 1024) }
                }
                frame.put("bitmapEntry", "frames/frame_${index}.png")
            }
            frames.put(frame); fallbackIndex++
        }
        reader.endArray(); return frames
    }

    private fun readLegacyDrawing(reader: JsonReader, framesDirectory: File): JSONObject {
        val drawingObject = JSONObject(); reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name == "frames" && reader.peek() == JsonToken.BEGIN_ARRAY) {
                drawingObject.put("frames", readLegacyFrameArray(reader, framesDirectory))
            } else drawingObject.put(name, readJsonValue(reader))
        }
        reader.endObject(); return drawingObject
    }

    private fun readLegacySessionFile(file: File): Pair<JSONObject, File> {
        val unpacked = File(cacheDir, "legacy_session_${SystemClock.uptimeMillis()}").apply { deleteRecursively(); mkdirs() }
        val framesDirectory = File(unpacked, "frames")
        val root = JSONObject()
        try {
            JsonReader(InputStreamReader(file.inputStream().buffered(), Charsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name == "drawing" && reader.peek() == JsonToken.BEGIN_OBJECT) {
                        root.put("drawing", readLegacyDrawing(reader, framesDirectory))
                    } else root.put(name, readJsonValue(reader))
                }
                reader.endObject()
            }
            if (!root.has("drawing") || !root.has("durations")) throw IllegalArgumentException("El archivo no contiene una sesión válida")
            return root to unpacked
        } catch (e: Exception) {
            unpacked.deleteRecursively(); throw e
        }
    }

    private fun readSessionPackage(file: File): Pair<JSONObject, File> {
        val header = ByteArray(4)
        val count = file.inputStream().use { it.read(header) }
        return if (count >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4b.toByte()) {
            extractArchive(file)
        } else readLegacySessionFile(file)
    }

    private fun finishSessionPackageLoad(
        loaded: Pair<JSONObject, File>?,
        failure: Exception?,
        sourceFileToDelete: File?,
        saveCurrent: Boolean,
        saveSnapshot: Boolean,
        successMessage: String
    ) {
        try {
            if (isFinishing || isDestroyed) {
                loaded?.second?.deleteRecursively()
                return
            }
            val packageData = loaded ?: throw (failure ?: IllegalStateException("No se pudo leer la sesión"))
            if (saveCurrent) saveSession(showMessage = false)
            if (saveSnapshot) saveLocalSnapshot()
            applySessionJson(packageData.first, File(packageData.second, "frames"))
            resetHistory(reuseAutosave = false)
            this.showCenteredToast(successMessage, Toast.LENGTH_SHORT)
        } catch (error: Exception) {
            loaded?.second?.takeIf { activeSessionAssetDirectory != it }?.deleteRecursively()
            setStatus("No se pudo abrir la sesión: ${error.message}")
            this.showCenteredToast("Error al abrir la sesión: ${error.message}", Toast.LENGTH_LONG)
        } finally {
            sourceFileToDelete?.delete()
            endHeaderLoading()
        }
    }

    private fun loadSessionPackageAsync(
        sourceFile: File,
        saveCurrent: Boolean,
        saveSnapshot: Boolean,
        successMessage: String
    ) {
        beginHeaderLoading()
        Thread({
            var loaded: Pair<JSONObject, File>? = null
            var failure: Exception? = null
            try { loaded = readSessionPackage(sourceFile) }
            catch (error: Exception) { failure = error }
            handler.post {
                finishSessionPackageLoad(loaded, failure, null, saveCurrent, saveSnapshot, successMessage)
            }
        }, "StoryboardSessionLoad").start()
    }

    private fun loadSessionFromUriAsync(
        uri: Uri,
        saveCurrent: Boolean,
        saveSnapshot: Boolean,
        successMessage: String
    ) {
        beginHeaderLoading()
        val staged = File(cacheDir, "selected_session_${SystemClock.uptimeMillis()}.sbd")
        Thread({
            var loaded: Pair<JSONObject, File>? = null
            var failure: Exception? = null
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(staged).use { input.copyTo(it, 64 * 1024) }
                } ?: throw IllegalStateException("No se pudo leer el archivo seleccionado")
                loaded = readSessionPackage(staged)
            } catch (error: Exception) {
                failure = error
            }
            handler.post {
                finishSessionPackageLoad(loaded, failure, staged, saveCurrent, saveSnapshot, successMessage)
            }
        }, "StoryboardSessionImport").start()
    }

    private fun adoptSessionAssets(assetDirectory: File?) {
        val nextDirectory = assetDirectory?.parentFile
        val previous = activeSessionAssetDirectory
        activeSessionAssetDirectory = nextDirectory
        if (previous != null && previous != nextDirectory) previous.deleteRecursively()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val playbackUpdater = object : Runnable {
        override fun run() {
            val player = mediaPlayer
            val position = when {
                player?.isPlaying == true -> player.currentPosition
                sequencePlaying -> sequenceStartPosition + (SystemClock.uptimeMillis() - sequenceStartUptime).toInt()
                else -> return
            }
            val bounded = position.coerceAtMost(totalDuration())
            timelineView.setPlayhead(bounded)
            timelineView.followPlayheadDuringPlayback()
            val frame = if (bounded >= totalDuration()) frameDurations.lastIndex else frameAtTime(bounded)
            if (frame != currentFrame && frame in frameDurations.indices) {
                currentFrame = frame
                drawing.setPlaybackPreviewFrame(frame, playbackPrefetchIndices(frame))
                updatePaperColorIndicator()
                updateFrameStatus()
                timelineView.setSelectedFrame(frame)
                timelineView.notifyViewportChanged()
            }
            if (sequencePlaying && bounded >= totalDuration()) {
                stopPlayback()
                selectFrame(frameDurations.lastIndex, false)
                timelineView.setPlayhead(totalDuration())
                return
            }
            handler.postDelayed(this, 35)
        }
    }

    private fun handleStylusSideButton(event: MotionEvent) {
        val actionIndex = event.actionIndex.coerceIn(0, max(0, event.pointerCount - 1))
        val toolType = if (event.pointerCount > 0) event.getToolType(actionIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val stylusSource = event.isFromSource(android.view.InputDevice.SOURCE_STYLUS)
        val isStylus = stylusSource || toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        if (!isStylus) return

        val sideButtonMask = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY
        val sideButtonDown = (event.buttonState and sideButtonMask) != 0
        val actionButtonPressed = event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
            (event.actionButton and sideButtonMask) != 0
        val pressEdge = actionButtonPressed || (sideButtonDown && !stylusSideButtonDown)

        // Handle the press itself, including generic-motion delivery from Samsung S Pen.
        if (pressEdge && !stylusSideButtonDown && ::drawing.isInitialized) {
            drawing.togglePencilEraser()
            refreshActiveToolControls()
            scheduleAutosave()
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_RELEASE -> stylusSideButtonDown = false
            else -> stylusSideButtonDown = sideButtonDown || actionButtonPressed
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        handleStylusSideButton(event)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        handleStylusSideButton(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        buildInterface()
        enforceFullscreenWindow()
        window.decorView.post { enforceFullscreenWindow() }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 910)
        } else {
            initializeSessionStorage()
        }
    }

    // Apply immersive mode only after the app content is attached. Samsung may
    // recreate/show its window caption during initial layout and focus transitions.
    private fun enforceFullscreenWindow() {
        // La app usa su propio encabezado como primera fila. No debe quedar
        // ninguna barra del sistema ni caption bar por encima de ese encabezado.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.captionBar()
                )
            }
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onResume() {
        super.onResume()
        enforceFullscreenWindow()
        window.decorView.post { enforceFullscreenWindow() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enforceFullscreenWindow()
            window.decorView.post { enforceFullscreenWindow() }
        }
    }

    private fun initializeSessionStorage() {
        prepareStorageFolders()
        clearStaleHistoryFiles()
        cacheDir.listFiles()?.filter {
            it.isDirectory && (it.name.startsWith("session_unpack_") || it.name.startsWith("legacy_session_"))
        }?.forEach { it.deleteRecursively() }
        loadSession()
        handler.removeCallbacks(autosaveRunnable)
        handler.removeCallbacks(versionAutosaveRunnable)
        versionAutosaveScheduled = false
        versionAutosaveDirty = false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 910) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                initializeSessionStorage()
            } else {
                setStatus("Se necesita permiso de almacenamiento para usar Documentos/BVStoryBoarder")
                this.showCenteredToast("Autoriza el almacenamiento para guardar sesiones en Documentos/BVStoryBoarder", Toast.LENGTH_LONG)
            }
        }
    }


    private fun buildInterface() {
        drawing = DrawingView(this).apply {
            onChanged = {
                drawing.invalidatePlaybackPreview(drawing.currentFrameIndex())
                scheduleAutosave()
            }
            onHistoryAction = {
                // onChanged invalidates the edited frame preview; clearing every
                // cached playback frame here caused avoidable layer-toggle latency.
                if (!restoringHistory) scheduleHistoryRecord()
            }
            onUndoGesture = { undoGlobal() }
            onRedoGesture = { redoGlobal() }
            onFullscreenGesture = { setFullscreenMode(!fullscreenMode) }
            onStrokeCommitted = { patch -> enqueueStrokeHistory(patch) }
            onColorUsed = { usedColor -> rememberRecentColor(usedColor) }
            onColorPicked = { pickedColor ->
                rememberRecentColor(pickedColor)
                refreshActiveToolControls()
                setStatus("Color capturado")
                scheduleAutosave()
            }
            onLassoStateChanged = { active -> updateModeToolAlpha(lassoActive = active) }
        }
        if (recentColors.isEmpty()) {
            recentColors.addAll(listOf(
                Color.rgb(48, 160, 235), Color.rgb(73, 190, 40), Color.rgb(112, 95, 220),
                Color.rgb(238, 83, 139), Color.rgb(245, 190, 35), Color.rgb(32, 205, 170), Color.rgb(18, 49, 75)
            ))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(45, 45, 45))
            setPadding(0, 0, 0, 0)
        }

        // Top menu: fixed visual proportions based on the 2000 x 1200 reference.
        val headerContainer = FrameLayout(this)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(65, 65, 65))
            setPadding(0, 0, dp(10), 0)
        }
        // Acciones de Archivo visibles permanentemente en el encabezado.
        fun headerAction(label: String, widthDp: Int, action: () -> Unit) {
            val button = addHeaderButton(top, label, dp(widthDp), action)
            button.textSize = 12f
            button.setPadding(dp(1), 0, dp(1), 0)
            button.maxLines = 1
        }
        fun headerDivider() {
            top.addView(View(this).apply { setBackgroundColor(Color.rgb(105, 105, 105)) },
                LinearLayout.LayoutParams(dp(1), dp(24)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        headerAction("Nueva", 52, ::confirmNewSession)
        headerDivider()
        headerAction("Abrir sesión", 70, ::openSessionFile)
        headerDivider()
        headerAction("Ver recientes", 76, ::showLocalSessionsDialog)
        headerDivider()
        headerAction("Guardar como", 76, ::saveSessionAsFile)
        headerDivider()
        headerAction("Guardar copia", 80, ::saveLocalSnapshot)
        headerDivider()
        val saveHeaderButton = addHeaderButton(top, "Guardar", dp(60)) { saveProject() }
        saveHeaderButton.textSize = 12f
        headerDivider()
        projectTitleLabel = TextView(this).apply {
            text = projectName
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(dp(10), 0, dp(8), 0)
            maxWidth = dp(220)
            setOnClickListener { editProjectName() }
            contentDescription = "Nombre de la sesión. Toca para cambiarlo."
        }
        top.addView(projectTitleLabel, LinearLayout.LayoutParams(-2, -1))
        status = TextView(this).apply {
            setTextColor(Color.rgb(195, 205, 215))
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(0, 0, dp(8), 0)
        }
        top.addView(status, LinearLayout.LayoutParams(0, -1, 1f))
        // Original application identity, kept inside the existing header row.
        val brand = TextView(this).apply {
            text = "BV'Storyboarder  v${packageManager.getPackageInfo(packageName, 0).versionName}"
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
            setPadding(0, 0, dp(14), 0)
        }
        headerBrandLabel = brand
        val brandColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, dp(14), 0)
        }
        brand.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        brandColumn.addView(brand, LinearLayout.LayoutParams(-1, -1))
        updateBrandLoadingAnimation()
        top.addView(brandColumn, LinearLayout.LayoutParams(0, -1, 0.72f))
        headerContainer.addView(top, FrameLayout.LayoutParams(-1, -1))
        fullscreenHeader = headerContainer
        root.addView(headerContainer, LinearLayout.LayoutParams(-1, dp(40)))
        // Work area: left tool panel and a large central canvas.
        val work = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(48, 48, 48))
        }

        val sidebar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(67, 67, 67))
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val sideContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(10), dp(8), dp(18))
        }

        val picker = HueSatValPickerView(
            this, drawing.currentHue(), drawing.currentSaturation() / 100f, drawing.currentValue() / 100f
        ) { h, sat, v ->
            drawing.setColorFromHsv(h, sat, v)
            updateSelectedColorIndicator()
            scheduleAutosave()
        }
        inlineColorPicker = picker
        selectedColorIndicator = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(drawing.currentColor())
                setStroke(dp(1), Color.WHITE)
                cornerRadius = dp(4).toFloat()
            }
            contentDescription = "Color seleccionado"
        }
        sideContent.addView(selectedColorIndicator, LinearLayout.LayoutParams(-1, dp(24)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setMargins(0, dp(1), 0, dp(2))
        })
        sideContent.addView(picker, LinearLayout.LayoutParams(-1, 0, 2.67f).apply {
            // Keep the chromatic controls flush with the color preview and swatches.
            setMargins(0, 0, 0, 0)
        })

        val swatchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Match the horizontal inset of the hue bar inside HueSatValPickerView.
            setPadding(0, 0, 0, 0)
        }
        recentColorContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val paperColorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Cambiar color del fondo del lienzo"
            isClickable = true
            isFocusable = true
            setOnClickListener { showPaperColorDialog() }
        }
        val paperColorLabel = TextView(this).apply {
            text = "Fondo del lienzo"
            setTextColor(Color.LTGRAY)
            textSize = 10f
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }
        paperColorRow.addView(paperColorLabel, LinearLayout.LayoutParams(0, -1, 1f))
        paperColorIndicator = View(this).apply {
            contentDescription = "Color actual del fondo del lienzo"
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(drawing.canvasPaperColor())
                setStroke(dp(1), Color.WHITE)
                cornerRadius = dp(3).toFloat()
            }
        }
        paperColorRow.addView(paperColorIndicator, LinearLayout.LayoutParams(dp(60), dp(28)))
        swatchWrap.addView(paperColorRow, LinearLayout.LayoutParams(-1, dp(36)))
        swatchWrap.addView(recentColorContainer, LinearLayout.LayoutParams(-1, dp(16)))
        val grayRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val grays = intArrayOf(Color.BLACK, 0xFF303030.toInt(), 0xFF555555.toInt(), 0xFF808080.toInt(),
            0xFFAAAAAA.toInt(), 0xFFD5D5D5.toInt(), Color.WHITE)
        grays.forEach { color ->
            val chip = View(this).apply {
                setBackgroundColor(color)
                setOnClickListener {
                    drawing.setColor(color)
                    picker.setColor(color)
                    updateSelectedColorIndicator()
                    scheduleAutosave()
                }
            }
            grayRow.addView(chip, LinearLayout.LayoutParams(0, dp(16), 1f).apply {
                setMargins(dp(0.25f), dp(0.25f), dp(0.25f), dp(0.25f))
            })
        }
        swatchWrap.addView(grayRow, LinearLayout.LayoutParams(-1, dp(16)))
        sideContent.addView(swatchWrap, LinearLayout.LayoutParams(-1, dp(70)).apply {
            // Taller paper-color control; recent colors and grayscale swatches remain compact.
            setMargins(0, 0, 0, dp(4))
        })
        sideContent.addView(View(this), LinearLayout.LayoutParams(-1, 0, 0.25f))
        refreshRecentColorSwatches()
        updatePaperColorIndicator()

        // Tool buttons: two explicit weighted rows. This avoids GridLayout width collapse
        // observed on some tablet densities with zero-width weighted children.
        val toolsGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            clipChildren = false
            clipToPadding = false
        }

        val toolButtons = mutableListOf<Button>()

        // Match the import-panel controls exactly: transparent button, pure icon image,
        // 34dp square touch target, with no added border, background, or decoration.
        fun tool(iconName: String, description: String, iconSizeDp: Int = 24, action: () -> Unit): Button {
            val button = Button(this).apply {
                text = ""
                contentDescription = description
                textSize = 20f
                isAllCaps = false
                setTextColor(Color.LTGRAY)
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                elevation = 0f
                stateListAnimator = null
                setPadding(0, 0, 0, 0)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                stateListAnimator = null
                setOnClickListener {
                    if (description != "Selección tipo lazo") {
                        drawing.cancelSelection()
                        selectionActionsView?.visibility = View.GONE
                    }
                    action()
                    if (description != "Selección tipo lazo") updateModeToolAlpha(lassoActive = false)
                    if (description == "Lápiz" || description == "Goma" ||
                        description == "Lápiz de fondo" || description == "Goma de fondo" ||
                        description == "Lápiz capa 3" || description == "Goma capa 3" || description == "Cuentagotas") {
                        updateActiveToolButton()
                    }
                }
                setButtonIcon(this, iconName, iconSizeDp)
            }
            toolButtons.add(button)
            return button
        }

        // Todas las filas de herramientas usan exactamente cinco celdas iguales.
        fun createToolRow() = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            weightSum = 5f
            setPadding(0, 0, 0, 0)
            clipChildren = false
            clipToPadding = false
        }
        val toolRow1 = createToolRow()
        val toolRow2 = createToolRow()
        val toolRow3 = createToolRow()
        val toolRow4 = createToolRow()

        fun addToolCell(row: LinearLayout, button: Button) {
            button.minimumWidth = 0
            button.minimumHeight = 0
            button.gravity = Gravity.CENTER
            row.addView(button, LinearLayout.LayoutParams(0, dp(34), 1f))
        }

        pencilToolButton = tool("ic_pencil", "Lápiz") {
            drawing.setEraser(false)
            refreshActiveToolControls()
        }
        addToolCell(toolRow1, pencilToolButton!!)
        eraserToolButton = tool("ic_eraser", "Goma") {
            drawing.setEraser(true)
            refreshActiveToolControls()
        }
        addToolCell(toolRow1, eraserToolButton!!)
        addToolCell(toolRow1, tool("ic_clear", "Limpiar capa del lápiz") {
            drawing.clearPixelSelection(0)
            updatePixelSelectionButton(0, foregroundPixelSelectionButton)
            drawing.clearForegroundLayer()
            updateLayerVisibilityControls()
            scheduleAutosave()
        })
        foregroundPixelSelectionButton = tool("ic_pixel_selection", "Seleccionar capa principal") { cycleLayerPixelSelection(0, foregroundPixelSelectionButton) }
        updatePixelSelectionButton(0, foregroundPixelSelectionButton)
        addToolCell(toolRow1, foregroundPixelSelectionButton!!)

        backgroundPencilToolButton = tool("ic_pencil_2", "Lápiz de fondo") {
            drawing.setBackgroundPencil(true)
            refreshActiveToolControls()
            setStatus("Lápiz de fondo activo")
        }
        addToolCell(toolRow2, backgroundPencilToolButton!!)
        backgroundEraserToolButton = tool("ic_eraser_2", "Goma de fondo") {
            drawing.setBackgroundEraser(true)
            refreshActiveToolControls()
            setStatus("Goma de fondo activa")
        }
        addToolCell(toolRow2, backgroundEraserToolButton!!)
        addToolCell(toolRow2, tool("ic_clear", "Limpiar capa del fondo") {
            drawing.clearPixelSelection(1)
            updatePixelSelectionButton(1, backgroundPixelSelectionButton)
            drawing.clearBackgroundLayer()
            updateLayerVisibilityControls()
            scheduleAutosave()
        })
        backgroundPixelSelectionButton = tool("ic_pixel_selection", "Seleccionar capa de fondo") { cycleLayerPixelSelection(1, backgroundPixelSelectionButton) }
        updatePixelSelectionButton(1, backgroundPixelSelectionButton)
        addToolCell(toolRow2, backgroundPixelSelectionButton!!)

        // Herramientas generales: comparten una única fila y celdas del mismo ancho.
        pressureToolButton = tool("ic_pressure", "Presión del lápiz", iconSizeDp = 24) {
            drawing.configureBrush(
                drawing.activeBrushSize(),
                drawing.brushOpacity() * 255 / 100,
                !drawing.pressureEnabled()
            )
            updateModeToolAlpha()
            setStatus(if (drawing.pressureEnabled()) "Presión activada" else "Presión desactivada")
            scheduleAutosave()
        }
        addToolCell(toolRow4, pressureToolButton!!)
        lassoToolButton = tool("ic_lasso", "Selección tipo lazo") {
            drawing.startLassoSelection()
            selectionActionsView?.visibility = View.VISIBLE
            updateModeToolAlpha(lassoActive = true)
        }
        addToolCell(toolRow4, lassoToolButton!!)
        eyedropperToolButton = tool("ic_eyedropper_custom", "Cuentagotas") {
            drawing.activateEyedropper()
            updateActiveToolButton()
            setStatus("Toca el lienzo para capturar un color")
        }
        addToolCell(toolRow4, eyedropperToolButton!!)
        addToolCell(toolRow4, tool("ic_import_srt", "Importar archivo SRT") { chooseSrt() })
        addToolCell(toolRow4, tool("ic_text", "Texto del plano") { addTextNote() })
        toolButtons.forEach { button ->
            button.tag = false
            button.compoundDrawables.getOrNull(1)?.alpha = 128
        }
        updateActiveToolButton()
        updateModeToolAlpha()

        // Un solo bloque de lápices y herramientas, sin encabezado ni separadores.
        toolsGrid.addView(toolRow1, LinearLayout.LayoutParams(-1, dp(34)))
        toolsGrid.addView(toolRow2, LinearLayout.LayoutParams(-1, dp(34)))
        thirdPencilToolButton = tool("ic_pencil_3", "Lápiz capa 3") { drawing.setThirdPencil(true); refreshActiveToolControls(); setStatus("Lápiz de la capa 3 activo") }
        addToolCell(toolRow3, thirdPencilToolButton!!)
        thirdEraserToolButton = tool("ic_eraser_3", "Goma capa 3") { drawing.setThirdEraser(true); refreshActiveToolControls(); setStatus("Goma de la capa 3 activa") }
        addToolCell(toolRow3, thirdEraserToolButton!!)
        addToolCell(toolRow3, tool("ic_clear", "Limpiar capa 3") { drawing.clearPixelSelection(2); updatePixelSelectionButton(2, thirdPixelSelectionButton); drawing.clearThirdLayer(); updateLayerVisibilityControls(); scheduleAutosave() })
        thirdPixelSelectionButton = tool("ic_pixel_selection", "Seleccionar capa 3") { cycleLayerPixelSelection(2, thirdPixelSelectionButton) }
        updatePixelSelectionButton(2, thirdPixelSelectionButton)
        addToolCell(toolRow3, thirdPixelSelectionButton!!)
        toolsGrid.addView(toolRow3, LinearLayout.LayoutParams(-1, dp(34)))
        toolsGrid.addView(toolRow4, LinearLayout.LayoutParams(-1, dp(34)))
        sideContent.addView(toolsGrid, LinearLayout.LayoutParams(-1, dp(136)))

        val importLabel = TextView(this).apply {
            text = "Imagen"
            setTextColor(Color.LTGRAY)
            textSize = 12f
            gravity = Gravity.CENTER
        }
        fun layerEyeButton(description: String, action: () -> Unit): Button = Button(this).apply {
            text = ""
            contentDescription = description
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            elevation = 0f
            stateListAnimator = null
            tag = true
            setButtonIcon(this, "ic_visibility_custom", 24)
            setOnClickListener { action() }
        }
        foregroundVisibilityButton = layerEyeButton("Ocultar trazo de lápiz") {
            drawing.toggleForegroundVisibility()
            updateLayerVisibilityControls()
            scheduleAutosave()
        }
        backgroundVisibilityButton = layerEyeButton("Ocultar trazo de fondo") {
            drawing.toggleBackgroundVisibility()
            updateLayerVisibilityControls()
            scheduleAutosave()
        }
        addToolCell(toolRow1, foregroundVisibilityButton!!)
        addToolCell(toolRow2, backgroundVisibilityButton!!)
        thirdVisibilityButton = layerEyeButton("Ocultar tercera capa") { drawing.toggleThirdVisibility(); updateLayerVisibilityControls(); scheduleAutosave() }
        addToolCell(toolRow3, thirdVisibilityButton!!)

        importLabel.text = "Imagen"
        sideContent.addView(importLabel, LinearLayout.LayoutParams(-1, dp(25)).apply {
            setMargins(0, dp(10), 0, 0)
        })

        val imports = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            clipChildren = false
            clipToPadding = false
        }
        fun importButton(iconName: String, description: String, iconSizeDp: Int = 28, action: () -> Unit): Button {
            val b = Button(this).apply {
                text = ""
                contentDescription = description
                textSize = 10f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.LTGRAY)
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                elevation = 0f
                stateListAnimator = null
                setPadding(0, 0, 0, 0)
                setOnClickListener { action() }
                setButtonIcon(this, iconName, iconSizeDp)
                tag = false
                compoundDrawables.getOrNull(1)?.alpha = 128
            }
            imports.addView(b, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                setMargins(0, 0, dp(1), 0)
            })
            return b
        }
        importButton("ic_import_image", "Cargar imagen de referencia") { chooseImage() }
        referenceImageTransformButton = Button(this).apply {
            text = ""
            contentDescription = "Transformar imagen"
            setPadding(0,0,0,0); minWidth=0; minimumWidth=0; minHeight=0; minimumHeight=0
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            elevation=0f; stateListAnimator=null
            setButtonIcon(this, "ic_adjust_image", 28)
            setOnClickListener {
                if (drawing.beginReferenceImageTransform()) {
                    referenceTransformActions?.visibility = View.VISIBLE
                    referenceImageOpacitySlider?.isEnabled = false
                    referenceImageTransformButton?.isEnabled = false
                } else this@MainActivity.showCenteredToast("Primero carga una imagen", Toast.LENGTH_SHORT)
            }
        }
        imports.addView(referenceImageTransformButton, LinearLayout.LayoutParams(dp(34),dp(34)).apply { setMargins(0,0,dp(1),0) })
        importButton("ic_clear", "Limpiar imagen de referencia") {
            if (drawing.hasReferenceImage()) {
                drawing.clearReferenceImage()
                updateReferenceImageControls()
                scheduleAutosave()
            }
        }
        referenceImageVisibilityButton = importButton("ic_visibility_custom", "Mostrar/Ocultar imagen de referencia", 28) {
            if (!drawing.hasReferenceImage()) {
                this.showCenteredToast("No hay una imagen de referencia cargada", Toast.LENGTH_SHORT)
            } else {
                drawing.toggleReferenceImageVisibility()
                updateReferenceImageControls()
                scheduleAutosave()
            }
        }
        sideContent.addView(imports, LinearLayout.LayoutParams(-1, dp(36)))
        val transformActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE
        }
        val acceptTransform = Button(this).apply { text = "Aceptar"; textSize = 11f; isAllCaps = false
            setOnClickListener {
                drawing.confirmReferenceImageTransform()
                transformActions.visibility = View.GONE
                referenceImageTransformButton?.let { setButtonIcon(it, "ic_adjust_image", 28) }
                referenceImageTransformButton?.isEnabled = drawing.hasPendingReferenceImage()
                referenceImageOpacitySlider?.isEnabled = drawing.hasReferenceImage()
                updateReferenceImageControls()
                scheduleAutosave()
            }
        }
        val cancelTransform = Button(this).apply { text = "Cancelar"; textSize = 11f; isAllCaps = false
            setOnClickListener {
                drawing.cancelReferenceImageTransform()
                transformActions.visibility = View.GONE
                referenceImageTransformButton?.let { setButtonIcon(it, "ic_adjust_image", 28) }
                referenceImageTransformButton?.isEnabled = true
                updateReferenceImageControls()
                referenceImageOpacitySlider?.isEnabled = drawing.hasReferenceImage()
            }
        }
        transformActions.addView(acceptTransform, LinearLayout.LayoutParams(0,dp(36),1f))
        transformActions.addView(cancelTransform, LinearLayout.LayoutParams(0,dp(36),1f))
        referenceTransformActions = transformActions

        val referenceOpacityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
        }
        referenceOpacityRow.addView(TextView(this).apply {
            text = "Opacidad imagen"
            setTextColor(Color.LTGRAY)
            textSize = 10f
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, dp(20), 1f))
        referenceImageOpacityLabel = TextView(this).apply {
            text = "100%"
            setTextColor(Color.WHITE)
            textSize = 10f
            gravity = Gravity.CENTER
        }
        referenceOpacityRow.addView(referenceImageOpacityLabel, LinearLayout.LayoutParams(dp(34), dp(20)))
        sideContent.addView(referenceOpacityRow, LinearLayout.LayoutParams(-1, dp(20)).apply {
            setMargins(0, dp(2), 0, 0)
        })
        referenceImageOpacitySlider = HorizontalSliderView(this, "", 0, 100, 100) { value ->
            referenceImageOpacityLabel?.text = "$value%"
            drawing.setReferenceImageOpacity(value)
            scheduleAutosave()
        }.apply { isEnabled = false }
        sideContent.addView(referenceImageOpacitySlider, LinearLayout.LayoutParams(-1, dp(32)).apply {
            setMargins(0, 0, 0, dp(2))
        })

        val exportSpacer = View(this)
        sideContent.addView(exportSpacer, LinearLayout.LayoutParams(1, 0, 0.35f))
        val exportLabel = TextView(this).apply {
            text = "Exportar"
            setTextColor(Color.LTGRAY)
            textSize = 12f
            gravity = Gravity.CENTER
        }
        sideContent.addView(exportLabel, LinearLayout.LayoutParams(-1, dp(25)))
        val exports = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            clipChildren = false
            clipToPadding = false
        }
        fun exportButton(iconName: String, description: String, action: () -> Unit) {
            val b = Button(this).apply {
                text = ""
                contentDescription = description
                textSize = 10f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.LTGRAY)
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                elevation = 0f
                stateListAnimator = null
                setPadding(0, 0, 0, 0)
                setOnClickListener { action() }
                setButtonIcon(this, iconName, 28)
                tag = false
                compoundDrawables.getOrNull(1)?.alpha = 128
            }
            exports.addView(b, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                setMargins(0, 0, dp(1), 0)
            })
        }
        exportButton("ic_export_png", "Exportar plano PNG") { exportCurrentPng() }
        exportButton("ic_export_all", "Exportar todos los planos PNG") { exportAllPng() }
        exportButton("ic_export_pdf", "Exportar PDF") { exportPdf() }
        sideContent.addView(exports, LinearLayout.LayoutParams(-1, dp(40)))
        sidebar.addView(sideContent, LinearLayout.LayoutParams(0, -1, 1f))

        val sizeSlider = HorizontalSliderView(this, "", 1, 200,
            drawing.activeBrushSize().toInt()) { value ->
            drawing.setActiveBrushSize(value.toFloat())
            scheduleAutosave()
        }
        brushSizeSlider = sizeSlider
        val opacitySlider = HorizontalSliderView(this, "", 0, 100,
            drawing.brushOpacity()) { value ->
            drawing.configureBrush(drawing.activeBrushSize(), value * 255 / 100, drawing.pressureEnabled())
            scheduleAutosave()
        }
        brushOpacitySlider = opacitySlider
        refreshActiveToolControls()
        fullscreenSidebar = sidebar
        work.addView(sidebar, LinearLayout.LayoutParams(0, -1, 0.12f))

        val canvasArea = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(48, 48, 48))
            clipChildren = false
            clipToPadding = false
        }
        fullscreenCanvasArea = canvasArea
        canvasArea.addView(drawing, FrameLayout.LayoutParams(-1, -1))

        val historyButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addCanvasIconButton(historyButtons, "ic_undo", "Deshacer") { undoGlobal() }
        addCanvasIconButton(historyButtons, "ic_redo", "Rehacer") { redoGlobal() }
        canvasArea.addView(historyButtons, FrameLayout.LayoutParams(-2, dp(48), Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(12)
            bottomMargin = dp(12)
        })
        val selectionActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val cutSelection = addCompactButton(selectionActions, "Cortar", "Aplicar corte y mover la selección") {
            drawing.confirmSelection()
            selectionActionsView?.visibility = View.GONE
            updateModeToolAlpha(lassoActive = false)
            recordHistory()
            scheduleAutosave()
        }
        val copySelection = addCompactButton(selectionActions, "Copiar", "Conservar el original y colocar una copia") {
            drawing.confirmSelection(copySource = true)
            selectionActionsView?.visibility = View.GONE
            updateModeToolAlpha(lassoActive = false)
            recordHistory()
            scheduleAutosave()
        }
        val cancelSelection = addCompactButton(selectionActions, "Cancelar", "Cancelar selección") {
            drawing.cancelSelection()
            selectionActionsView?.visibility = View.GONE
            updateModeToolAlpha(lassoActive = false)
        }
        selectionActionsView = selectionActions
        referenceTransformActions?.let { actions ->
            canvasArea.addView(actions, FrameLayout.LayoutParams(-2, dp(50), Gravity.TOP or Gravity.RIGHT).apply {
                rightMargin = dp(12)
                topMargin = dp(12)
            })
        }
        listOf(cutSelection, copySelection, cancelSelection).forEach { button ->
            button.layoutParams = button.layoutParams.apply { width = dp(92); height = dp(48) }
            button.textSize = 13f
        }
        canvasArea.addView(selectionActions, FrameLayout.LayoutParams(-2, dp(50), Gravity.TOP or Gravity.RIGHT).apply {
            rightMargin = dp(12)
            topMargin = dp(12)
        })

        // Horizontal brush controls sit on the lower edge of the header.
        // The line itself is drawn 6dp below the rail top, so the rail overlaps
        // the canvas by 6dp and the track aligns exactly with that boundary.
        val sliderRail = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            clipChildren = false
            clipToPadding = false
        }
        sliderRail.addView(sizeSlider, LinearLayout.LayoutParams(dp(396), dp(32)))
        sliderRail.addView(opacitySlider, LinearLayout.LayoutParams(dp(396), dp(32)))
        fullscreenSliderRail = sliderRail
        canvasArea.addView(
            sliderRail,
            FrameLayout.LayoutParams(dp(792), dp(32), Gravity.LEFT or Gravity.TOP).apply {
                leftMargin = dp(108)
                topMargin = -dp(6)
            }
        )
        val centerButton = Button(this).apply {
            text = ""
            contentDescription = "Centrar vista"
            textSize = 17f
            setPadding(0, 0, 0, 0)
            minWidth = dp(38)
            setTextColor(Color.LTGRAY)
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            foreground = null
            elevation = 0f
            stateListAnimator = null
            setOnClickListener { drawing.resetViewport() }
            setButtonIcon(this, "ic_fit_canvas", 34, transparent = true)
        }
        canvasArea.addView(centerButton, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(12)
            topMargin = dp(8)
        })
        showPanelsButton = CanvasFullscreenControls.createToggleButton(this) {
            setFullscreenMode(!fullscreenMode)
        }
        canvasArea.addView(showPanelsButton, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(60)
            topMargin = dp(8)
        })
        val pencilDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
        // Color history and grayscale swatches share one uninterrupted tool column.
        fun addFullscreenSwatch(color: Int, description: String) {
            val swatch = View(this).apply {
                setBackgroundColor(color)
                contentDescription = description
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    drawing.setColor(color)
                    inlineColorPicker?.setColor(color)
                    updateSelectedColorIndicator()
                    scheduleAutosave()
                }
            }
            pencilDock.addView(swatch, LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, 0, 0, 0)
            })
        }
        while (recentColors.size < 7) recentColors.add(Color.GRAY)
        recentColors.take(7).forEachIndexed { index, color ->
            addFullscreenSwatch(color, "Color reciente " + (index + 1))
        }
        intArrayOf(Color.BLACK, 0xFF303030.toInt(), 0xFF555555.toInt(), 0xFF808080.toInt(),
            0xFFAAAAAA.toInt(), 0xFFD5D5D5.toInt(), Color.WHITE).forEachIndexed { index, color ->
            addFullscreenSwatch(color, "Escala de grises " + (index + 1))
        }
        pencilDock.addView(View(this), LinearLayout.LayoutParams(1, dp(8)))
        fun addFullscreenPencil(toolId: Int, icon: String, description: String, action: () -> Unit) {
            val button = Button(this).apply {
                text = ""
                contentDescription = description
                isAllCaps = false
                minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                setPadding(0, 0, 0, 0)
                gravity = Gravity.CENTER
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                elevation = 0f
                stateListAnimator = null
                setOnClickListener {
                    action()
                    refreshActiveToolControls()
                }
                setButtonIcon(this, icon, 24)
            }
            pencilDock.addView(button, LinearLayout.LayoutParams(dp(34), dp(34)))
            fullscreenPencilButtons.add(toolId to button)
        }
        addFullscreenPencil(0, "ic_pencil", "Lápiz de capa principal") { drawing.setEraser(false) }
        addFullscreenPencil(2, "ic_pencil_2", "Lápiz de fondo") { drawing.setBackgroundPencil(true) }
        addFullscreenPencil(4, "ic_pencil_3", "Lápiz de capa 3") { drawing.setThirdPencil(true) }
        fullscreenEyedropperButton = Button(this).apply {
            text = ""
            contentDescription = "Cuentagotas"
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            elevation = 0f
            stateListAnimator = null
            setOnClickListener {
                drawing.activateEyedropper()
                updateActiveToolButton()
                setStatus("Toca el lienzo para capturar un color")
            }
            setButtonIcon(this, "ic_eyedropper_custom", 24)
        }
        pencilDock.addView(fullscreenEyedropperButton, LinearLayout.LayoutParams(dp(34), dp(34)))
        fullscreenColorDock = pencilDock
        val toolDockScroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(pencilDock, LinearLayout.LayoutParams(-1, -2))
            visibility = View.GONE
        }
        fullscreenPencilDock = toolDockScroll
        canvasArea.addView(toolDockScroll, FrameLayout.LayoutParams(dp(34), -1, Gravity.LEFT or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(10)
            topMargin = dp(58)
            bottomMargin = dp(58)
        })
        updateActiveToolButton()

        work.addView(canvasArea, LinearLayout.LayoutParams(0, -1, 0.83f))
        root.addView(work, LinearLayout.LayoutParams(-1, 0, 2.4f))

        // Timeline toolbar: shot management left, playback centered, zoom/navigation right.
        val timelinePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(55, 55, 55))
            setPadding(0, dp(5), 0, 0)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            clipChildren = false
        }
        val shotGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        addIconCompactButton(shotGroup, "ic_add_frame", "Nuevo plano") { addFrame() }
        cutModeButton = addIconCompactButton(shotGroup, "ic_cut_frame", "Cortar plano") {
            timelineView.splitMode = !timelineView.splitMode
            cutModeButton?.let { button ->
                button.tag = timelineView.splitMode
                button.compoundDrawables.getOrNull(1)?.alpha = if (timelineView.splitMode) 255 else 128
            }
        }.apply {
            tag = false
            compoundDrawables.getOrNull(1)?.alpha = 128
        }
        addIconCompactButton(shotGroup, "ic_duplicate_frame", "Duplicar plano") { duplicateFrame() }
        addIconCompactButton(shotGroup, "ic_delete_frame", "Eliminar plano") { deleteFrame() }
        shotLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), 0)
            contentDescription = "Plano seleccionado y duración"
        }
        shotGroup.addView(shotLabel, LinearLayout.LayoutParams(dp(112), -1))
        addIconCompactButton(shotGroup, "ic_duration_down", "Reducir duración") { changeDuration(-500) }
        addIconCompactButton(shotGroup, "ic_duration_up", "Aumentar duración") { changeDuration(500) }
        addIconCompactButton(shotGroup, "ic_move_before", "Mover plano antes") { moveSelectedFrame(-1) }
        addIconCompactButton(shotGroup, "ic_move_after", "Mover plano después") { moveSelectedFrame(1) }
        val shotHolder = FrameLayout(this).apply { addView(shotGroup, FrameLayout.LayoutParams(-2, dp(32), Gravity.CENTER)) }
        toolbar.addView(shotHolder, LinearLayout.LayoutParams(-2, dp(32)))

        val playback = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        addIconCompactButton(playback, "ic_first_frame", "Ir al inicio") { seekToTimelinePosition(0) }
        addIconCompactButton(playback, "ic_previous_frame", "Plano anterior") {
            stopPlayback(); selectFrame((currentFrame - 1).coerceAtLeast(0), true)
        }
        playPauseButton = addIconCompactButton(playback, "ic_play", "Reproducir o pausar", sizeDp = 28) { toggleAudio() }
        addIconCompactButton(playback, "ic_next_frame", "Plano siguiente") {
            stopPlayback(); selectFrame((currentFrame + 1).coerceAtMost(frameDurations.lastIndex), true)
        }
        addIconCompactButton(playback, "ic_last_frame", "Ir al final") { seekToTimelinePosition(totalDuration()) }
        val playbackHolder = FrameLayout(this).apply { addView(playback, FrameLayout.LayoutParams(-1, dp(32), Gravity.CENTER)) }
        playbackControlsHolder = playbackHolder
        playbackToolbarParent = toolbar
        toolbar.addView(playbackHolder, LinearLayout.LayoutParams(0, dp(32), 1f))

        val zoomGroup = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        addIconCompactButton(zoomGroup, "ic_center_timeline", "Ir al plano seleccionado") { timelineView.centerOnPlayhead() }
        addIconCompactButton(zoomGroup, "ic_zoom_out", "Alejar timeline") {
            timelineZoomSeek.setValue(timelineView.changeZoom(1f / 1.25f))
        }
        timelineZoomSeek = HorizontalSliderView(this, "", 0, 100, 35,
            centerVertically = true,
            onValueChanged = { value -> timelineView.setZoomProgress(value) },
            onTrackingChanged = { tracking ->
                if (tracking) timelineView.beginZoomInteraction()
                else timelineView.endZoomInteraction()
            })
        zoomGroup.addView(timelineZoomSeek, LinearLayout.LayoutParams(0, dp(32), 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
            setMargins(dp(4), 0, dp(4), 0)
        })
        addIconCompactButton(zoomGroup, "ic_zoom_in", "Acercar timeline") {
            timelineZoomSeek.setValue(timelineView.changeZoom(1.25f))
        }
        val zoomHolder = FrameLayout(this).apply { addView(zoomGroup, FrameLayout.LayoutParams(-1, dp(32), Gravity.CENTER)) }
        toolbar.addView(zoomHolder, LinearLayout.LayoutParams(dp(430), dp(32)))
        // All toolbar zones match the visible 28dp icons, with a compact 32dp row.
        // Buttons and the zoom slider do not impose a taller minimum row height.
        listOf(shotGroup, playback, zoomGroup).forEach { group ->
            group.gravity = Gravity.CENTER
            group.minimumHeight = 0
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                child.translationY = 0f
                if (child is Button) {
                    // Keep the visible icon centered inside the compact button area.
                    child.setPadding(0, 0, 0, 0)
                    child.minHeight = dp(32)
                    child.minimumHeight = dp(32)
                    child.layoutParams = child.layoutParams.apply { height = dp(32) }
                    child.gravity = Gravity.CENTER
                    child.includeFontPadding = false
                }
            }
        }
        timelinePanel.addView(toolbar, LinearLayout.LayoutParams(-1, dp(32)))

        val timelineScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
        }
        timelineView = TimelineView(this).apply {
            onSelectFrame = { index -> selectFrame(index, true) }
            onScrubStarted = {
                mediaPlayer?.takeIf { it.isPlaying }?.pause()
                sequencePlaying = false
                handler.removeCallbacks(playbackUpdater)
                if (::playPauseButton.isInitialized) setButtonIcon(playPauseButton, "ic_play", 28)
                drawing.startPlaybackPreview(currentFrame, timelineScrubPrefetchIndices(currentFrame))
            }
            onScrubEnded = { position ->
                if (audioDurationMs > 0) {
                    mediaPlayer?.seekTo(position.coerceIn(0, max(0, audioDurationMs)))
                }
                beginHeaderLoading()
                handler.post {
                    try { drawing.stopPlaybackPreview(currentFrame) }
                    finally { endHeaderLoading() }
                }
            }
            onDurationChanged = { index, duration ->
                if (index in frameDurations.indices) {
                    frameDurations[index] = duration
                    updateFrameStatus()
                    updateTimeline()
                    scheduleAutosave()
                }
            }
            onBoundaryChanged = { index, firstDuration, secondDuration ->
                if (index in 0 until frameDurations.lastIndex) {
                    frameDurations[index] = firstDuration
                    frameDurations[index + 1] = secondDuration
                    updateFrameStatus()
                    updateTimeline()
                    scheduleAutosave()
                }
            }
            onSeek = { position ->
                val idx = frameAtTime(position)
                if (idx != currentFrame) {
                    currentFrame = idx
                    drawing.setPlaybackPreviewFrame(currentFrame, timelineScrubPrefetchIndices(currentFrame))
                    updatePaperColorIndicator()
                    updateFrameStatus()
                    timelineView.setSelectedFrame(currentFrame)
                    timelineView.notifyViewportChanged()
                }
                timelineView.setPlayhead(position)
            }
            onMoveFrame = { from, to -> moveFrame(from, to) }
            onResizeFinished = {
                recordHistory()
                scheduleAutosave()
            }
            onSplitFrame = { index, firstDuration -> splitFrame(index, firstDuration) }
            onRequestAudio = { chooseAudio() }
            projectLabel = projectName
        }
        timelineScroll.addView(timelineView, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        timelineScroll.setOnScrollChangeListener { _, _, _, _, _ ->
            timelineView.notifyViewportChanged()
        }
        val timelineContent = FrameLayout(this)
        timelineContent.addView(timelineScroll, FrameLayout.LayoutParams(-1, -1))
        // Reemplazar audio: mismo tamaño y presentación que el gráfico "Cargar audio",
        // cambiando únicamente el recurso gráfico. Sin fondo ni drawable comprimido.
        val replaceAudioButton = ImageView(this).apply {
            contentDescription = if (audioUri == null) "Agregar audio" else "Reemplazar audio"
            setImageResource(R.drawable.ic_replace_audio)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(0, 0, 0, 0)
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { chooseAudio() }
        }
        audioActionButton = replaceAudioButton
        timelineContent.addView(replaceAudioButton, FrameLayout.LayoutParams(dp(104), dp(38),
            Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(4)
            bottomMargin = dp(3)
        })
        timelinePanel.addView(timelineContent, LinearLayout.LayoutParams(-1, 0, 1f))
        fullscreenTimeline = timelinePanel
        root.addView(timelinePanel, LinearLayout.LayoutParams(-1, dp(160)))

        applySystemTypeface(root)
        setContentView(root)
        updateFrameStatus()
        updateTimeline()
    }

    private fun cycleLayerPixelSelection(layer: Int, button: Button?) {
        val mode = drawing.cyclePixelSelection(layer)
        updatePixelSelectionButton(0, foregroundPixelSelectionButton)
        updatePixelSelectionButton(1, backgroundPixelSelectionButton)
        updatePixelSelectionButton(2, thirdPixelSelectionButton)
        val state = when (mode) { 1 -> "selección de píxeles"; 2 -> "selección inversa"; else -> "selección desactivada" }
        setStatus("Capa " + (layer + 1) + ": " + state)
    }

    private fun updatePixelSelectionButton(layer: Int, button: Button?, mode: Int = drawing.pixelSelectionMode(layer)) {
        button ?: return
        // Each alpha-selection state has its own supplied SVG:
        // off = image transform, normal = fit canvas, inverse = fullscreen.
        val icon = when (mode) {
            1 -> "ic_pixel_selection_fit"
            2 -> "ic_pixel_selection_fullscreen"
            else -> "ic_pixel_selection_transform"
        }
        button.contentDescription = when (mode) {
            1 -> "Selección de píxeles pintados: limitar trazos al interior de la capa " + (layer + 1)
            2 -> "Selección inversa: limitar trazos al exterior de la capa " + (layer + 1)
            else -> "Selección desactivada de la capa " + (layer + 1)
        }
        button.tag = mode != 0
        setButtonIcon(button, icon, 24)
        button.compoundDrawables.getOrNull(1)?.alpha = if (mode == 0) 128 else 255
    }

    private fun setFullscreenMode(enabled: Boolean) {
        fullscreenMode = enabled
        playbackControlsHolder?.let { holder ->
            (holder.parent as? ViewGroup)?.removeView(holder)
            if (enabled) {
                fullscreenCanvasArea?.addView(holder, FrameLayout.LayoutParams(dp(208), dp(40), Gravity.BOTTOM or Gravity.RIGHT).apply {
                    rightMargin = dp(12)
                    bottomMargin = dp(12)
                })
            } else {
                playbackToolbarParent?.addView(holder, 1, LinearLayout.LayoutParams(0, dp(32), 1f))
            }
        }
        fullscreenPencilDock?.visibility = if (enabled) View.VISIBLE else View.GONE
        fullscreenHeader?.visibility = if (enabled) View.GONE else View.VISIBLE
        fullscreenSidebar?.visibility = if (enabled) View.GONE else View.VISIBLE
        fullscreenTimeline?.visibility = if (enabled) View.GONE else View.VISIBLE
        fullscreenSliderRail?.visibility = View.VISIBLE
        (fullscreenSliderRail?.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            // Canvas begins immediately below the header in normal mode and at
            // the screen edge in fullscreen; the same 6dp overlap aligns the track.
            params.topMargin = if (enabled) dp(28) else -dp(6)
            fullscreenSliderRail?.layoutParams = params
        }
        showPanelsButton?.visibility = View.VISIBLE
        showPanelsButton?.contentDescription = if (enabled) "Mostrar paneles" else "Pantalla completa"
        showPanelsButton?.let { CanvasFullscreenControls.updateToggleIcon(this, it, enabled) }
    }

    private val svgIconBitmapCache = mutableMapOf<String, Bitmap>()

    private fun loadSvgIconBitmap(assetName: String, size: Int): Bitmap? {
        val key = "$assetName@$size"
        svgIconBitmapCache[key]?.let { return it }
        return try {
            val assetPath = if (assetName.startsWith("icons_svg/")) assetName else "tool-icons/$assetName"
            val svg = SVG.getFromAsset(assets, assetPath)
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            svg.renderToCanvas(canvas, RectF(0f, 0f, size.toFloat(), size.toFloat()))
            svgIconBitmapCache[key] = bitmap
            bitmap
        } catch (error: Exception) {
            android.util.Log.e("StoryboardStudio", "Could not render SVG icon $assetName", error)
            null
        }
    }

    private fun setButtonIcon(button: Button, drawableName: String, sizeDp: Int = 30, transparent: Boolean = true) {
        val size = dp(sizeDp)
        val svgAsset = when (drawableName) {
            "ic_pencil_2" -> "lapiz_2.svg"
            "ic_eraser_2" -> "goma_2.svg"
            "ic_pencil_3" -> "lapiz_3.svg"
            "ic_eraser_3" -> "goma_3.svg"
            "ic_eyedropper_custom" -> "cuenta_gotas.svg"
            "ic_visibility_custom" -> "visibilidad.svg"
            "ic_adjust_image" -> "ajustar.svg"
            "ic_pixel_selection" -> "icons_svg/herramienta_lazo.svg"
            "ic_pixel_selection_transform" -> "ajustar.svg"
            "ic_pixel_selection_fit" -> "icons_svg/encuadrar lienzo.svg"
            "ic_pixel_selection_fullscreen" -> "pantalla_completa.svg"
            "ic_fit_canvas" -> "icons_svg/encuadrar lienzo.svg"
            "ic_fullscreen" -> "pantalla_completa.svg"
            else -> null
        }
        val svgBitmap = svgAsset?.let { loadSvgIconBitmap(it, size) }
        val resourceId = resources.getIdentifier(drawableName, "drawable", packageName)
        if (svgBitmap == null && resourceId == 0) return
        // SVG-backed controls may not have an Android drawable resource ID.
        // Never call Resources.getDrawable(0): it throws NotFoundException during startup.
        val bitmap = svgBitmap ?: run {
            val sourceDrawable = if (Build.VERSION.SDK_INT >= 21) {
                resources.getDrawable(resourceId, theme)
            } else {
                @Suppress("DEPRECATION")
                resources.getDrawable(resourceId)
            }
            if (sourceDrawable is android.graphics.drawable.BitmapDrawable) {
                Bitmap.createScaledBitmap(sourceDrawable.bitmap, size, size, true)
            } else {
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { target ->
                    val iconCanvas = Canvas(target)
                    sourceDrawable.setBounds(0, 0, size, size)
                    sourceDrawable.draw(iconCanvas)
                }
            }
        }
        val drawable = android.graphics.drawable.BitmapDrawable(resources, bitmap)
        drawable.setBounds(0, 0, size, size)
        button.text = ""
        drawable.alpha = if (button.tag == true) 255 else 128
        button.background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        button.foreground = null
        button.setCompoundDrawables(null, drawable, null, null)
        var iconHovered = false
        var pressReleaseRunnable: Runnable? = null
        fun refreshIconAlpha(alpha: Int) {
            button.compoundDrawables.getOrNull(1)?.alpha = alpha
        }
        button.setOnHoverListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                    iconHovered = true
                    refreshIconAlpha(if (button.tag == true) 255 else 128)
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    iconHovered = false
                    refreshIconAlpha(if (button.tag == true) 255 else 128)
                }
            }
            false
        }
        button.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressReleaseRunnable?.let { handler.removeCallbacks(it) }
                    refreshIconAlpha(255)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val reset = Runnable {
                        refreshIconAlpha(if (button.tag == true) 255 else 128)
                    }
                    pressReleaseRunnable = reset
                    handler.postDelayed(reset, 150)
                }
            }
            false
        }
        button.compoundDrawablePadding = 0
        button.gravity = Gravity.CENTER
        button.setPadding(0, 0, 0, 0)
        button.stateListAnimator = null
        button.elevation = 0f
        if (transparent) {
            button.backgroundTintList = null
            button.background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            button.foreground = null
            button.stateListAnimator = null
            button.elevation = 0f
        }
    }

    private fun addIconCompactButton(
        parent: LinearLayout,
        drawableName: String,
        description: String,
        sizeDp: Int = 28,
        action: () -> Unit
    ): Button {
        val button = addCompactButton(parent, "", description, action)
        setButtonIcon(button, drawableName, sizeDp, transparent = true)
        button.setPadding(0, 0, 0, 0)
        button.isClickable = true
        return button
    }

    private fun addHeaderButton(parent: LinearLayout, label: String, width: Int, action: () -> Unit): Button {
        val button = Button(this).apply {
            text = label; isAllCaps = false; textSize = 14f
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.ColorDrawable(Color.rgb(83, 83, 83))
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            stateListAnimator = null
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(width, -1))
        return button
    }

    private fun addCanvasButton(parent: LinearLayout, label: String, description: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label; contentDescription = description; textSize = 18f
            setPadding(0, 0, 0, 0); minWidth = dp(38)
            setTextColor(Color.LTGRAY)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(83, 83, 83)))
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
    }

    private fun addCanvasIconButton(parent: LinearLayout, iconName: String, description: String, action: () -> Unit) {
        val button = Button(this).apply {
            contentDescription = description
            minWidth = dp(38); minimumWidth = dp(38)
            setTextColor(Color.LTGRAY)
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            foreground = null
            elevation = 0f
            stateListAnimator = null
            setPadding(0, 0, 0, 0)
            setOnClickListener { action() }
            setButtonIcon(this, iconName, 34, transparent = true)
        }
        parent.addView(button, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            setMargins(dp(2), dp(2), dp(2), dp(2))
        })
    }

    private fun addCompactButton(parent: LinearLayout, label: String, description: String, action: () -> Unit): Button {
        val button = Button(this).apply {
            text = label; contentDescription = description
            textSize = 14f
            isAllCaps = false; minWidth = dp(30); minimumWidth = dp(30)
            setPadding(dp(2), dp(3), dp(2), 0)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(78, 78, 78)))
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-2, dp(40)).apply {
            gravity = Gravity.CENTER
            setMargins(dp(3), 0, dp(3), 0)
        })
        return button
    }

    private fun rememberRecentColor(color: Int) {
        recentColors.remove(color)
        recentColors.add(0, color)
        while (recentColors.size > 7) recentColors.removeAt(recentColors.lastIndex)
        refreshRecentColorSwatches()
    }

    private fun updateActiveToolButton() {
        activeToolButton = when {
            drawing.isEyedropperActive() -> eyedropperToolButton
            drawing.isBackgroundPencil() -> backgroundPencilToolButton
            drawing.isBackgroundEraser() -> backgroundEraserToolButton
            drawing.isThirdPencil() -> thirdPencilToolButton
            drawing.isThirdEraser() -> thirdEraserToolButton
            drawing.isEraser() -> eraserToolButton
            else -> pencilToolButton
        }
        listOf(pencilToolButton, eraserToolButton, backgroundPencilToolButton, backgroundEraserToolButton, thirdPencilToolButton, thirdEraserToolButton, eyedropperToolButton).forEach { button ->
            button ?: return@forEach
            val selected = button === activeToolButton
            button.tag = selected
            button.compoundDrawables.getOrNull(1)?.alpha = if (selected) 255 else 128
        }
        val activeTool = drawing.activeToolId()
        val activePencilLayer = if (activeTool == 1 || activeTool == 3 || activeTool == 5) activeTool - 1 else activeTool
        fullscreenEyedropperButton?.let { button ->
            val selected = drawing.isEyedropperActive()
            button.tag = selected
            button.compoundDrawables.getOrNull(1)?.alpha = if (selected) 255 else 128
        }
        fullscreenPencilButtons.forEach { (toolId, button) ->
            val selected = activePencilLayer == toolId
            val eraserSelected = activeTool == toolId + 1
            val icon = when (toolId) {
                0 -> if (eraserSelected) "ic_eraser" else "ic_pencil"
                2 -> if (eraserSelected) "ic_eraser_2" else "ic_pencil_2"
                else -> if (eraserSelected) "ic_eraser_3" else "ic_pencil_3"
            }
            val layerName = when (toolId) { 0 -> "principal"; 2 -> "de fondo"; else -> "3" }
            button.contentDescription = (if (eraserSelected) "Goma" else "Lápiz") + " de capa " + layerName
            setButtonIcon(button, icon, 28)
            button.tag = selected
            button.compoundDrawables.getOrNull(1)?.alpha = if (selected) 255 else 128
        }
    }

    private fun refreshActiveToolControls() {
        updateActiveToolButton()
        inlineColorPicker?.setColor(drawing.currentColor())
        updateSelectedColorIndicator()
        brushSizeSlider?.setValue(drawing.activeBrushSize().toInt())
        brushOpacitySlider?.setValue(drawing.brushOpacity())
    }

    private fun updateModeToolAlpha(lassoActive: Boolean = false) {
        pressureToolButton?.let { button ->
            button.tag = drawing.pressureEnabled()
            button.compoundDrawables.getOrNull(1)?.alpha = if (drawing.pressureEnabled()) 255 else 128
        }
        lassoToolButton?.let { button ->
            button.tag = lassoActive
            button.compoundDrawables.getOrNull(1)?.alpha = if (lassoActive) 255 else 128
        }
    }

    private fun updateSelectedColorIndicator() {
        val indicator = selectedColorIndicator ?: return
        indicator.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(drawing.currentColor())
            setStroke(dp(1), Color.WHITE)
            cornerRadius = dp(4).toFloat()
        }
        indicator.invalidate()
    }

    private fun updatePaperColorIndicator() {
        val indicator = paperColorIndicator ?: return
        indicator.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(drawing.canvasPaperColor())
            setStroke(dp(1), Color.WHITE)
            cornerRadius = dp(3).toFloat()
        }
        indicator.invalidate()
    }

    private fun updateReferenceImageControls() {
        if (!::drawing.isInitialized) return
        val hasImage = drawing.hasReferenceImage()
        val visible = drawing.isReferenceImageVisible()
        referenceImageVisibilityButton?.let { button ->
            button.isEnabled = hasImage
            button.tag = hasImage && visible
            button.contentDescription = if (visible && hasImage) {
                "Ocultar imagen de referencia"
            } else {
                "Mostrar imagen de referencia"
            }
            button.compoundDrawables.getOrNull(1)?.alpha = when {
                !hasImage -> 64
                visible -> 255
                else -> 128
            }
        }
        val opacity = drawing.referenceImageOpacity()
        referenceImageOpacitySlider?.let { slider ->
            slider.isEnabled = hasImage
            if (slider.currentValue() != opacity) slider.setValue(opacity)
        }
        referenceImageOpacityLabel?.text = "$opacity%"
        referenceImageTransformButton?.isEnabled = drawing.hasPendingReferenceImage() && !drawing.isReferenceImageTransformActive()
        updateLayerVisibilityControls()
    }

    private fun updateLayerVisibilityControls() {
        if (!::drawing.isInitialized) return
        fun update(button: Button?, visible: Boolean, label: String) {
            button ?: return
            button.tag = visible
            button.contentDescription = if (visible) "Ocultar $label" else "Mostrar $label"
            button.compoundDrawables.getOrNull(1)?.alpha = if (visible) 255 else 105
        }
        update(foregroundVisibilityButton, drawing.isForegroundVisible(), "trazo de lápiz")
        update(backgroundVisibilityButton, drawing.isBackgroundVisible(), "trazo de fondo")
        update(thirdVisibilityButton, drawing.isThirdVisible(), "tercera capa")
    }

    private fun showPaperColorDialog() {
        val initialHsv = FloatArray(3)
        Color.colorToHSV(drawing.canvasPaperColor(), initialHsv)
        var selectedColor = drawing.canvasPaperColor()
        val preview = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(selectedColor)
                setStroke(dp(1), Color.LTGRAY)
                cornerRadius = dp(4).toFloat()
            }
        }
        val dialogContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val previewLabel = TextView(this).apply {
            text = "Vista previa del papel"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER_VERTICAL
        }
        dialogContent.addView(previewLabel, LinearLayout.LayoutParams(-1, dp(24)))
        dialogContent.addView(preview, LinearLayout.LayoutParams(-1, dp(28)).apply {
            setMargins(0, 0, 0, dp(8))
        })
        val paperPicker = HueSatValPickerView(
            this, initialHsv[0], initialHsv[1], initialHsv[2]
        ) { h, sat, v ->
            selectedColor = Color.HSVToColor(floatArrayOf(h, sat, v))
            preview.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(selectedColor)
                setStroke(dp(1), Color.LTGRAY)
                cornerRadius = dp(4).toFloat()
            }
        }
        dialogContent.addView(paperPicker, LinearLayout.LayoutParams(-1, dp(230)))
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Color del fondo del lienzo")
            .setView(dialogContent)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aplicar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                drawing.setCanvasPaperColor(selectedColor, currentFrame)
                updatePaperColorIndicator()
                scheduleAutosave()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun refreshRecentColorSwatches() {
        val row = recentColorContainer ?: return
        row.removeAllViews()
        while (recentColors.size < 7) recentColors.add(Color.GRAY)
        recentColors.take(7).forEach { color ->
            val chip = View(this).apply {
                setBackgroundColor(color)
                setOnClickListener {
                    drawing.setColor(color)
                    inlineColorPicker?.setColor(color)
                    updateSelectedColorIndicator()
                    scheduleAutosave()
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(0, dp(16), 1f).apply {
                setMargins(dp(0), 1, dp(0), 1)
            })
        }
        refreshFullscreenColorDock()
    }

    private fun refreshFullscreenColorDock() {
        val dock = fullscreenColorDock ?: return
        if (dock.childCount < 17) return
        dock.removeViews(0, 7)
        while (recentColors.size < 7) recentColors.add(Color.GRAY)
        recentColors.take(7).forEachIndexed { index, color ->
            val chip = View(this).apply {
                setBackgroundColor(color)
                contentDescription = "Color reciente " + (index + 1)
                setOnClickListener {
                    drawing.setColor(color)
                    inlineColorPicker?.setColor(color)
                    updateSelectedColorIndicator()
                    scheduleAutosave()
                }
            }
            dock.addView(chip, index, LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, 0, 0, 0)
            })
        }
    }

    private fun applySystemTypeface(view: View) {
        if (view is TextView) {
            val style = if (view.typeface?.isBold == true) Typeface.BOLD else Typeface.NORMAL
            view.typeface = Typeface.create("sans-serif", style)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applySystemTypeface(view.getChildAt(i))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            contentDescription = label
            textSize = if (label.length <= 3) 15f else 11f
            isAllCaps = false
            minWidth = if (label.length <= 3) dp(34) else dp(54)
            minimumWidth = if (label.length <= 3) dp(34) else dp(54)
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-2, dp(40)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
    }

    private fun addButtonReturning(parent: LinearLayout, label: String, action: () -> Unit): Button {
        val button = Button(this).apply {
            text = label
            contentDescription = label
            textSize = 17f
            isAllCaps = false
            minWidth = dp(38)
            minimumWidth = dp(38)
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-2, dp(34)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
        return button
    }

    private fun addButtonVertical(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            contentDescription = label
            textSize = if (label.length <= 3) 15f else 10f
            isAllCaps = false
            minWidth = dp(48)
            minimumWidth = dp(48)
            setPadding(dp(3), 0, dp(3), 0)
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-1, dp(30)).apply {
            setMargins(0, dp(2), 0, dp(2))
        })
    }

    private fun addToolLabel(parent: LinearLayout, label: String) {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(Color.rgb(160, 177, 197))
            textSize = 11f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(3, 4, 3, 4)
        })
    }

    private fun setStatus(message: String) {
        headerStatusMessage = message
        if (::status.isInitialized) updateFrameStatus()
    }

    private fun updateBrandLoadingAnimation() {
        val brand = headerBrandLabel ?: return
        if (activeHeaderLoads > 0) {
            if (brandLoadingAnimator?.isRunning == true) return
            brand.post {
                if (activeHeaderLoads <= 0 || brand.width <= 0) return@post
                val width = brand.width.toFloat()
                // TextView applies this shader only to the logo glyphs, so the sweep
                // remains clipped to the brand mark instead of painting the whole header.
                val sweepWidth = (width * 0.52f).coerceAtLeast(1f)
                val sweep = android.graphics.LinearGradient(
                    0f, 0f, sweepWidth, 0f,
                    intArrayOf(Color.rgb(65, 190, 225), Color.WHITE, Color.rgb(65, 190, 225)),
                    floatArrayOf(0f, 0.5f, 1f),
                    android.graphics.Shader.TileMode.CLAMP
                )
                val matrix = android.graphics.Matrix()
                brand.paint.shader = sweep
                brandLoadingAnimator = android.animation.ValueAnimator.ofFloat(-sweepWidth, width).apply {
                    duration = 2000L
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { animator ->
                        matrix.setTranslate(animator.animatedValue as Float, 0f)
                        sweep.setLocalMatrix(matrix)
                        brand.invalidate()
                    }
                    start()
                }
            }
        } else {
            brandLoadingAnimator?.cancel()
            brandLoadingAnimator = null
            brand.paint.shader = null
            brand.setTextColor(Color.WHITE)
            brand.alpha = 1f
            brand.invalidate()
        }
    }

    private fun beginHeaderLoading() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { beginHeaderLoading() }
            return
        }
        activeHeaderLoads++
        updateBrandLoadingAnimation()
    }

    private fun endHeaderLoading() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { endHeaderLoading() }
            return
        }
        activeHeaderLoads = (activeHeaderLoads - 1).coerceAtLeast(0)
        updateBrandLoadingAnimation()
    }

    private fun totalDuration(): Int = frameDurations.sum()

    private fun frameStartTime(index: Int): Int = frameDurations.take(index.coerceIn(0, frameDurations.size)).sum()

    private fun frameAtTime(positionMs: Int): Int {
        var elapsed = 0
        frameDurations.forEachIndexed { index, duration ->
            elapsed += duration
            if (positionMs < elapsed) return index
        }
        return frameDurations.lastIndex.coerceAtLeast(0)
    }

    private fun selectFrame(index: Int, movePlayhead: Boolean) {
        if (frameDurations.isEmpty()) return
        currentFrame = index.coerceIn(0, frameDurations.lastIndex)
        drawing.setFrame(currentFrame)
        updatePaperColorIndicator()
        if (movePlayhead) {
            stopPlayback()
            val start = frameStartTime(currentFrame)
            mediaPlayer?.seekTo(start.coerceIn(0, max(0, audioDurationMs)))
            timelineView.setPlayhead(start)
            timelineView.notifyViewportChanged()
        }
        updateFrameStatus()
        updateTimeline()
        scheduleAutosave()
    }

    private fun updateFrameStatus() {
        if (!::status.isInitialized) return
        if (::drawing.isInitialized) {
            updatePaperColorIndicator()
            updateReferenceImageControls()
            updatePixelSelectionButton(0, foregroundPixelSelectionButton)
            updatePixelSelectionButton(1, backgroundPixelSelectionButton)
            updatePixelSelectionButton(2, thirdPixelSelectionButton)
        }
        val duration = frameDurations.getOrElse(currentFrame) { 3000 }
        if (::projectTitleLabel.isInitialized) projectTitleLabel.text = projectName
        if (::timelineView.isInitialized) timelineView.projectLabel = projectName
        if (::status.isInitialized) {
            status.text = headerStatusMessage
        }
        if (::durationLabel.isInitialized) durationLabel.text = formatTime(duration)
        if (::shotLabel.isInitialized) shotLabel.text = "${projectName}_${currentFrame + 1} · ${formatTime(duration)}"
    }

    // One full baseline plus incremental pixel patches. Each completed stroke
    // creates its own checkpoint; patch compression is kept off the drawing thread.
    private fun resetHistory(reuseAutosave: Boolean = true) {
        historyResetGeneration++
        while (pendingHistorySnapshots.isNotEmpty()) {
            val pending = pendingHistorySnapshots.removeFirst()
            pending.snapshot.dispose()
            pending.file.delete()
            pending.onComplete()
        }
        awaitPendingStrokeHistory()
        handler.removeCallbacks(pendingHistoryRunnable)
        historyRecordPending = false
        historyRevision++
        undoHistory.clear()
        redoHistory.clear()
        lastHistoryCheckpoint = null
        if (!historyCompactionInProgress) historyDirectory.listFiles()?.forEach { it.delete() }
        val baseline = File(historyDirectory, "history_baseline.zip")
        val isArchive = reuseAutosave && if (sessionFile.isFile && sessionFile.length() > 2L) {
            sessionFile.inputStream().use { input -> input.read() == 0x50 && input.read() == 0x4b }
        } else false
        val base = if (isArchive) {
            try { sessionFile.copyTo(baseline, overwrite = true) }
            catch (_: Exception) { storeHistoryState() }
        } else storeHistoryState()
        lastHistoryCheckpoint = HistoryCheckpoint(base, null, null)
    }

    private fun enqueueStrokeHistory(patch: StrokeHistoryPatch) {
        if (restoringHistory) {
            if (!patch.beforeBitmap.isRecycled) patch.beforeBitmap.recycle()
            if (!patch.afterBitmap.isRecycled) patch.afterBitmap.recycle()
            return
        }
        if (!historyDirectory.exists()) historyDirectory.mkdirs()
        val id = historyFileCounter++
        val beforeFile = File(historyDirectory, "stroke_${id}_before.png")
        val afterFile = File(historyDirectory, "stroke_${id}_after.png")
        val stored = StoredStrokeHistoryPatch(
            patch.frame, patch.layer, patch.left, patch.top, beforeFile, afterFile
        )
        val future = historyExecutor.submit {
            val beforeTemp = File(beforeFile.parentFile, beforeFile.name + ".writing")
            val afterTemp = File(afterFile.parentFile, afterFile.name + ".writing")
            try {
                FileOutputStream(beforeTemp).use { output ->
                    if (!patch.beforeBitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw java.io.IOException("No se pudo guardar el estado anterior del trazo")
                    }
                    output.flush()
                }
                FileOutputStream(afterTemp).use { output ->
                    if (!patch.afterBitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw java.io.IOException("No se pudo guardar el estado posterior del trazo")
                    }
                    output.flush()
                }
                if (!beforeTemp.renameTo(beforeFile) || !afterTemp.renameTo(afterFile)) {
                    throw java.io.IOException("No se pudieron finalizar los datos del trazo")
                }
            } catch (error: Exception) {
                beforeTemp.delete()
                afterTemp.delete()
                beforeFile.delete()
                afterFile.delete()
                throw error
            } finally {
                if (!patch.beforeBitmap.isRecycled) patch.beforeBitmap.recycle()
                if (!patch.afterBitmap.isRecycled) patch.afterBitmap.recycle()
                handler.post { commitCompletedStrokeHistory() }
            }
        }
        pendingStrokeHistory.addLast(PendingStrokeHistory(stored, future))
    }

    private fun commitStoredStrokePatch(patch: StoredStrokeHistoryPatch) {
        val previous = lastHistoryCheckpoint ?: run {
            patch.beforeFile.delete()
            patch.afterFile.delete()
            return
        }
        val discardedRedo = redoHistory.isNotEmpty()
        undoHistory.addLast(previous)
        trimHistory(undoHistory)
        clearHistoryFiles(redoHistory)
        // Persistent linked nodes make each stroke commit O(1).
        val node = HistoryPatchNode(patch, previous.patchTail)
        lastHistoryCheckpoint = HistoryCheckpoint(previous.baseFile, node, patch)
        historyRevision++
        if (discardedRedo) cleanupHistoryFiles()
        maybeScheduleHistoryCompaction()
    }

    private fun commitCompletedStrokeHistory() {
        while (true) {
            val pending = pendingStrokeHistory.firstOrNull() ?: break
            if (!pending.future.isDone) break
            pendingStrokeHistory.removeFirst()
            try {
                pending.future.get()
                commitStoredStrokePatch(pending.patch)
            } catch (error: Exception) {
                pending.patch.beforeFile.delete()
                pending.patch.afterFile.delete()
                setStatus("No se pudo registrar un trazo en Deshacer: ${error.cause?.message ?: error.message}")
            }
        }
    }

    private fun awaitPendingStrokeHistory() {
        while (pendingStrokeHistory.isNotEmpty()) {
            val pending = pendingStrokeHistory.removeFirst()
            try {
                pending.future.get()
                commitStoredStrokePatch(pending.patch)
            } catch (error: Exception) {
                pending.patch.beforeFile.delete()
                pending.patch.afterFile.delete()
                setStatus("No se pudo registrar un trazo en Deshacer: ${error.cause?.message ?: error.message}")
            }
        }
    }

    private fun recordHistory() {
        if (restoringHistory || !::drawing.isInitialized) return
        if (historySnapshotWriteInProgress || pendingHistorySnapshots.isNotEmpty()) {
            historyRecordPending = true
            handler.removeCallbacks(pendingHistoryRunnable)
            handler.postDelayed(pendingHistoryRunnable, 100L)
            return
        }
        awaitPendingStrokeHistory()
        val previous = lastHistoryCheckpoint
        val next = try { storeHistoryState() } catch (e: Exception) {
            setStatus("No se pudo registrar el historial: ${e.message}")
            return
        }
        if (previous != null) {
            undoHistory.addLast(previous)
            trimHistory(undoHistory)
        }
        clearHistoryFiles(redoHistory)
        lastHistoryCheckpoint = HistoryCheckpoint(next, null, null)
        historyRevision++
        cleanupHistoryFiles()
        maybeScheduleHistoryCompaction()
    }

    private fun recordHistoryAsync(onComplete: () -> Unit = {}) {
        if (restoringHistory || !::drawing.isInitialized) { onComplete(); return }
        val snapshot = try {
            val directory = File(cacheDir, "history_snapshot_${SystemClock.uptimeMillis()}_${java.util.UUID.randomUUID()}")
            if (!directory.mkdirs()) throw java.io.IOException("No se pudo preparar la instantánea del historial")
            try {
                val durations = JSONArray()
                frameDurations.forEach { durations.put(it) }
                val manifest = JSONObject().apply {
                    put("durations", durations)
                    put("drawing", drawing.toJson(includeBitmapData = false))
                }.toString()
                ProjectSaveSnapshot(manifest, drawing.createSaveBitmapSnapshot(directory), directory)
            } catch (error: Exception) { directory.deleteRecursively(); throw error }
        } catch (error: Exception) {
            setStatus("No se pudo preparar el historial: ${error.message}")
            onComplete()
            return
        }
        val file = File(historyDirectory, "history_${SystemClock.uptimeMillis()}_${historyFileCounter++}.zip")
        pendingHistorySnapshots.addLast(PendingHistorySnapshot(file, snapshot, historyResetGeneration, onComplete))
        writeNextHistorySnapshot()
    }

    private fun writeNextHistorySnapshot() {
        if (historySnapshotWriteInProgress) return
        val pending = pendingHistorySnapshots.removeFirstOrNull() ?: return
        historySnapshotWriteInProgress = true
        try {
            historyExecutor.execute {
                var failure: Exception? = null
                try { writeProjectArchive(pending.file, pending.snapshot) }
                catch (error: Exception) { failure = error }
                finally { pending.snapshot.dispose() }
                handler.post {
                    if (!isDestroyed) {
                        if (pending.generation == historyResetGeneration) {
                            commitCompletedStrokeHistory()
                            if (failure == null) {
                                lastHistoryCheckpoint?.let { undoHistory.addLast(it); trimHistory(undoHistory) }
                                clearHistoryFiles(redoHistory)
                                lastHistoryCheckpoint = HistoryCheckpoint(pending.file, null, null)
                                historyRevision++
                                cleanupHistoryFiles()
                                maybeScheduleHistoryCompaction()
                            } else {
                                pending.file.delete()
                                setStatus("No se pudo registrar el historial: ${failure?.message}")
                            }
                        } else {
                            pending.file.delete()
                            File(pending.file.parentFile, pending.file.name + ".bak").delete()
                        }
                        pending.onComplete()
                    }
                    historySnapshotWriteInProgress = false
                    writeNextHistorySnapshot()
                    if (!historySnapshotWriteInProgress && pendingHistorySnapshots.isEmpty() && historyRecordPending) {
                        handler.removeCallbacks(pendingHistoryRunnable)
                        handler.post(pendingHistoryRunnable)
                    }
                }
            }
        } catch (error: Exception) {
            pending.snapshot.dispose()
            pending.file.delete()
            historySnapshotWriteInProgress = false
            setStatus("No se pudo iniciar el historial: ${error.message}")
            pending.onComplete()
            writeNextHistorySnapshot()
        }
    }
    private var historyRecordPending = false
    private val pendingHistoryRunnable = Runnable { historyRecordPending = false; recordHistory() }

    private fun scheduleHistoryRecord() {
        handler.removeCallbacks(pendingHistoryRunnable)
        historyRecordPending = true
        handler.post(pendingHistoryRunnable)
    }

    private fun flushPendingHistory(): Boolean {
        val pending = historyRecordPending
        if (pending) {
            handler.removeCallbacks(pendingHistoryRunnable)
            historyRecordPending = false
            recordHistory()
        }
        awaitPendingStrokeHistory()
        return pending
    }

    private fun restoreHistoryState(checkpoint: HistoryCheckpoint) {
        val (snapshot, extracted) = extractArchive(checkpoint.baseFile)
        restoringHistory = true
        try {
            val preservedToolSettings = drawing.toolSettingsSnapshot()
            val preservedActiveTool = drawing.activeToolId()
            val durations = snapshot.optJSONArray("durations")
            frameDurations.clear()
            if (durations != null && durations.length() > 0) {
                for (i in 0 until durations.length()) frameDurations.add(durations.optInt(i, 3000).coerceAtLeast(100))
            } else frameDurations.add(3000)
            currentFrame = currentFrame.coerceIn(0, frameDurations.lastIndex)
            drawing.loadJson(snapshot.optJSONObject("drawing") ?: JSONObject(), File(extracted, "frames"), currentFrame)
            adoptSessionAssets(File(extracted, "frames"))
            drawing.applyHistoryPatches(historyPatches(checkpoint))
            drawing.restoreToolSettings(preservedToolSettings)
            drawing.setActiveTool(preservedActiveTool)
            refreshActiveToolControls()
            currentFrame = currentFrame.coerceIn(0, frameDurations.lastIndex)
            drawing.setFrame(currentFrame)
            updatePaperColorIndicator(); updateFrameStatus(); updateTimeline()
            timelineView.setSelectedFrame(currentFrame)
            scheduleAutosave()
        } finally {
            restoringHistory = false
            if (activeSessionAssetDirectory != extracted) extracted.deleteRecursively()
        }
    }

    private fun undoGlobal() {
        if (historySnapshotWriteInProgress || pendingHistorySnapshots.isNotEmpty()) {
            setStatus("Preparando el historial…")
            return
        }
        flushPendingHistory()
        if (undoHistory.isEmpty()) return
        val previous = undoHistory.last()
        val current = lastHistoryCheckpoint ?: return
        try {
            val strokePatch = current.lastStrokePatch
            val directStrokeStep = strokePatch != null &&
                current.baseFile == previous.baseFile &&
                current.patchTail?.previous === previous.patchTail
            if (directStrokeStep) {
                drawing.applyHistoryPatch(strokePatch!!, useAfter = false)
            } else {
                restoreHistoryState(previous)
            }
            undoHistory.removeLast()
            redoHistory.addLast(current)
            trimHistory(redoHistory)
            lastHistoryCheckpoint = previous
            historyRevision++
            if (!directStrokeStep) cleanupHistoryFiles()
        } catch (e: Exception) {
            setStatus("No se pudo recuperar el historial: ${e.message}")
        }
    }

    private fun redoGlobal() {
        if (historySnapshotWriteInProgress || pendingHistorySnapshots.isNotEmpty()) {
            setStatus("Preparando el historial…")
            return
        }
        flushPendingHistory()
        if (redoHistory.isEmpty()) return
        val next = redoHistory.last()
        val current = lastHistoryCheckpoint ?: return
        try {
            val strokePatch = next.lastStrokePatch
            val directStrokeStep = strokePatch != null &&
                next.baseFile == current.baseFile &&
                next.patchTail?.previous === current.patchTail
            if (directStrokeStep) {
                drawing.applyHistoryPatch(strokePatch!!, useAfter = true)
            } else {
                restoreHistoryState(next)
            }
            redoHistory.removeLast()
            undoHistory.addLast(current)
            trimHistory(undoHistory)
            lastHistoryCheckpoint = next
            historyRevision++
            if (!directStrokeStep) cleanupHistoryFiles()
            maybeScheduleHistoryCompaction()
        } catch (e: Exception) {
            setStatus("No se pudo recuperar el historial: ${e.message}")
        }
    }

    private fun updateTimeline() {
        if (!::timelineView.isInitialized) return
        timelineView.setData(
            frameDurations.toList(),
            currentFrame,
            waveform,
            audioDurationMs,
            mediaPlayer?.currentPosition ?: frameStartTime(currentFrame)
        )
    }

    private fun addFrame() {
        setStatus("Plano agregado")
        frameDurations.add(3000)
        currentFrame = frameDurations.lastIndex
        drawing.setFrame(currentFrame)
        updateFrameStatus()
        updateTimeline()
        recordHistory()
        scheduleAutosave()
    }

    private fun duplicateFrame() {
        setStatus("Plano duplicado")
        val target = currentFrame + 1
        drawing.duplicateFrame(currentFrame, target)
        frameDurations.add(target, frameDurations[currentFrame])
        currentFrame = target
        drawing.setFrame(currentFrame)
        updateFrameStatus()
        updateTimeline()
        recordHistory()
        scheduleAutosave()
    }

    private fun splitFrame(index: Int, firstDuration: Int) {
        if (index !in frameDurations.indices) return
        if (historySnapshotWriteInProgress || pendingHistorySnapshots.isNotEmpty()) {
            setStatus("Espera a que termine el corte anterior")
            return
        }
        beginHeaderLoading()
        handler.post {
            try {
                if (index !in frameDurations.indices) { endHeaderLoading(); return@post }
                val originalDuration = frameDurations[index]
                if (originalDuration < 200) { endHeaderLoading(); return@post }
                val first = firstDuration.coerceIn(100, originalDuration - 100)
                val second = originalDuration - first
                val target = index + 1
                drawing.duplicateFrame(index, target)
                frameDurations[index] = first
                frameDurations.add(target, second)
                currentFrame = target
                drawing.setFrame(currentFrame)
                setStatus("Plano cortado")
                updateFrameStatus()
                updateTimeline()
                scheduleAutosave()
                recordHistoryAsync { endHeaderLoading() }
            } catch (error: Exception) {
                endHeaderLoading()
                setStatus("No se pudo cortar el plano: ${error.message}")
            }
        }
    }

    private fun deleteFrame() {
        if (frameDurations.size <= 1) {
            this.showCenteredToast("El proyecto debe conservar al menos un plano", Toast.LENGTH_SHORT)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Eliminar plano")
            .setMessage("¿Eliminar el plano ${currentFrame + 1}? El plano anterior ocupará su duración.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Eliminar") { _, _ ->
                val removedDuration = frameDurations.removeAt(currentFrame)
                if (currentFrame > 0) {
                    frameDurations[currentFrame - 1] += removedDuration
                } else if (frameDurations.isNotEmpty()) {
                    // If the first shot is removed, the new first shot absorbs its duration.
                    frameDurations[0] += removedDuration
                }
                drawing.removeFrame(currentFrame)
                currentFrame = currentFrame.coerceAtMost(frameDurations.lastIndex)
                drawing.setFrame(currentFrame)
                setStatus("Plano eliminado")
                updateFrameStatus()
                updateTimeline()
                recordHistory()
                scheduleAutosave()
            }.show()
    }

    private fun moveSelectedFrame(direction: Int) {
        val target = currentFrame + direction
        if (target !in frameDurations.indices) {
            this.showCenteredToast("La toma ya está en ese extremo", Toast.LENGTH_SHORT)
            return
        }
        moveFrame(currentFrame, target)
    }

    private fun moveFrame(from: Int, to: Int) {
        if (from !in frameDurations.indices || to !in frameDurations.indices || from == to) return
        val duration = frameDurations.removeAt(from)
        frameDurations.add(to, duration)
        drawing.moveFrame(from, to)
        currentFrame = to
        drawing.setFrame(currentFrame)
        setStatus("Plano movido")
        updateFrameStatus()
        updateTimeline()
        recordHistory()
        scheduleAutosave()
    }

    private fun changeDuration(delta: Int) {
        val minDuration = 100
        frameDurations[currentFrame] = (frameDurations[currentFrame] + delta).coerceAtLeast(minDuration)
        updateFrameStatus()
        updateTimeline()
        recordHistory()
        scheduleAutosave()
    }

    private fun editDuration() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(java.util.Locale.US, "%.2f", frameDurations[currentFrame] / 1000f))
            hint = "Segundos"
        }
        AlertDialog.Builder(this)
            .setTitle("Duración del plano ${currentFrame + 1}")
            .setMessage("Introduce la duración en segundos")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aplicar") { _, _ ->
                val seconds = input.text.toString().replace(',', '.').toFloatOrNull()
                if (seconds != null && seconds > 0f) {
                    frameDurations[currentFrame] = (seconds * 1000).toInt().coerceAtLeast(100)
                    updateFrameStatus()
                    updateTimeline()
                    recordHistory()
                    scheduleAutosave()
                }
            }.show()
    }

    private fun addTextNote() {
        val input = EditText(this).apply {
            hint = "Texto descriptivo del plano"
            setText(drawing.currentNote())
            setSelection(text.length)
        }
        AlertDialog.Builder(this).setTitle("Editar texto del plano").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                drawing.setFrameText(input.text.toString().trim(), drawing.currentColor())
                scheduleAutosave()
            }
            .setNeutralButton("Quitar texto", null)
            .show()
            .also { dialog ->
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                    drawing.setFrameText("", drawing.currentColor())
                    scheduleAutosave()
                    dialog.dismiss()
                }
            }
    }

    private fun showBrushColorPalette() {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        val picker = HueSatValPickerView(this, drawing.currentHue(), drawing.currentSaturation()/100f, drawing.currentValue()/100f) { h, sat, v ->
            drawing.setColorFromHsv(h, sat, v); scheduleAutosave()
        }
        panel.addView(picker, LinearLayout.LayoutParams(dp(280), dp(280)))
        val preview = View(this).apply { setBackgroundColor(drawing.currentColor()) }
        panel.addView(preview, LinearLayout.LayoutParams(-1, dp(24)))
        val opacityLabel = TextView(this).apply { text = "Opacidad ${drawing.brushOpacity()}%"; setTextColor(Color.WHITE); textSize = 12f }
        panel.addView(opacityLabel)
        val opacity = HorizontalSliderView(this, "", 0, 100, drawing.brushOpacity()) { value ->
            drawing.configureBrush(drawing.activeBrushSize(), value * 255 / 100, drawing.pressureEnabled())
            opacityLabel.text = "Opacidad $value%"
            scheduleAutosave()
        }
        panel.addView(opacity, LinearLayout.LayoutParams(-1, dp(32)))
        AlertDialog.Builder(this).setTitle("Fill Color").setView(panel).setPositiveButton("Listo", null).show()
    }

    private fun chooseImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_IMAGE)
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var sample = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while (halfHeight / sample >= reqHeight && halfWidth / sample >= reqWidth) {
                sample *= 2
            }
        }
        return sample.coerceAtLeast(1)
    }

    private fun chooseSrt() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/x-subrip", "application/octet-stream", "text/plain"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_SRT)
    }

    private data class SrtBlock(val startMs: Int, val endMs: Int, val text: String)

    private fun queryDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun parseSrtBlocks(source: String): List<SrtBlock> {
        val normalized = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val timestamp = Regex("(\\d{2,}):(\\d{2}):(\\d{2})[,\\.](\\d{1,3})\\s*-->\\s*(\\d{2,}):(\\d{2}):(\\d{2})[,\\.](\\d{1,3})")
        fun toMs(h: String, m: String, sec: String, fraction: String): Int {
            val millis = fraction.padEnd(3, '0').take(3).toInt()
            return (((h.toLong() * 3600 + m.toLong() * 60 + sec.toLong()) * 1000L) + millis).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        val lines = normalized.lines()
        val blocks = mutableListOf<SrtBlock>()
        var i = 0
        while (i < lines.size) {
            val match = timestamp.find(lines[i])
            if (match == null) { i++; continue }
            val start = toMs(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
            val end = toMs(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
            i++
            val textLines = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() && timestamp.find(lines[i]) == null) {
                textLines.add(lines[i].trim())
                i++
            }
            val text = textLines.joinToString(" ").trim()
            if (text.isNotBlank() && end > start) blocks.add(SrtBlock(start, end, text))
        }
        return blocks
    }

    private fun importSrtAsNewSession(displayName: String, blocks: List<SrtBlock>) {
        if (blocks.isEmpty()) throw IllegalArgumentException("No se encontraron bloques con tiempos y textos válidos")

        // Preserve the session currently open before replacing the workspace.
        saveSession(showMessage = false)
        saveLocalSnapshot()

        stopPlayback()
        mediaPlayer?.release()
        mediaPlayer = null
        audioUri = null
        audioDurationMs = 0
        waveform = FloatArray(0)

        projectName = displayName.substringBeforeLast('.', displayName).ifBlank { "Storyboard SRT" }
        frameDurations.clear()
        frameDurations.addAll(blocks.map { (it.endMs - it.startMs).coerceAtLeast(100) })
        currentFrame = 0
        drawing.clearProject()
        updatePaperColorIndicator()
        activeSessionAssetDirectory?.deleteRecursively()
        activeSessionAssetDirectory = null
        blocks.forEachIndexed { index, block ->
            drawing.setFrame(index)
            drawing.setFrameText(block.text, drawing.currentColor())
        }
        drawing.setFrame(0)
        drawing.resetViewport()
        refreshActiveToolControls()
        if (::projectTitleLabel.isInitialized) projectTitleLabel.text = projectName
        updateFrameStatus()
        updateTimeline()
        saveSession(showMessage = false)
        saveLocalSnapshot()
        resetHistory()
        setStatus("SRT importado · ${blocks.size} planos creados")
        this.showCenteredToast("Sesión creada: $projectName · ${blocks.size} planos", Toast.LENGTH_LONG)
    }

    private data class TaskProgressUi(
        val dialog: Dialog,
        val update: (Int, String) -> Unit
    )

    /** Modal 50%-black loading layer with a thick, determinate white progress bar. */
    private fun showTaskProgress(title: String): TaskProgressUi {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(128, 0, 0, 0))
            isClickable = true
            isFocusable = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(20), dp(32), dp(20))
        }
        val label = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14))
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.argb(70, 255, 255, 255))
            minimumHeight = dp(12)
        }
        content.addView(label, LinearLayout.LayoutParams(dp(300), -2))
        content.addView(progress, LinearLayout.LayoutParams(dp(300), dp(12)))
        overlay.addView(content, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val dialog = Dialog(this).apply {
            setContentView(overlay)
            setCancelable(false)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            show()
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val update: (Int, String) -> Unit = { value, message ->
            runOnUiThread {
                if (dialog.isShowing) {
                    progress.progress = value.coerceIn(0, 100)
                    if (message.isNotBlank()) label.text = message
                }
            }
        }
        return TaskProgressUi(dialog, update)
    }

    private class CountingOutputStream(
        output: OutputStream,
        private val onBytes: (Long) -> Unit
    ) : FilterOutputStream(output) {
        private var count = 0L
        override fun write(b: Int) {
            out.write(b); count++; onBytes(count)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len); count += len; onBytes(count)
        }
    }

    private fun showImportLoading(): Dialog {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(128, 0, 0, 0))
            isClickable = true
            isFocusable = true
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.TRANSPARENT)
        }
        overlay.addView(progress, FrameLayout.LayoutParams(dp(220), dp(6), Gravity.CENTER))
        return Dialog(this).apply {
            setContentView(overlay)
            setCancelable(false)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            window?.setDimAmount(0f)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            show()
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    private fun chooseAudio() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, 101)
    }

    @Deprecated("Legacy callback retained for broad Android compatibility")
    @android.annotation.SuppressLint("WrongConstant")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            REQUEST_SESSION -> {
                val persistableFlags = data.flags and
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                if (persistableFlags != 0) {
                    try { contentResolver.takePersistableUriPermission(uri, persistableFlags) } catch (_: Exception) { }
                }
                loadSessionFromUriAsync(
                    uri,
                    saveCurrent = true,
                    saveSnapshot = false,
                    successMessage = "Sesión abierta correctamente"
                )
            }
            REQUEST_SRT -> {
                beginHeaderLoading()
                val loading = showImportLoading()
                Thread {
                    try {
                        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Importado.srt"
                        val srtText = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            ?: throw IllegalArgumentException("No se pudo leer el archivo SRT")
                        val parsedBlocks = parseSrtBlocks(srtText)
                        runOnUiThread {
                            try {
                                importSrtAsNewSession(displayName, parsedBlocks)
                            } catch (e: Exception) {
                                this.showCenteredToast("No se pudo importar el SRT: ${e.message}", Toast.LENGTH_LONG)
                            } finally {
                                loading.dismiss()
                                endHeaderLoading()
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            loading.dismiss()
                            endHeaderLoading()
                            this.showCenteredToast("No se pudo importar el SRT: ${e.message}", Toast.LENGTH_LONG)
                        }
                    }
                }.start()
            }
            REQUEST_IMAGE -> {
                beginHeaderLoading()
                if (data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                    } catch (_: UnsupportedOperationException) {
                    }
                }
                val loading = showImportLoading()
                Thread {
                    try {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        contentResolver.openInputStream(uri).use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                            throw IllegalArgumentException("No se pudieron leer las dimensiones de la imagen")
                        }
                        val fitScale = min(1920f / bounds.outWidth, 1080f / bounds.outHeight)
                        val decodeWidth = max(1, (bounds.outWidth * fitScale).toInt())
                        val decodeHeight = max(1, (bounds.outHeight * fitScale).toInt())
                        val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, decodeWidth, decodeHeight)
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        }
                        val bitmap = contentResolver.openInputStream(uri).use { stream ->
                            BitmapFactory.decodeStream(stream, null, options)
                        } ?: throw IllegalArgumentException("Formato de imagen no compatible")
                        runOnUiThread {
                            try {
                                drawing.addReferenceImage(bitmap)
                                updateReferenceImageControls()
                                referenceTransformActions?.visibility = View.VISIBLE
                                referenceImageOpacitySlider?.isEnabled = false
                                referenceImageTransformButton?.isEnabled = false
                                referenceImageTransformButton?.let { CanvasFullscreenControls.updateToggleIcon(this@MainActivity, it, true) }
                                scheduleAutosave()
                                this.showCenteredToast("Imagen de referencia incorporada al plano", Toast.LENGTH_SHORT)
                            } catch (e: Exception) {
                                bitmap.recycle()
                                this.showCenteredToast("No se pudo importar: ${e.message}", Toast.LENGTH_LONG)
                            } finally {
                                loading.dismiss()
                                endHeaderLoading()
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            loading.dismiss()
                            endHeaderLoading()
                            this.showCenteredToast("No se pudo importar: ${e.message}", Toast.LENGTH_LONG)
                        }
                    }
                }.start()
            }
            101 -> {
                try {
                    if (data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    attachAudio(uri, persistPermission = false)
                    scheduleAutosave()
                } catch (e: Exception) {
                    setStatus("No se pudo abrir el audio: ${e.message}")
                }
            }
            102 -> {
                try {
                    val staged = File(cacheDir, "session_export_${SystemClock.uptimeMillis()}.sbd")
                    writeProjectArchiveAsync(staged) { error ->
                        if (error != null) setStatus("No se pudo exportar la sesión: ${error.message}")
                        else {
                            beginHeaderLoading()
                            Thread({
                                try {
                                    contentResolver.openOutputStream(uri)?.use { output ->
                                        staged.inputStream().use { it.copyTo(output, 64 * 1024) }
                                    } ?: throw IllegalStateException("No se pudo crear el archivo")
                                    handler.post {
                                        staged.delete()
                                        endHeaderLoading()
                                        if (!isDestroyed) this.showCenteredToast("Archivo de sesión guardado", Toast.LENGTH_LONG)
                                    }
                                } catch (exportError: Exception) {
                                    staged.delete()
                                    handler.post {
                                        endHeaderLoading()
                                        if (!isDestroyed) setStatus("No se pudo exportar la sesión: ${exportError.message}")
                                    }
                                }
                            }, "StoryboardSessionExport").start()
                        }
                    }
                } catch (error: Exception) { setStatus("No se pudo exportar la sesión: ${error.message}") }
            }
            103 -> {
                if (data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) {
                    try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
                }
                loadSessionFromUriAsync(
                    uri,
                    saveCurrent = true,
                    saveSnapshot = true,
                    successMessage = "Sesión cargada"
                )
            }
        }
    }
    private fun extractWaveform(uri: Uri, onProgress: ((Int) -> Unit)? = null): FloatArray {
        val bucketCount = 3200
        val peaks = FloatArray(bucketCount)
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            extractor = MediaExtractor()
            extractor.setDataSource(this, uri, null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i
                    format = candidate
                    break
                }
            }
            if (track < 0 || format == null) return peaks
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return peaks
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val estimatedSamples = max(1L, durationUs * sampleRate.toLong() * channels / 1_000_000L)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var sampleCounter = 0L
            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        val sampleSize = if (inputBuffer != null) extractor.readSampleData(inputBuffer, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val sampleTime = extractor.sampleTime
                            codec.queueInputBuffer(inputIndex, 0, sampleSize, sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10000)
                when {
                    outputIndex >= 0 -> {
                        val output = codec.getOutputBuffer(outputIndex)
                        if (output != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buffer = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            while (buffer.remaining() >= 2) {
                                val value = abs(buffer.short.toInt()) / 32768f
                                val bucket = min(bucketCount - 1, ((sampleCounter * bucketCount) / estimatedSamples).toInt())
                                if (value > peaks[bucket]) peaks[bucket] = value
                                sampleCounter++
                            }
                            if (durationUs > 0L) {
                                val decodedUs = info.presentationTimeUs.coerceAtLeast(0L)
                                onProgress?.invoke((decodedUs * 100L / durationUs).toInt().coerceIn(0, 100))
                            }
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { /* decoded PCM format now available */ }
                }
            }
        } catch (_: Exception) {
            // Waveform is optional: audio playback remains available if a device codec rejects decoding.
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor?.release() } catch (_: Exception) {}
        }
        return peaks
    }

    private fun attachAudio(uri: Uri, persistPermission: Boolean, showProgress: Boolean = false) {
        beginHeaderLoading()
        var headerLoadingActive = true
        fun finishHeaderLoading() {
            if (headerLoadingActive) { headerLoadingActive = false; endHeaderLoading() }
        }
        var taskProgress: TaskProgressUi? = null
        var playerPrepared = false
        var waveformFinished = false
        fun finishAudioLoadingIfReady() {
            if (playerPrepared && waveformFinished) {
                taskProgress?.update?.invoke(100, "Audio cargado")
                taskProgress?.dialog?.dismiss()
                finishHeaderLoading()
            }
        }
        try {
            if (showProgress) taskProgress = showTaskProgress("Cargando audio…")
            if (persistPermission) {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            audioUri = uri
            audioActionButton?.contentDescription = "Reemplazar audio"
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                setOnPreparedListener { player ->
                    audioDurationMs = player.duration
                    playerPrepared = true
                    taskProgress?.update?.invoke(10, "Preparando reproducción…")
                    updateTimeline()
                    setStatus("Audio cargado · ${formatTime(audioDurationMs)}")
                    scheduleAutosave()
                    finishAudioLoadingIfReady()
                }
                setOnCompletionListener {
                    stopPlayback()
                    seekToTimelinePosition(0)
                }
                setOnErrorListener { _, _, _ ->
                    setStatus("No se pudo reproducir el audio")
                    playerPrepared = true
                    finishAudioLoadingIfReady()
                    true
                }
                prepareAsync()
            }
            waveform = FloatArray(0)
            timelineView.setAudioLoading(true)
            updateTimeline()
            Thread {
                val extracted = extractWaveform(uri) { percent ->
                    taskProgress?.update?.invoke(10 + percent * 89 / 100, "Analizando audio… $percent%")
                }
                runOnUiThread {
                    waveform = extracted
                    waveformFinished = true
                    timelineView.setAudioLoading(false)
                    updateTimeline()
                    finishAudioLoadingIfReady()
                }
            }.start()
        } catch (e: Exception) {
            taskProgress?.dialog?.dismiss()
            finishHeaderLoading()
            setStatus("No se pudo recuperar el audio: ${e.message}")
        }
    }

    private fun playbackPrefetchIndices(index: Int): List<Int> {
        if (frameDurations.isEmpty()) return emptyList()
        val end = min(frameDurations.lastIndex, index + 5)
        return if (index < end) (index + 1..end).toList() else emptyList()
    }

    private fun timelineScrubPrefetchIndices(index: Int): List<Int> {
        if (frameDurations.isEmpty()) return emptyList()
        val start = (index - 3).coerceAtLeast(0)
        val end = (index + 3).coerceAtMost(frameDurations.lastIndex)
        return (start..end).filter { it != index }
    }

    private fun toggleAudio() {
        val player = mediaPlayer
        if (player?.isPlaying == true || sequencePlaying) {
            stopPlayback()
            return
        }
        drawing.startPlaybackPreview(currentFrame, playbackPrefetchIndices(currentFrame))
        if (player != null && audioDurationMs > 0) {
            val start = frameStartTime(currentFrame).coerceAtMost(audioDurationMs)
            if (player.currentPosition < start || player.currentPosition >= player.duration) {
                player.seekTo(start)
            }
            player.start()
            setButtonIcon(playPauseButton, "ic_pause", 28)
            handler.removeCallbacks(playbackUpdater)
            handler.post(playbackUpdater)
        } else {
            sequencePlaying = true
            sequenceStartPosition = frameStartTime(currentFrame)
            sequenceStartUptime = SystemClock.uptimeMillis()
            setButtonIcon(playPauseButton, "ic_pause", 28)
            handler.removeCallbacks(playbackUpdater)
            handler.post(playbackUpdater)
        }
    }

    private fun stopPlayback() {
        mediaPlayer?.takeIf { it.isPlaying }?.pause()
        sequencePlaying = false
        handler.removeCallbacks(playbackUpdater)
        if (::drawing.isInitialized) drawing.stopPlaybackPreview(currentFrame)
        if (::playPauseButton.isInitialized) setButtonIcon(playPauseButton, "ic_play", 28)
    }

    private fun seekToTimelinePosition(position: Int) {
        val bounded = position.coerceIn(0, totalDuration())
        stopPlayback()
        val frame = if (bounded >= totalDuration()) frameDurations.lastIndex else frameAtTime(bounded)
        selectFrame(frame, false)
        mediaPlayer?.seekTo(bounded.coerceAtMost(audioDurationMs))
        timelineView.setPlayhead(bounded)
        timelineView.centerOnPlayhead()
        timelineView.notifyViewportChanged()
    }

    private fun scheduleAutosave() {
        if (restoringSession) return
        autosaveDirty = true
        versionAutosaveDirty = true
        lastAutosaveChangeUptime = SystemClock.uptimeMillis()
        projectSaveGeneration++

        // The 180-second interval starts with the first unsaved change and is not
        // reset by drawing. When due, saving waits for five continuous idle seconds.
        if (!autosaveScheduled) {
            autosaveScheduled = true
            handler.postDelayed(autosaveRunnable, autosaveIntervalMs)
        }
        if (!versionAutosaveScheduled) {
            versionAutosaveScheduled = true
            handler.postDelayed(versionAutosaveRunnable, autosaveIntervalMs)
        }
    }

    private val autosaveRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || restoringSession || !::drawing.isInitialized) {
                autosaveScheduled = false
                return
            }
            if (!autosaveDirty) {
                autosaveScheduled = false
                return
            }
            val quietTime = SystemClock.uptimeMillis() - lastAutosaveChangeUptime
            val remainingQuietTime = autosaveIdleDelayMs - quietTime
            if (drawing.isStrokeInProgress() || remainingQuietTime > 0L) {
                handler.postDelayed(this, if (drawing.isStrokeInProgress()) 500L else remainingQuietTime.coerceAtLeast(500L))
                return
            }
            saveSession(showMessage = false)
        }
    }

    private val versionAutosaveRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || restoringSession || !::drawing.isInitialized) {
                versionAutosaveScheduled = false
                return
            }
            if (!versionAutosaveDirty) {
                versionAutosaveScheduled = false
                return
            }
            val quietTime = SystemClock.uptimeMillis() - lastAutosaveChangeUptime
            val remainingQuietTime = autosaveIdleDelayMs - quietTime
            if (drawing.isStrokeInProgress() || remainingQuietTime > 0L) {
                handler.postDelayed(this, if (drawing.isStrokeInProgress()) 500L else remainingQuietTime.coerceAtLeast(500L))
                return
            }
            if (sessionSaveInProgress) {
                handler.postDelayed(this, 1_000L)
                return
            }
            if (autosaveDirty || !sessionFile.isFile || sessionFile.length() <= 0L) {
                saveSession(showMessage = false)
                handler.postDelayed(this, 1_000L)
                return
            }
            val versionGeneration = projectSaveGeneration
            try {
                if (!autosaveVersionsDirectory.exists() && !autosaveVersionsDirectory.mkdirs()) {
                    throw java.io.IOException("No se pudo crear la carpeta de versiones de autoguardado")
                }
                beginHeaderLoading()
                projectSaveExecutor.execute {
                    var failure: Exception? = null
                    try {
                        val versionFile = File(autosaveVersionsDirectory, "version_${System.currentTimeMillis()}.sbd")
                        val versionTemp = File(autosaveVersionsDirectory, versionFile.name + ".writing")
                        sessionFile.copyTo(versionTemp, overwrite = true)
                        if (!versionTemp.renameTo(versionFile)) {
                            versionTemp.delete()
                            throw java.io.IOException("No se pudo finalizar la versión histórica")
                        }
                        autosaveVersionsDirectory.listFiles()
                            ?.filter { it.isFile && it.extension.equals("sbd", ignoreCase = true) }
                            ?.sortedByDescending { it.lastModified() }
                            ?.drop(5)
                            ?.forEach { it.delete() }
                    } catch (error: Exception) { failure = error }
                    handler.post {
                        endHeaderLoading()
                        if (isDestroyed) return@post
                        if (failure == null && versionGeneration == projectSaveGeneration) {
                            versionAutosaveDirty = false
                            versionAutosaveScheduled = false
                        } else {
                            versionAutosaveScheduled = true
                            handler.removeCallbacks(this)
                            handler.postDelayed(this, if (failure == null) autosaveIntervalMs else 30_000L)
                            if (failure != null) {
                                android.util.Log.e("StoryboardStudio", "Versioned autosave failed", failure)
                                setStatus("Error en versión de autoguardado: ${failure.message}")
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                endHeaderLoading()
                android.util.Log.e("StoryboardStudio", "Versioned autosave failed", error)
                setStatus("Error en versión de autoguardado: ${error.message}")
                handler.postDelayed(this, 30_000L)
            }
        }
    }

    private fun editProjectName() {
        val input = EditText(this).apply {
            setText(projectName)
            hint = "Nombre del proyecto"
            selectAll()
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Nombre de la sesión")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar nombre") { _, _ ->
                val nextName = input.text.toString().trim()
                if (nextName.isNotBlank()) {
                    projectName = nextName
                    updateFrameStatus()
                    updateTimeline()
                    scheduleAutosave()
                    this.showCenteredToast("Nombre actualizado", Toast.LENGTH_SHORT)
                }
            }
            .show()
    }

    private fun safeProjectFileName(): String =
        projectName.trim().ifBlank { "Mi_storyboard" }
            .replace(Regex("[^a-zA-Z0-9áéíóúÁÉÍÓÚñÑ_-]"), "_")
            .replace(Regex("_+"), "_")

    private fun saveProject() {
        saveSession(showMessage = true)
        updateFrameStatus()
        updateTimeline()
    }

    private fun buildSessionJson(includeBitmapData: Boolean = true): JSONObject {
        val root = JSONObject()
        root.put("version", 5)
        root.put("projectName", projectName)
        root.put("currentFrame", currentFrame)
        val durations = JSONArray()
        frameDurations.forEach { durations.put(it) }
        root.put("durations", durations)
        root.put("drawing", drawing.toJson(includeBitmapData, releaseInactiveBitmaps = false))
        root.put("audioUri", audioUri?.toString() ?: JSONObject.NULL)
        root.put("audioDurationMs", audioDurationMs)
        return root
    }

    private fun saveSession(showMessage: Boolean) {
        if (!::drawing.isInitialized || restoringSession || isDestroyed) return
        if (sessionSaveInProgress) {
            sessionSaveQueued = true
            sessionSaveQueuedShowMessage = sessionSaveQueuedShowMessage || showMessage
            return
        }
        sessionSaveInProgress = true
        val savedGeneration = projectSaveGeneration
        writeProjectArchiveAsync(sessionFile) { error ->
            sessionSaveInProgress = false
            if (error == null) {
                if (savedGeneration == projectSaveGeneration) {
                    autosaveDirty = false
                    autosaveScheduled = false
                    handler.removeCallbacks(autosaveRunnable)
                } else autosaveDirty = true
                if (showMessage) {
                    setStatus("Sesión guardada")
                    this.showCenteredToast("Sesión guardada", Toast.LENGTH_SHORT)
                }
            } else {
                setStatus("Error al guardar sesión: ${error.message}")
                android.util.Log.e("StoryboardStudio", "Session save failed", error)
                autosaveDirty = true
                autosaveScheduled = false
                if (!isFinishing && !isDestroyed && !restoringSession) {
                    autosaveScheduled = true
                    handler.removeCallbacks(autosaveRunnable)
                    handler.postDelayed(autosaveRunnable, 30_000L)
                }
            }
            val saveAgain = sessionSaveQueued || (error == null && autosaveDirty)
            val queuedMessage = sessionSaveQueuedShowMessage
            sessionSaveQueued = false
            sessionSaveQueuedShowMessage = false
            if (saveAgain && !isFinishing && !isDestroyed) {
                if (autosaveDirty) {
                    autosaveScheduled = true
                    handler.removeCallbacks(autosaveRunnable)
                    handler.postDelayed(autosaveRunnable, autosaveIdleDelayMs)
                } else {
                    handler.post { saveSession(queuedMessage) }
                }
            } else if (versionAutosaveDirty && !isFinishing && !isDestroyed) {
                versionAutosaveScheduled = true
                handler.removeCallbacks(versionAutosaveRunnable)
                handler.post(versionAutosaveRunnable)
            }
        }
    }

    private fun applySessionJson(root: JSONObject, assetDirectory: File? = null) {
        restoringSession = true
        try {
            stopPlayback()
            val savedAudioRaw = root.optString("audioUri", "")
            val savedAudio = if (savedAudioRaw == "null") "" else savedAudioRaw
            val currentAudio = audioUri?.toString().orEmpty()
            val sameAudioSource = savedAudio == currentAudio
            if (!sameAudioSource) {
                mediaPlayer?.release()
                mediaPlayer = null
                audioUri = null
                audioDurationMs = 0
                waveform = FloatArray(0)
            }

            projectName = root.optString("projectName", "Mi storyboard")
            if (::projectTitleLabel.isInitialized) projectTitleLabel.text = projectName
            frameDurations.clear()
            val savedDurations = root.optJSONArray("durations")
            if (savedDurations != null && savedDurations.length() > 0) {
                for (i in 0 until savedDurations.length()) {
                    frameDurations.add(savedDurations.optInt(i, 3000).coerceAtLeast(100))
                }
            } else {
                frameDurations.add(3000)
            }

            currentFrame = root.optInt("currentFrame", 0).coerceIn(0, frameDurations.lastIndex)
            drawing.loadJson(root.optJSONObject("drawing") ?: JSONObject(), assetDirectory, currentFrame)
            adoptSessionAssets(assetDirectory)
            drawing.resetViewport()
            drawing.setFrame(currentFrame)

            if (!sameAudioSource && savedAudio.isNotBlank() && savedAudio != "null") {
                attachAudio(Uri.parse(savedAudio), persistPermission = false)
            }
            updateFrameStatus()
            updateTimeline()
            refreshActiveToolControls()
            updatePaperColorIndicator()
            setStatus("Sesión abierta · ${frameDurations.size} planos")
        } finally {
            restoringSession = false
        }
        scheduleAutosave()
    }

    private fun showArchivoPopup(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Guardar copia en la aplicación").setOnMenuItemClickListener { saveLocalSnapshot(); true }
        popup.menu.add("Ver sesiones recientes").setOnMenuItemClickListener { showLocalSessionsDialog(); true }
        popup.menu.add("Guardar como archivo…").setOnMenuItemClickListener { saveSessionAsFile(); true }
        popup.menu.add("Abrir sesión desde archivo…").setOnMenuItemClickListener { openSessionFile(); true }
        popup.menu.add("Crear sesión nueva").setOnMenuItemClickListener { confirmNewSession(); true }
        popup.show()
    }

    private fun showSessionDialog() {
        val options = arrayOf(
            "Guardar copia en la aplicación",
            "Ver sesiones recientes",
            "Guardar como archivo…",
            "Abrir sesión desde archivo…",
            "Crear sesión nueva"
        )
        AlertDialog.Builder(this)
            .setTitle("Administrar sesiones")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> saveLocalSnapshot()
                    1 -> showLocalSessionsDialog()
                    2 -> saveSessionAsFile()
                    3 -> openSessionFile()
                    4 -> confirmNewSession()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun saveLocalSnapshot() {
        try {
            if (!sessionsDirectory.exists() && !sessionsDirectory.mkdirs()) throw IllegalStateException("No se pudo crear la carpeta de sesiones")
            val base = projectName.trim().ifBlank { "Storyboard" }
                .replace(Regex("[^a-zA-Z0-9áéíóúÁÉÍÓÚñÑ_-]"), "_")
            val stamp = java.text.SimpleDateFormat("dd-MM-yyyy", java.util.Locale.US).format(java.util.Date())
            val file = File(sessionsDirectory, "${base}_$stamp.sbd")
            writeProjectArchiveAsync(file) { error ->
                if (error == null) {
                    setStatus("Sesión guardada: ${sessionsDirectory.absolutePath}")
                    this.showCenteredToast("Sesión guardada en Documentos/BVStoryBoarder/Sessions/${file.name}", Toast.LENGTH_LONG)
                } else setStatus("No se pudo guardar la copia: ${error.message}")
            }
        } catch (error: Exception) { setStatus("No se pudo guardar la copia: ${error.message}") }
    }

    private fun showLocalSessionsDialog() {
        val files = sessionsDirectory.listFiles { file ->
            file.isFile && (file.name.endsWith(".sbd") || file.name.endsWith(".storyboard.json"))
        }?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Sesiones recientes")
                .setMessage("Todavía no hay sesiones guardadas en Documentos/BVStoryBoarder/Sessions.")
                .setPositiveButton("Aceptar", null)
                .show()
            return
        }
        val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault())
        val labels = files.map { file ->
            "${file.nameWithoutExtension}  ·  ${dateFormat.format(java.util.Date(file.lastModified()))}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Sesiones recientes")
            .setItems(labels) { _, which ->
                loadSessionPackageAsync(
                    files[which],
                    saveCurrent = true,
                    saveSnapshot = true,
                    successMessage = "Sesión abierta"
                )
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun saveSessionAsFile() {
        val nameInput = EditText(this).apply {
            setText(projectName)
            hint = "Nombre de la sesión"
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Guardar sesión")
            .setMessage("La sesión se guardará en Documentos/BVStoryBoarder/sessions.")
            .setView(nameInput)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isNotBlank()) projectName = name
                if (::projectTitleLabel.isInitialized) projectTitleLabel.text = projectName
                updateFrameStatus()
                updateTimeline()
                saveLocalSnapshot()
                scheduleAutosave()
            }
            .show()
    }

    private fun openSessionFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/octet-stream", "application/json", "text/plain", "application/x-json"
            ))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_SESSION)
        } catch (e: Exception) {
            setStatus("No se pudo abrir el selector de archivos: ${e.message}")
            this.showCenteredToast("No se pudo abrir el selector de archivos", Toast.LENGTH_SHORT)
        }
    }

    private fun confirmNewSession() {
        AlertDialog.Builder(this)
            .setTitle("Crear sesión nueva")
            .setMessage("Se guardará la sesión actual automáticamente antes de crear un proyecto vacío.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Crear") { _, _ ->
                saveSession(showMessage = false)
                saveLocalSnapshot()
                stopPlayback()
                mediaPlayer?.release()
                mediaPlayer = null
                audioUri = null
                audioDurationMs = 0
                waveform = FloatArray(0)
                frameDurations.clear()
                frameDurations.add(3000)
                currentFrame = 0
                projectName = "Mi storyboard"
                if (::projectTitleLabel.isInitialized) projectTitleLabel.text = projectName
                drawing.clearProject()
                refreshActiveToolControls()
                updatePaperColorIndicator()
                activeSessionAssetDirectory?.deleteRecursively()
                activeSessionAssetDirectory = null
                drawing.resetViewport()
                drawing.setFrame(0)
                updateFrameStatus()
                updateTimeline()
                scheduleAutosave()
                setStatus("Nueva sesión")
            }
            .show()
    }
    private fun prepareStorageFolders() {
        listOf(
            File(appStorageDirectory, "Autosave"),
            autosaveVersionsDirectory,
            sessionsDirectory,
            exportsDirectory,
            pdfDirectory
        ).forEach { directory ->
            if (!directory.exists() && !directory.mkdirs()) {
                android.util.Log.w("StoryboardStudio", "Could not create folder: ${directory.absolutePath}")
            }
        }
    }

    private fun migratePreviousStorage() {
        try {
            val oldRoot = File(filesDir, "storyboardstudio")
            val oldAutosave = File(oldRoot, "session.json")
            if (!sessionFile.exists() && oldAutosave.exists()) {
                sessionFile.parentFile?.mkdirs()
                oldAutosave.copyTo(sessionFile, overwrite = false)
            }
            val oldSessions = File(oldRoot, "sessions")
            val previousDocumentsSessions = File(appStorageDirectory, "Sessions")
            listOf(oldSessions, previousDocumentsSessions).filter { it.isDirectory }.forEach { sourceDirectory ->
                sessionsDirectory.mkdirs()
                sourceDirectory.listFiles()?.filter { it.isFile }?.forEach { old ->
                    val target = File(sessionsDirectory, old.name)
                    if (!target.exists()) old.copyTo(target, overwrite = false)
                }
            }
        } catch (e: Exception) {
            // Keep the app usable even if the legacy folder cannot be migrated.
            android.util.Log.w("StoryboardStudio", "Storage migration skipped", e)
        }
    }

    private fun loadSession() {
        val backup = File(sessionFile.parentFile ?: filesDir, sessionFile.name + ".bak")
        val candidates = listOf(sessionFile, backup).filter { it.isFile && it.length() > 0L }
        if (candidates.isEmpty()) { resetHistory(); return }
        beginHeaderLoading()
        val loading = showImportLoading()
        Thread {
            var loaded: Pair<JSONObject, File>? = null
            var loadedFrom: File? = null
            var failure: Exception? = null
            for (candidate in candidates) {
                try {
                    loaded = readSessionPackage(candidate)
                    loadedFrom = candidate
                    break
                } catch (e: Exception) {
                    failure = e
                    android.util.Log.e("StoryboardStudio", "Session load failed: ${candidate.name}", e)
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    loaded?.second?.deleteRecursively()
                    loading.dismiss()
                    endHeaderLoading()
                    return@runOnUiThread
                }
                try {
                    val packageData = loaded
                    if (packageData != null) {
                        applySessionJson(packageData.first, File(packageData.second, "frames"))
                        if (loadedFrom != sessionFile) loadedFrom?.copyTo(sessionFile, overwrite = true)
                        setStatus("Sesión recuperada · ${frameDurations.size} planos")
                    } else if (failure != null) {
                        setStatus("No se pudo recuperar la sesión: ${failure?.message}")
                    }
                    resetHistory()
                } catch (e: Exception) {
                    loaded?.second?.deleteRecursively()
                    setStatus("No se pudo abrir la sesión: ${e.message}")
                    android.util.Log.e("StoryboardStudio", "Session apply failed", e)
                    resetHistory()
                } finally {
                    loading.dismiss()
                    endHeaderLoading()
                }
            }
        }.start()
    }
    private fun writeToDocuments(
        displayName: String,
        mimeType: String,
        subfolder: String,
        writer: (OutputStream) -> Unit
    ) {
        val sessionFolder = safeProjectFileName()
        val relativePath = Environment.DIRECTORY_DOCUMENTS +
            "/BVStoryBoarder/Exports/$sessionFolder/$subfolder/"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // Re-exporting the same session/file replaces the previous result.
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
            contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                selection,
                arrayOf(displayName, relativePath),
                null
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                while (cursor.moveToNext()) {
                    val existing = android.content.ContentUris.withAppendedId(collection, cursor.getLong(idColumn))
                    contentResolver.delete(existing, null, null)
                }
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Android no permitió crear el archivo en Documentos")
            try {
                contentResolver.openOutputStream(uri, "w")?.use(writer)
                    ?: throw IllegalStateException("No se pudo abrir el archivo para escritura")
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                contentResolver.update(uri, ready, null, null)
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                throw e
            }
        } else {
            val base = File(
                getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir,
                "BVStoryBoarder/Exports/$sessionFolder/$subfolder"
            )
            if (!base.exists() && !base.mkdirs()) throw IllegalStateException("No se pudo crear ${base.absolutePath}")
            FileOutputStream(File(base, displayName), false).use(writer)
        }
    }

    private fun exportPdf() {
        beginHeaderLoading()
        val progress = showTaskProgress("Preparando PDF…")
        Thread {
            var document: PdfDocument? = null
            try {
                val pdf = PdfDocument()
                document = pdf
                val total = frameDurations.size.coerceAtLeast(1)
                frameDurations.indices.forEach { index ->
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(1920, 1080, index + 1).create())
                    page.canvas.drawColor(drawing.canvasPaperColor(index))
                    drawing.drawFrameToCanvas(index, page.canvas)
                    pdf.finishPage(page)
                    progress.update(((index + 1) * 85 / total), "Preparando página ${index + 1} de $total")
                }
                progress.update(90, "Guardando PDF…")
                writeToDocuments(
                    "${safeProjectFileName()}.pdf",
                    "application/pdf",
                    "PDF"
                ) { output ->
                    val counted = CountingOutputStream(output) { bytes ->
                        val estimate = (1920L * 1080L * 4L * total).coerceAtLeast(1L)
                        progress.update((90 + (bytes * 9L / estimate).toInt()).coerceAtMost(99), "Escribiendo PDF…")
                    }
                    pdf.writeTo(counted)
                    counted.flush()
                }
                progress.update(100, "Exportación completada")
                runOnUiThread {
                    setStatus("PDF guardado en Documentos/BVStoryBoarder/Exports/${safeProjectFileName()}/PDF")
                    this.showCenteredToast("PDF exportado correctamente", Toast.LENGTH_LONG)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("Error al exportar PDF: ${e.message}")
                    this.showCenteredToast("Falló la exportación PDF: ${e.message}", Toast.LENGTH_LONG)
                }
            } finally {
                try { document?.close() } catch (_: Exception) {}
                runOnUiThread { progress.dialog.dismiss(); endHeaderLoading() }
            }
        }.start()
    }

    private fun exportCurrentPng() {
        val frameIndex = currentFrame
        beginHeaderLoading()
        val progress = showTaskProgress("Exportando plano…")
        Thread {
            try {
                val name = "${safeProjectFileName()}_plano_${(frameIndex + 1).toString().padStart(3, '0')}.png"
                progress.update(5, "Renderizando plano ${frameIndex + 1}…")
                writeToDocuments(name, "image/png", "PNG") { output ->
                    val counted = CountingOutputStream(output) { bytes ->
                        val estimate = 1920L * 1080L * 4L
                        progress.update((5 + (bytes * 90L / estimate).toInt()).coerceAtMost(95), "Codificando PNG…")
                    }
                    drawing.exportFrame(frameIndex, counted)
                    counted.flush()
                }
                progress.update(100, "Exportación completada")
                runOnUiThread {
                    setStatus("PNG guardado en Documentos/BVStoryBoarder/Exports/${safeProjectFileName()}/PNG")
                    this.showCenteredToast("Plano ${frameIndex + 1} exportado correctamente", Toast.LENGTH_LONG)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("Error al exportar PNG: ${e.message}")
                    this.showCenteredToast("Falló la exportación PNG: ${e.message}", Toast.LENGTH_LONG)
                }
            } finally {
                runOnUiThread { progress.dialog.dismiss(); endHeaderLoading() }
            }
        }.start()
    }

    private fun exportAllPng() {
        val total = frameDurations.size.coerceAtLeast(1)
        beginHeaderLoading()
        val progress = showTaskProgress("Exportando todos los planos…")
        Thread {
            try {
                for (i in frameDurations.indices) {
                    val name = "${safeProjectFileName()}_plano_${(i + 1).toString().padStart(3, '0')}.png"
                    val base = i * 100 / total
                    progress.update(base, "Exportando plano ${i + 1} de $total")
                    writeToDocuments(name, "image/png", "PNG") { output ->
                        val counted = CountingOutputStream(output) { bytes ->
                            val estimate = 1920L * 1080L * 4L
                            val withinFrame = (bytes * 100L / estimate).toInt().coerceIn(0, 95)
                            progress.update((base + withinFrame * 100 / total).coerceAtMost(99),
                                "Exportando plano ${i + 1} de $total")
                        }
                        drawing.exportFrame(i, counted)
                        counted.flush()
                    }
                    progress.update((i + 1) * 100 / total, "Exportando plano ${i + 1} de $total")
                }
                progress.update(100, "Exportación completada")
                runOnUiThread {
                    setStatus("$total PNG guardados en Documentos/BVStoryBoarder/Exports/${safeProjectFileName()}/PNG")
                    this.showCenteredToast("$total planos exportados correctamente", Toast.LENGTH_LONG)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("Error al exportar PNG: ${e.message}")
                    this.showCenteredToast("Falló la exportación: ${e.message}", Toast.LENGTH_LONG)
                }
            } finally {
                runOnUiThread { progress.dialog.dismiss(); endHeaderLoading() }
            }
        }.start()
    }

    private fun formatTime(ms: Int): String {
        val seconds = ms / 1000f
        return String.format(java.util.Locale.US, "%.2f s", seconds)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::drawing.isInitialized && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            drawing.releaseCachedBitmaps(releaseActive = false)
        }
    }

    override fun onPause() {
        saveSession(showMessage = false)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autosaveRunnable)
        if (::drawing.isInitialized) drawing.shutdownPlaybackPreviews()
        handler.removeCallbacks(pendingHistoryRunnable)
        if (::drawing.isInitialized) drawing.releaseCachedBitmaps(clearUndoHistory = true)
        clearHistoryFiles(undoHistory)
        clearHistoryFiles(redoHistory)
        lastHistoryCheckpoint = null
        historyExecutor.shutdownNow()
        historyCompactionExecutor.shutdownNow()
        projectSaveExecutor.shutdown()
        activeSessionAssetDirectory?.deleteRecursively()
        activeSessionAssetDirectory = null
        stopPlayback()
        handler.removeCallbacksAndMessages(null)
        versionAutosaveScheduled = false
        mediaPlayer?.release()
        mediaPlayer = null
        super.onDestroy()
    }
}

class TimelineView(context: android.content.Context) : View(context) {
    companion object {
        private const val MIN_ADJACENT_SHOT_MS = 500 // 0.5 seconds, never 5 seconds
    }

    var onSelectFrame: ((Int) -> Unit)? = null
    var onDurationChanged: ((Int, Int) -> Unit)? = null
    var onBoundaryChanged: ((Int, Int, Int) -> Unit)? = null
    var onSeek: ((Int) -> Unit)? = null
    var onScrubStarted: (() -> Unit)? = null
    var onScrubEnded: ((Int) -> Unit)? = null
    var onMoveFrame: ((Int, Int) -> Unit)? = null
    var onResizeFinished: (() -> Unit)? = null
    var onSplitFrame: ((Int, Int) -> Unit)? = null
    var splitMode: Boolean = false
    var onRequestAudio: (() -> Unit)? = null
    var projectLabel: String = "Mi storyboard"
        set(value) {
            if (field != value) {
                field = value
                invalidateStaticTimeline()
                invalidate()
            }
        }

    private var staticTimelineBitmap: Bitmap? = null
    private var staticTimelineStartX = 0
    private var audioPlaceholderBitmap: Bitmap? = null
    private var durations = listOf(3000)
    private var frameStartsMs = intArrayOf(0)
    private var selected = 0
    private var waveform = FloatArray(0)
    private val recentColors = mutableListOf<Int>()
    private var recentColorContainer: LinearLayout? = null
    private var inlineColorPicker: HueSatValPickerView? = null
    private var audioDurationMs = 0
    private var audioLoading = false
    private var playheadMs = 0
    private var pixelsPerSecond = 85f
    private val maxPixelsPerSecond = 147f
    private val density = resources.displayMetrics.density
    private val leftMargin = 0f
    private val rulerHeight = 22f * density
    private val cardsTop = 29f * density
    private val cardHeight = 34f * density
    private val audioTop = 69f * density
    private val audioHeight = 49f * density
    private val handleWidth = 13f * density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var zoomAnchorScreenX: Float? = null
    private var pendingZoomAnchorScreenX: Float? = null
    private var zoomPreDrawListener: android.view.ViewTreeObserver.OnPreDrawListener? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            gestureMode = GestureMode.NONE
            beginZoomInteraction()
            this@TimelineView.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            applyZoomScale(pixelsPerSecond * detector.scaleFactor)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            endZoomInteraction()
            this@TimelineView.parent?.requestDisallowInterceptTouchEvent(false)
        }
    })
    private var gestureMode = GestureMode.NONE
    private var activeIndex = -1
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var originalDuration = 0
    private var originalNextDuration = 0
    private var lastDuration = 0
    private var lastNextDuration = 0
    private var dragTarget = -1
    private var audioVelocityTracker: android.view.VelocityTracker? = null

    private enum class GestureMode { NONE, RESIZE, MOVE, SCRUB, AUDIO_PENDING, PAN_AUDIO }

    private fun invalidateStaticTimeline() {
        staticTimelineBitmap?.let { if (!it.isRecycled) it.recycle() }
        staticTimelineBitmap = null
        staticTimelineStartX = 0
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateStaticTimeline()
    }

    override fun onDetachedFromWindow() {
        invalidateStaticTimeline()
        audioPlaceholderBitmap?.let { if (!it.isRecycled) it.recycle() }
        audioPlaceholderBitmap = null
        super.onDetachedFromWindow()
    }

    private fun ensureStaticTimeline() {
        if (width <= 0 || height <= 0) return
        val scroll = parent as? HorizontalScrollView
        val viewportWidth = (scroll?.width ?: width).coerceAtLeast(1)
        val scrollX = (scroll?.scrollX ?: 0).coerceAtLeast(0)
        val existing = staticTimelineBitmap
        val cachedEnd = staticTimelineStartX + (existing?.width ?: 0)
        if (existing != null && !existing.isRecycled &&
            scrollX >= staticTimelineStartX &&
            scrollX + viewportWidth <= cachedEnd) return

        invalidateStaticTimeline()
        // Cache only a small region ahead of the visible viewport. A full-length
        // timeline can be tens of thousands of pixels wide on long projects.
        val remainingWidth = (width - scrollX).coerceAtLeast(1)
        val tileWidth = min(viewportWidth * 2, remainingWidth).coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(tileWidth, height, Bitmap.Config.ARGB_8888)
        val staticCanvas = Canvas(bitmap)
        staticCanvas.drawColor(Color.rgb(25, 29, 35))
        staticCanvas.save()
        staticCanvas.translate(-scrollX.toFloat(), 0f)
        staticCanvas.clipRect(
            scrollX.toFloat(), 0f,
            (scrollX + tileWidth).toFloat(), height.toFloat()
        )
        drawRuler(staticCanvas)
        drawCards(staticCanvas)
        drawWaveform(staticCanvas)
        staticCanvas.restore()
        staticTimelineBitmap = bitmap
        staticTimelineStartX = scrollX
    }

    fun setData(
        newDurations: List<Int>,
        current: Int,
        newWaveform: FloatArray,
        audioDuration: Int,
        playhead: Int
    ) {
        durations = newDurations
        frameStartsMs = IntArray(durations.size + 1)
        var accumulatedDuration = 0
        durations.forEachIndexed { index, duration ->
            frameStartsMs[index] = accumulatedDuration
            accumulatedDuration += duration
        }
        frameStartsMs[durations.size] = accumulatedDuration
        selected = current.coerceIn(0, max(0, durations.lastIndex))
        waveform = newWaveform
        audioDurationMs = audioDuration
        playheadMs = playhead
        invalidateStaticTimeline()
        requestLayout()
        invalidate()
    }

    fun setAudioLoading(loading: Boolean) {
        audioLoading = loading
        invalidateStaticTimeline()
        invalidate()
    }

    fun setPlayhead(position: Int) {
        playheadMs = position.coerceAtLeast(0)
        invalidate()
    }

    fun setSelectedFrame(index: Int) {
        selected = index.coerceIn(0, max(0, durations.lastIndex))
        // The selected shot is an overlay; cached cards and waveform stay intact.
        invalidate()
    }

    fun beginZoomInteraction() {
        val scroll = parent as? HorizontalScrollView
        val scrollX = scroll?.scrollX ?: 0
        zoomAnchorScreenX = leftMargin + playheadMs / 1000f * pixelsPerSecond - scrollX
    }

    fun endZoomInteraction() {
        zoomAnchorScreenX = null
    }

    private fun applyZoomScale(requestedScale: Float) {
        val nextScale = requestedScale.coerceIn(8f, maxPixelsPerSecond)
        if (abs(nextScale - pixelsPerSecond) < 0.001f) return

        val scroll = parent as? HorizontalScrollView
        val anchorScreenX = zoomAnchorScreenX ?:
            (leftMargin + playheadMs / 1000f * pixelsPerSecond - (scroll?.scrollX ?: 0))

        pixelsPerSecond = nextScale
        // Keep the previous cache until the new width has been measured. The pre-draw
        // callback then restores the playhead anchor and invalidates the cache exactly once.
        requestLayout()
        invalidate()

        pendingZoomAnchorScreenX = anchorScreenX
        if (zoomPreDrawListener == null) {
            val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (viewTreeObserver.isAlive) {
                        viewTreeObserver.removeOnPreDrawListener(this)
                    }
                    zoomPreDrawListener = null

                    val anchor = pendingZoomAnchorScreenX
                    pendingZoomAnchorScreenX = null
                    val currentScroll = parent as? HorizontalScrollView
                    if (anchor != null && currentScroll != null) {
                        val headContentX = leftMargin + playheadMs / 1000f * pixelsPerSecond
                        val maxScrollX = (width - currentScroll.width).coerceAtLeast(0)
                        val targetScrollX = (headContentX - anchor).roundToInt().coerceIn(0, maxScrollX)
                        if (currentScroll.scrollX != targetScrollX) {
                            currentScroll.scrollTo(targetScrollX, 0)
                        }
                    }
                    invalidateStaticTimeline()
                    postInvalidateOnAnimation()
                    return true
                }
            }
            zoomPreDrawListener = listener
            viewTreeObserver.addOnPreDrawListener(listener)
        }
    }

    fun followPlayheadDuringPlayback() {
        val scroll = parent as? HorizontalScrollView ?: return
        val viewportWidth = scroll.width
        if (viewportWidth <= 0) return

        val headContentX = leftMargin + playheadMs / 1000f * pixelsPerSecond
        val headScreenX = headContentX - scroll.scrollX
        val edgeInset = min(max(24f * density, viewportWidth * 0.08f), viewportWidth / 3f)
        val rightLimit = viewportWidth - edgeInset

        // Advance by almost one viewport when the head reaches the right edge,
        // placing it near the left edge so it can travel across the timeline again.
        if (headScreenX >= rightLimit || (playheadMs > 0 && headScreenX < edgeInset)) {
            val maxScrollX = (width - viewportWidth).coerceAtLeast(0)
            val targetScrollX = (headContentX - edgeInset).roundToInt().coerceIn(0, maxScrollX)
            if (targetScrollX != scroll.scrollX) {
                scroll.scrollTo(targetScrollX, 0)
                notifyViewportChanged()
            }
        }
    }

    fun changeZoom(factor: Float): Int {
        applyZoomScale(pixelsPerSecond * factor)
        return (((pixelsPerSecond - 8f) / (maxPixelsPerSecond - 8f)) * 100f).toInt().coerceIn(0, 100)
    }

    fun zoomToFitAll(): Int {
        val scroll = parent as? HorizontalScrollView
        val viewport = (scroll?.width ?: width).toFloat().coerceAtLeast(1f)
        val totalSeconds = max(durations.sum(), audioDurationMs).coerceAtLeast(1) / 1000f
        pixelsPerSecond = (viewport / totalSeconds).coerceIn(8f, maxPixelsPerSecond)
        val progress = (((pixelsPerSecond - 8f) / (maxPixelsPerSecond - 8f)) * 100f).toInt().coerceIn(0, 100)
        invalidateStaticTimeline()
        requestLayout()
        invalidate()
        scroll?.post { scroll.scrollTo(0, 0) }
        return progress
    }

    fun setZoomProgress(progress: Int) {
        val nextScale = 8f + (progress.coerceIn(0, 100) / 100f) * (maxPixelsPerSecond - 8f)
        applyZoomScale(nextScale)
    }

    fun setZoomLevel(level: Float) {
        applyZoomScale(85f * level)
    }

    fun centerOnPlayhead() {
        val parent = parent as? HorizontalScrollView ?: return
        val x = leftMargin + playheadMs / 1000f * pixelsPerSecond
        parent.smoothScrollTo((x - parent.width / 2f).toInt().coerceAtLeast(0), 0)
        notifyViewportChanged()
    }

    fun notifyViewportChanged() {
        val scroll = parent as? HorizontalScrollView ?: return
        val left = scroll.scrollX.coerceAtLeast(0)
        val right = left + scroll.width.coerceAtLeast(1)
        val cachedRight = staticTimelineStartX + (staticTimelineBitmap?.width ?: 0)
        if (staticTimelineBitmap == null || left < staticTimelineStartX || right > cachedRight) {
            invalidateStaticTimeline()
        }
        postInvalidateOnAnimation()
    }

    private fun contentDurationMs(): Int = max(durations.sum(), audioDurationMs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val contentWidth = contentDurationMs() / 1000f * pixelsPerSecond
        val desiredWidth = max(MeasureSpec.getSize(widthMeasureSpec).toFloat(), contentWidth).toInt()
        val desiredHeight = (178f * density).toInt()
        setMeasuredDimension(resolveSize(desiredWidth, widthMeasureSpec), resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ensureStaticTimeline()
        staticTimelineBitmap?.let { canvas.drawBitmap(it, staticTimelineStartX.toFloat(), 0f, null) }
        drawSelectedFrameHighlight(canvas)
        drawWaveformStatus(canvas)
        drawPlayhead(canvas)
    }

    private fun drawRuler(canvas: Canvas) {
        paint.color = Color.rgb(43, 49, 58)
        canvas.drawRect(0f, 0f, width.toFloat(), rulerHeight, paint)
        paint.color = Color.rgb(160, 174, 190)
        paint.textSize = 11f * density
        paint.strokeWidth = 1f * density
        val totalSeconds = ceil(contentDurationMs() / 1000f).toInt()
        val step = when { pixelsPerSecond >= 110f -> 1; pixelsPerSecond >= 55f -> 5; else -> 10 }
        var second = 0
        while (second <= totalSeconds) {
            val x = leftMargin + second * pixelsPerSecond
            canvas.drawLine(x, rulerHeight - 7f * density, x, rulerHeight, paint)
            if (second % step == 0) {
                val label = String.format(java.util.Locale.US, "%02d:%02d", second / 60, second % 60)
                canvas.drawText(label, x + 3f * density, 17f * density, paint)
            }
            second += 1
        }
    }

    private fun drawCards(canvas: Canvas) {
        var elapsed = 0
        durations.forEachIndexed { index, duration ->
            val x = leftMargin + elapsed / 1000f * pixelsPerSecond
            val w = max(55f * density, duration / 1000f * pixelsPerSecond)
            val rect = RectF(x, cardsTop, x + w, cardsTop + cardHeight)
            paint.color = Color.rgb(112, 112, 112)
            canvas.drawRect(rect, paint)
            paint.color = Color.WHITE
            paint.textSize = 12f * density
            paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            val label = "${projectLabel}_${index + 1}"
            canvas.drawText(label, x + 7f * density, cardsTop + 17f * density, paint)
            paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            val durationText = String.format(java.util.Locale.US, "%.2fs", duration / 1000f)
            val tw = paint.measureText(durationText)
            canvas.drawText(durationText, x + w - tw - (handleWidth + 8f * density), cardsTop + cardHeight - 6f * density, paint)
            paint.color = Color.WHITE
            canvas.drawRect(x + w - handleWidth, cardsTop, x + w, cardsTop + cardHeight, paint)
            paint.color = Color.rgb(55, 55, 55)
            canvas.drawRect(x + w - handleWidth / 2f - density, cardsTop + cardHeight * 0.28f,
                x + w - handleWidth / 2f + density, cardsTop + cardHeight * 0.72f, paint)
            elapsed += duration
        }
    }

    private fun drawSelectedFrameHighlight(canvas: Canvas) {
        if (selected !in durations.indices) return
        val elapsed = frameStartsMs.getOrElse(selected) { 0 }
        val duration = durations[selected]
        val x = leftMargin + elapsed / 1000f * pixelsPerSecond
        val w = max(55f * density, duration / 1000f * pixelsPerSecond)
        val rect = RectF(x, cardsTop, x + w, cardsTop + cardHeight)
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(20, 137, 195)
        canvas.drawRect(rect, paint)
        paint.color = Color.WHITE
        paint.textSize = 12f * density
        paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        canvas.drawText("${projectLabel}_${selected + 1}", x + 7f * density, cardsTop + 17f * density, paint)
        paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        val durationText = String.format(java.util.Locale.US, "%.2fs", duration / 1000f)
        val textWidth = paint.measureText(durationText)
        canvas.drawText(durationText, x + w - textWidth - (handleWidth + 8f * density),
            cardsTop + cardHeight - 6f * density, paint)
        paint.color = Color.WHITE
        canvas.drawRect(x + w - handleWidth, cardsTop, x + w, cardsTop + cardHeight, paint)
        paint.color = Color.rgb(55, 55, 55)
        canvas.drawRect(x + w - handleWidth / 2f - density, cardsTop + cardHeight * 0.28f,
            x + w - handleWidth / 2f + density, cardsTop + cardHeight * 0.72f, paint)
    }

    private fun drawWaveform(canvas: Canvas) {
        val lane = RectF(leftMargin, audioTop,
            max(width - leftMargin, leftMargin + audioDurationMs / 1000f * pixelsPerSecond),
            audioTop + audioHeight)
        paint.color = Color.rgb(43, 83, 47)
        canvas.drawRect(lane, paint)

        if (waveform.isNotEmpty() && audioDurationMs > 0) {
            paint.color = Color.rgb(139, 185, 151)
            val center = audioTop + audioHeight / 2f
            val step = lane.width() / waveform.size
            waveform.forEachIndexed { index, peak ->
                val barHeight = max(1f * density, peak * (audioHeight - 5f * density))
                val x = leftMargin + index * step
                canvas.drawRect(x, center - barHeight / 2f,
                    x + max(1f, step * 0.68f), center + barHeight / 2f, paint)
            }
        }
    }

    private fun drawWaveformStatus(canvas: Canvas) {
        val scroll = parent as? HorizontalScrollView
        val viewportLeft = (scroll?.scrollX ?: 0).toFloat()
        val viewportWidth = (scroll?.width ?: width).toFloat().coerceAtLeast(1f)
        val viewportCenter = viewportLeft + viewportWidth / 2f
        val viewportRight = viewportLeft + viewportWidth

        if (audioLoading) {
            paint.textSize = 11f * density
            paint.color = Color.rgb(180, 193, 183)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("Cargando audio y analizando forma de onda…", viewportCenter,
                audioTop + audioHeight / 2f - 5f * density, paint)
            val barLeft = viewportLeft + viewportWidth * 0.15f
            val barRight = min(viewportRight - 8f * density, viewportLeft + viewportWidth * 0.85f)
            paint.color = Color.rgb(115, 135, 150)
            canvas.drawRoundRect(RectF(barLeft, audioTop + audioHeight / 2f + 5f * density,
                barRight, audioTop + audioHeight / 2f + 9f * density), 2f * density, 2f * density, paint)
            paint.color = Color.rgb(40, 170, 210)
            val progressWidth = ((SystemClock.uptimeMillis() / 8L) % 100L) / 100f * (barRight - barLeft)
            canvas.drawRoundRect(RectF(barLeft, audioTop + audioHeight / 2f + 5f * density,
                barLeft + progressWidth, audioTop + audioHeight / 2f + 9f * density), 2f * density, 2f * density, paint)
            paint.textAlign = Paint.Align.LEFT
            postInvalidateDelayed(80)
        } else if (audioDurationMs > 0 && waveform.isEmpty()) {
            paint.textSize = 11f * density
            paint.color = Color.rgb(180, 193, 183)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("Generando forma de onda…", viewportCenter,
                audioTop + audioHeight / 2f + 4f * density, paint)
            paint.textAlign = Paint.Align.LEFT
        } else if (audioDurationMs <= 0) {
            if (audioPlaceholderBitmap == null) {
                val audioId = resources.getIdentifier("ic_load_audio", "drawable", context.packageName)
                if (audioId != 0) audioPlaceholderBitmap = BitmapFactory.decodeResource(resources, audioId)
            }
            audioPlaceholderBitmap?.let { bitmap ->
                val targetW = 104f * density
                val targetH = targetW * bitmap.height / bitmap.width
                val dst = RectF(viewportCenter - targetW / 2f,
                    audioTop + audioHeight / 2f - targetH / 2f,
                    viewportCenter + targetW / 2f,
                    audioTop + audioHeight / 2f + targetH / 2f)
                canvas.drawBitmap(bitmap, null, dst, paint)
            }
        }
    }

    private fun drawPlayhead(canvas: Canvas) {
        val x = leftMargin + playheadMs / 1000f * pixelsPerSecond
        paint.color = Color.rgb(255, 92, 75)
        paint.strokeWidth = 2f * density
        canvas.drawLine(x, 0f, x, audioTop + audioHeight + 5f * density, paint)
        paint.color = Color.rgb(255, 92, 75)
        val triangle = Path().apply {
            moveTo(x - 5f * density, 0f)
            lineTo(x + 5f * density, 0f)
            lineTo(x, 7f * density)
            close()
        }
        canvas.drawPath(triangle, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            audioVelocityTracker?.recycle()
            audioVelocityTracker = android.view.VelocityTracker.obtain()
        }
        audioVelocityTracker?.addMovement(event)
        scaleDetector.onTouchEvent(event)
        if (event.pointerCount > 1 || scaleDetector.isInProgress) {
            gestureMode = GestureMode.NONE
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                activeIndex = hitFrame(event.x, event.y)
                if (splitMode && activeIndex >= 0) {
                    val rect = frameRect(activeIndex)
                    val offsetMs = ((event.x - rect.left) / pixelsPerSecond * 1000f).toInt()
                    val duration = durations[activeIndex]
                    if (offsetMs >= 100 && offsetMs <= duration - 100) {
                        onSplitFrame?.invoke(activeIndex, offsetMs)
                    } else {
                        context.showCenteredToast("El corte debe dejar al menos 0,1 segundos en cada parte", Toast.LENGTH_SHORT)
                    }
                    gestureMode = GestureMode.NONE
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                val playheadX = leftMargin + playheadMs / 1000f * pixelsPerSecond
                val nearPlayhead = kotlin.math.abs(event.x - playheadX) <= 18f * density

                // The audio lane and playhead handle always scrub the complete audio duration,
                // including sections where no storyboard card exists.
                if (audioDurationMs <= 0 && event.y in audioTop..(audioTop + audioHeight)) {
                    onRequestAudio?.invoke()
                    gestureMode = GestureMode.NONE
                    return true
                }
                if (event.y in audioTop..(audioTop + audioHeight)) {
                    // A tap on the audio lane seeks; a horizontal drag pans the timeline.
                    // This prevents dragging the audio strip from pulling the playhead.
                    gestureMode = GestureMode.AUDIO_PENDING
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else if (nearPlayhead || event.y <= rulerHeight) {
                    gestureMode = GestureMode.SCRUB
                    onScrubStarted?.invoke()
                    seekFromTimelineX(event.x)
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else if (activeIndex >= 0) {
                    val rect = frameRect(activeIndex)
                    if (event.x >= rect.right - handleWidth * 1.4f) {
                        gestureMode = GestureMode.RESIZE
                        originalDuration = durations[activeIndex]
                        originalNextDuration = durations.getOrElse(activeIndex + 1) { 0 }
                        lastDuration = originalDuration
                        lastNextDuration = originalNextDuration
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (event.x <= rect.left + 16f * density) {
                        gestureMode = GestureMode.MOVE
                        dragTarget = activeIndex
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else {
                        gestureMode = GestureMode.NONE
                        onSelectFrame?.invoke(activeIndex)
                    }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (gestureMode) {
                    GestureMode.SCRUB -> seekFromTimelineX(event.x)
                    GestureMode.AUDIO_PENDING -> {
                        val deltaFromDown = event.x - downX
                        if (kotlin.math.abs(deltaFromDown) >= 2f * density) {
                            gestureMode = GestureMode.PAN_AUDIO
                            val scroll = parent as? HorizontalScrollView
                            scroll?.scrollBy((lastTouchX - event.x).toInt(), 0)
                        }
                        lastTouchX = event.x
                    }
                    GestureMode.PAN_AUDIO -> {
                        val scroll = parent as? HorizontalScrollView
                        scroll?.scrollBy((lastTouchX - event.x).toInt(), 0)
                        lastTouchX = event.x
                    }
                    GestureMode.RESIZE -> {
                        val deltaMs = ((event.x - downX) / pixelsPerSecond * 1000f).toInt()
                        val minDuration = 100
                        val newDuration = (originalDuration + deltaMs).coerceAtLeast(minDuration)
                        if (activeIndex < durations.lastIndex) {
                            // Move only the cut between these two shots: the next shot's end
                            // and every later shot's absolute position remain fixed.
                            val minimumNext = min(MIN_ADJACENT_SHOT_MS, originalNextDuration)
                            val transitionLimit = max(0, originalNextDuration - minimumNext)
                            val boundedDelta = deltaMs.coerceAtLeast(minDuration - originalDuration)
                            val adjustedCurrent = originalDuration + boundedDelta
                            val adjustedNext = if (boundedDelta > transitionLimit) {
                                minimumNext
                            } else {
                                originalNextDuration - boundedDelta
                            }
                            if (adjustedCurrent != lastDuration || adjustedNext != lastNextDuration) {
                                lastDuration = adjustedCurrent
                                lastNextDuration = adjustedNext
                                onBoundaryChanged?.invoke(activeIndex, adjustedCurrent, adjustedNext)
                            }
                        } else if (newDuration != lastDuration) {
                            lastDuration = newDuration
                            onDurationChanged?.invoke(activeIndex, newDuration)
                        }
                    }
                    GestureMode.MOVE -> {
                        val candidate = hitFrame(event.x, cardsTop + cardHeight / 2f)
                        if (candidate >= 0) dragTarget = candidate
                        invalidate()
                    }
                    else -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (gestureMode == GestureMode.SCRUB) seekFromTimelineX(event.x)
                    else if (gestureMode == GestureMode.AUDIO_PENDING) {
                        onScrubStarted?.invoke()
                        seekFromTimelineX(downX)
                    }
                }
                if (gestureMode == GestureMode.SCRUB || gestureMode == GestureMode.AUDIO_PENDING) {
                    onScrubEnded?.invoke(playheadMs)
                }
                if (gestureMode == GestureMode.PAN_AUDIO && event.actionMasked == MotionEvent.ACTION_UP) {
                    audioVelocityTracker?.computeCurrentVelocity(1000)
                    val velocity = audioVelocityTracker?.xVelocity?.toInt() ?: 0
                    if (kotlin.math.abs(velocity) > 120) (parent as? HorizontalScrollView)?.fling(-velocity)
                }
                if (gestureMode == GestureMode.RESIZE) onResizeFinished?.invoke()
                if (gestureMode == GestureMode.MOVE && activeIndex >= 0 && dragTarget >= 0 && dragTarget != activeIndex) {
                    onMoveFrame?.invoke(activeIndex, dragTarget)
                }
                gestureMode = GestureMode.NONE
                audioVelocityTracker?.recycle()
                audioVelocityTracker = null
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return true
    }

    private fun seekFromTimelineX(x: Float) {
        val maximum = max(audioDurationMs, durations.sum())
        val position = ((x - leftMargin) / pixelsPerSecond * 1000f)
            .toInt().coerceIn(0, maximum.coerceAtLeast(0))
        playheadMs = position
        onSeek?.invoke(position)
        invalidate()
    }

    private fun frameRect(index: Int): RectF {
        var elapsed = 0
        for (i in 0 until index) elapsed += durations[i]
        val x = leftMargin + elapsed / 1000f * pixelsPerSecond
        val w = max(55f * density, durations[index] / 1000f * pixelsPerSecond)
        return RectF(x, cardsTop, x + w, cardsTop + cardHeight)
    }

    private fun hitFrame(x: Float, y: Float): Int {
        if (y < cardsTop || y > cardsTop + cardHeight) return -1
        durations.indices.forEach { index ->
            if (frameRect(index).contains(x, y)) return index
        }
        return -1
    }

    private fun formatDuration(ms: Int): String =
        String.format(java.util.Locale.US, "%.2f s", ms / 1000f)
}

private class HueSatValPickerView(
    context: android.content.Context,
    initialHue: Float,
    initialSaturation: Float,
    initialValue: Float,
    private val onColorChanged: (Float, Float, Float) -> Unit
) : View(context) {
    private var hue = initialHue
    private var saturation = initialSaturation
    private var value = initialValue
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val hueBar = RectF()
    private val square = RectF()
    private var hueGradientWidth = -1f
    private var hueGradient: Shader? = null
    private val cachedSquareBounds = RectF()
    private var squareWhiteGradient: Shader? = null
    private var squareBlackGradient: Shader? = null

    fun setColor(color: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 0f
        val barHeight = 24f * density
        hueBar.set(inset, inset, width - inset, inset + barHeight)
        paint.style = Paint.Style.FILL
        if (hueGradient == null || hueGradientWidth != hueBar.width()) {
            hueGradientWidth = hueBar.width()
            hueGradient = LinearGradient(
                0f, 0f, hueGradientWidth, 0f,
                intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED),
                null, Shader.TileMode.CLAMP
            )
        }
        paint.shader = hueGradient
        canvas.drawRect(hueBar, paint)
        paint.shader = null
        val hueX = hueBar.left + (hue / 360f) * hueBar.width()
        paint.color = Color.WHITE
        canvas.drawRect(hueX - 2f * density, hueBar.top - 2f * density,
            hueX + 2f * density, hueBar.bottom + 2f * density, paint)
        paint.color = Color.BLACK
        paint.strokeWidth = 1f * density
        paint.style = Paint.Style.STROKE
        canvas.drawRect(hueBar, paint)
        paint.style = Paint.Style.FILL

        val availableTop = hueBar.bottom + 12f * density
        val availableHeight = (height - availableTop - 2f * density).coerceAtLeast(1f)
        // Match the hue strip and swatch blocks to the same usable width.
        val squareWidth = width.toFloat().coerceAtLeast(1f)
        val squareHeight = min(squareWidth * 2.22f, availableHeight).coerceAtLeast(1f)
        val left = (width - squareWidth) / 2f
        square.set(left, availableTop, left + squareWidth, availableTop + squareHeight)
        paint.color = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
        canvas.drawRect(square, paint)
        if (cachedSquareBounds != square) {
            cachedSquareBounds.set(square)
            squareWhiteGradient = LinearGradient(square.left, square.top, square.right, square.top,
                Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            squareBlackGradient = LinearGradient(square.left, square.top, square.left, square.bottom,
                Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
        }
        paint.shader = squareWhiteGradient
        canvas.drawRect(square, paint)
        paint.shader = squareBlackGradient
        canvas.drawRect(square, paint)
        paint.shader = null
        paint.shader = null

        val sx = square.left + saturation * square.width()
        val sy = square.bottom - value * square.height()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        paint.color = Color.WHITE
        canvas.drawCircle(sx, sy, 7f * density, paint)
        paint.style = Paint.Style.STROKE
        paint.color = Color.rgb(115, 115, 115)
        paint.strokeWidth = 1f * density
        canvas.drawRect(square, paint)
        paint.style = Paint.Style.FILL
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN && event.actionMasked != MotionEvent.ACTION_MOVE) return true
        when {
            hueBar.contains(event.x, event.y) -> {
                hue = (((event.x - hueBar.left) / hueBar.width()) * 360f).coerceIn(0f, 360f)
            }
            square.contains(event.x, event.y) -> {
                saturation = ((event.x - square.left) / square.width()).coerceIn(0f, 1f)
                value = (1f - (event.y - square.top) / square.height()).coerceIn(0f, 1f)
            }
            else -> return true
        }
        invalidate()
        onColorChanged(hue, saturation, value)
        return true
    }
}

private class HorizontalSliderView(
    context: android.content.Context,
    private val shortLabel: String,
    private val minimum: Int,
    private val maximum: Int,
    initialValue: Int,
    private val centerVertically: Boolean = false,
    private val onTrackingChanged: ((Boolean) -> Unit)? = null,
    private val onValueChanged: (Int) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var value = initialValue.coerceIn(minimum, maximum)
    private var showValue = false
    private val labelHeight = 20f * density
    private val thumbRadius = 6f * density

    fun setValue(next: Int) { value = next.coerceIn(minimum, maximum); invalidate() }
    fun currentValue(): Int = value
    private var tracking = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 15f * density
        val right = width - 15f * density
        val centerY = if (centerVertically) height / 2f else 6f * density
        val sliderAlpha = if (isEnabled) 255 else 85
        paint.color = Color.argb(sliderAlpha, 135, 135, 135)
        paint.strokeWidth = 3f * density
        canvas.drawLine(left, centerY, right, centerY, paint)
        val fraction = if (maximum == minimum) 0f else (value - minimum).toFloat() / (maximum - minimum)
        val x = left + fraction * (right - left)
        paint.color = Color.argb(sliderAlpha, 190, 190, 190)
        canvas.drawRoundRect(x - 14f * density, centerY - 4f * density, x + 14f * density,
            centerY + 4f * density, 4f * density, 4f * density, paint)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 9f * density
        paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        if (shortLabel.isNotBlank()) canvas.drawText(shortLabel, x, height - 2f * density, paint)
        if (showValue) {
            paint.textSize = 9f * density
            paint.color = Color.argb(sliderAlpha, 255, 255, 255)
            canvas.drawText(value.toString(), x, (centerY + 20f * density).coerceAtMost(height.toFloat()), paint)
        }
        paint.textAlign = Paint.Align.LEFT
        paint.alpha = 255
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN && !tracking) {
                    tracking = true
                    onTrackingChanged?.invoke(true)
                }
                showValue = true
                val left = 15f * density
                val right = width - 15f * density
                val fraction = ((event.x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val next = (minimum + fraction * (maximum - minimum)).toInt().coerceIn(minimum, maximum)
                if (next != value) {
                    value = next
                    invalidate()
                    onValueChanged(value)
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                showValue = false
                if (tracking) {
                    tracking = false
                    onTrackingChanged?.invoke(false)
                }
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
}

private data class Stroke(
    val points: MutableList<PointF>,
    val widths: MutableList<Float>,
    val color: Int,
    val erase: Boolean = false
)

class DrawingView(context: android.content.Context) : View(context) {
    var onChanged: (() -> Unit)? = null
    var onHistoryAction: (() -> Unit)? = null
    var onUndoGesture: (() -> Unit)? = null
    var onRedoGesture: (() -> Unit)? = null
    var onFullscreenGesture: (() -> Unit)? = null
    var onStrokeCommitted: ((StrokeHistoryPatch) -> Unit)? = null
    var onColorUsed: ((Int) -> Unit)? = null
    var onColorPicked: ((Int) -> Unit)? = null
    var onLassoStateChanged: ((Boolean) -> Unit)? = null
    // Legacy data is retained only as an import decoder; active artwork is frameBitmaps.
    private val frames = mutableMapOf<Int, MutableList<Stroke>>()
    // Only the visible frame remains decoded in RAM. Inactive frames are stored as
    // PNG files in the app cache and decoded on demand when the user visits them.
    private val frameBitmaps = mutableMapOf<Int, Bitmap>()
    private val frameBitmapFiles = mutableMapOf<Int, File>()
    private val frameBitmapDirectory = File(context.filesDir, "storyboard_frame_cache").apply { mkdirs() }

    // Experimental background-pencil surface, stored independently from foreground art.
    private val backgroundFrameBitmaps = mutableMapOf<Int, Bitmap>()
    private val backgroundFrameBitmapFiles = mutableMapOf<Int, File>()
    private val backgroundFrameBitmapDirectory = File(context.filesDir, "storyboard_background_cache").apply { mkdirs() }
    private val thirdFrameBitmaps = mutableMapOf<Int, Bitmap>()
    private val thirdFrameBitmapFiles = mutableMapOf<Int, File>()
    private val thirdFrameBitmapDirectory = File(context.filesDir, "storyboard_third_layer_cache").apply { mkdirs() }

    // Imported reference image: a dedicated, non-destructive layer beneath both drawing layers.
    private val referenceFrameBitmaps = mutableMapOf<Int, Bitmap>()
    private val referenceFrameBitmapFiles = mutableMapOf<Int, File>()
    private val referenceFrameBitmapDirectory = File(context.filesDir, "storyboard_reference_cache").apply { mkdirs() }
    private val referenceCollageBaseBitmaps = mutableMapOf<Int, Bitmap>()
    private val referenceCollageBaseFiles = mutableMapOf<Int, File>()
    private val referenceCollageBaseDirectory = File(context.filesDir, "storyboard_reference_collage_cache").apply { mkdirs() }
    private val referenceImageVisibleByFrame = mutableMapOf<Int, Boolean>()
    private val referenceImageOpacityByFrame = mutableMapOf<Int, Int>()
    private val referenceImageTransformXByFrame = mutableMapOf<Int, Float>()
    private val referenceImageTransformYByFrame = mutableMapOf<Int, Float>()
    private val referenceImageTransformScaleByFrame = mutableMapOf<Int, Float>()
    private val referenceImageTransformRotationByFrame = mutableMapOf<Int, Float>()
    private val foregroundVisibleByFrame = mutableMapOf<Int, Boolean>()
    private val backgroundVisibleByFrame = mutableMapOf<Int, Boolean>()
    private val thirdVisibleByFrame = mutableMapOf<Int, Boolean>()

    private data class PlaybackPreviewSource(
        val foregroundScaled: Bitmap?,
        val foregroundFile: File?,
        val backgroundScaled: Bitmap?,
        val backgroundFile: File?,
        val thirdScaled: Bitmap?,
        val thirdFile: File?,
        val referenceScaled: Bitmap?,
        val referenceFile: File?,
        val referenceBaseScaled: Bitmap?,
        val referenceBaseFile: File?,
        val referenceVisible: Boolean,
        val referenceOpacity: Int,
        val referenceTransformX: Float,
        val referenceTransformY: Float,
        val referenceTransformScale: Float,
        val referenceTransformRotation: Float,
        val foregroundVisible: Boolean,
        val backgroundVisible: Boolean,
        val thirdVisible: Boolean,
        val paperColor: Int,
        val note: String?,
        val noteColor: Int
    )

    private val previewHandler = Handler(Looper.getMainLooper())
    private val previewExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "StoryboardPreview").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val playbackPreviews = LinkedHashMap<Int, Bitmap>(6, 0.75f, true)
    private val previewJobs = mutableSetOf<Int>()
    private val editablePrefetchJobs = mutableSetOf<Int>()
    private var editablePrefetchGeneration = 0
    private var previewGeneration = 0
    private var playbackPreviewActive = false
    private var playbackPreviewFrame = -1
    private var playbackPreviewBitmap: Bitmap? = null
    private val playbackPreviewWidth = 960
    private val playbackPreviewHeight = 540

    init {
        // These directories are disposable working caches. Project data is stored
        // in the .sbd archive; clear stale cache files left by a previous process.
        frameBitmapDirectory.listFiles()?.forEach { it.delete() }
        backgroundFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        thirdFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        referenceFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        referenceCollageBaseDirectory.listFiles()?.forEach { it.delete() }
        setBackgroundColor(Color.TRANSPARENT)
    }

    private fun scaledPlaybackLayer(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null || bitmap.isRecycled) return null
        return Bitmap.createScaledBitmap(bitmap, playbackPreviewWidth, playbackPreviewHeight, true)
    }

    private fun buildPlaybackPreviewSource(index: Int): PlaybackPreviewSource {
        if (frames[index]?.isNotEmpty() == true || importedImages[index] != null) bakeLegacyFrame(index)
        val foregroundMemory = frameBitmaps[index]?.takeIf { !it.isRecycled }
        val backgroundMemory = backgroundFrameBitmaps[index]?.takeIf { !it.isRecycled }
        val referenceMemory = referenceFrameBitmaps[index]?.takeIf { !it.isRecycled }
        return PlaybackPreviewSource(
            foregroundScaled = scaledPlaybackLayer(foregroundMemory),
            foregroundFile = if (foregroundMemory == null) frameBitmapFiles[index] else null,
            backgroundScaled = scaledPlaybackLayer(backgroundMemory),
            backgroundFile = if (backgroundMemory == null) backgroundFrameBitmapFiles[index] else null,
            thirdScaled = scaledPlaybackLayer(thirdFrameBitmaps[index]?.takeIf { !it.isRecycled }),
            thirdFile = if (thirdFrameBitmaps[index] == null) thirdFrameBitmapFiles[index] else null,
            referenceScaled = scaledPlaybackLayer(referenceMemory),
            referenceFile = if (referenceMemory == null) referenceFrameBitmapFiles[index] else null,
            referenceBaseScaled = scaledPlaybackLayer(referenceCollageBaseBitmaps[index]?.takeIf { !it.isRecycled }),
            referenceBaseFile = if (referenceCollageBaseBitmaps[index] == null) referenceCollageBaseFiles[index] else null,
            referenceVisible = referenceImageVisibleByFrame[index] ?: true,
            referenceOpacity = referenceImageOpacityByFrame[index] ?: 100,
            referenceTransformX = referenceImageTransformXByFrame[index] ?: 0f,
            referenceTransformY = referenceImageTransformYByFrame[index] ?: 0f,
            referenceTransformScale = referenceImageTransformScaleByFrame[index] ?: 1f,
            referenceTransformRotation = referenceImageTransformRotationByFrame[index] ?: 0f,
            foregroundVisible = foregroundVisibleByFrame[index] ?: true,
            backgroundVisible = backgroundVisibleByFrame[index] ?: true,
            thirdVisible = thirdVisibleByFrame[index] ?: true,
            paperColor = canvasPaperColor(index),
            note = notes[index]?.firstOrNull(),
            noteColor = noteColors[index] ?: Color.RED
        )
    }

    private fun decodePlaybackLayer(file: File?): Bitmap? {
        if (file == null || !file.isFile || file.length() <= 0L) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = 2
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private fun renderPlaybackPreview(source: PlaybackPreviewSource): Bitmap {
        val result = Bitmap.createBitmap(playbackPreviewWidth, playbackPreviewHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(source.paperColor)
        var decodedReference: Bitmap? = null
        var decodedReferenceBase: Bitmap? = null
        var decodedBackground: Bitmap? = null
        var decodedThird: Bitmap? = null
        var decodedForeground: Bitmap? = null
        try {
            val reference = source.referenceScaled ?: decodePlaybackLayer(source.referenceFile).also {
                decodedReference = it
            }
            val referenceBase = source.referenceBaseScaled ?: decodePlaybackLayer(source.referenceBaseFile).also {
                decodedReferenceBase = it
            }
            val background = source.backgroundScaled ?: decodePlaybackLayer(source.backgroundFile).also { decodedBackground = it }
            val third = source.thirdScaled ?: decodePlaybackLayer(source.thirdFile).also { decodedThird = it }
            val foreground = source.foregroundScaled ?: decodePlaybackLayer(source.foregroundFile).also {
                decodedForeground = it
            }
            val destination = Rect(0, 0, playbackPreviewWidth, playbackPreviewHeight)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (source.referenceVisible && source.referenceOpacity > 0) {
                paint.alpha = (source.referenceOpacity.coerceIn(0, 100) * 255 / 100)
                referenceBase?.let { canvas.drawBitmap(it, null, destination, paint) }
                reference?.let {
                    canvas.save()
                    canvas.translate(playbackPreviewWidth / 2f + source.referenceTransformX * 0.5f,
                        playbackPreviewHeight / 2f + source.referenceTransformY * 0.5f)
                    canvas.rotate(source.referenceTransformRotation)
                    canvas.scale(source.referenceTransformScale, source.referenceTransformScale)
                    canvas.translate(-playbackPreviewWidth / 2f, -playbackPreviewHeight / 2f)
                    canvas.drawBitmap(it, null, destination, paint)
                    canvas.restore()
                }
                paint.alpha = 255
            }
            if (source.thirdVisible) third?.let { canvas.drawBitmap(it, null, destination, paint) }
            if (source.backgroundVisible) background?.let { canvas.drawBitmap(it, null, destination, paint) }
            if (source.foregroundVisible) foreground?.let { canvas.drawBitmap(it, null, destination, paint) }
            source.note?.takeIf { it.isNotBlank() }?.let { note ->
                paint.color = source.noteColor
                paint.textSize = 17f
                paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                canvas.drawText(note, 12f, playbackPreviewHeight - 12f, paint)
            }
        } catch (error: Exception) {
            result.recycle()
            throw error
        } finally {
            source.foregroundScaled?.takeIf { !it.isRecycled }?.recycle()
            source.backgroundScaled?.takeIf { !it.isRecycled }?.recycle()
            source.referenceScaled?.takeIf { !it.isRecycled }?.recycle()
            source.referenceBaseScaled?.takeIf { !it.isRecycled }?.recycle()
            decodedReference?.takeIf { !it.isRecycled }?.recycle()
            decodedReferenceBase?.takeIf { !it.isRecycled }?.recycle()
            decodedBackground?.takeIf { !it.isRecycled }?.recycle()
            decodedForeground?.takeIf { !it.isRecycled }?.recycle()
        }
        return result
    }

    private fun cachePlaybackPreview(index: Int, bitmap: Bitmap) {
        playbackPreviews.remove(index)?.let { if (!it.isRecycled) it.recycle() }
        playbackPreviews[index] = bitmap
        while (playbackPreviews.size > 6) {
            val iterator = playbackPreviews.entries.iterator()
            if (!iterator.hasNext()) break
            val entry = iterator.next()
            iterator.remove()
            if (!entry.value.isRecycled) entry.value.recycle()
        }
    }

    private fun requestPlaybackPreview(index: Int) {
        if (playbackPreviews.containsKey(index) || !previewJobs.add(index)) return
        val source = try {
            buildPlaybackPreviewSource(index)
        } catch (_: Exception) {
            previewJobs.remove(index)
            return
        }
        val generation = previewGeneration
        previewExecutor.execute {
            val preview = try { renderPlaybackPreview(source) } catch (_: Exception) { null }
            previewHandler.post {
                previewJobs.remove(index)
                if (preview == null) return@post
                if (generation != previewGeneration || !isAttachedToWindow) {
                    if (!preview.isRecycled) preview.recycle()
                    return@post
                }
                cachePlaybackPreview(index, preview)
                if (playbackPreviewActive && playbackPreviewFrame == index) {
                    playbackPreviewBitmap = playbackPreviews[index]
                    invalidate()
                }
            }
        }
    }

    fun startPlaybackPreview(index: Int, prefetchIndices: List<Int>) {
        playbackPreviewActive = true
        setPlaybackPreviewFrame(index, prefetchIndices)
    }

    fun setPlaybackPreviewFrame(index: Int, prefetchIndices: List<Int>) {
        playbackPreviewActive = true
        playbackPreviewFrame = index
        playbackPreviews[index]?.let { playbackPreviewBitmap = it }
            ?: requestPlaybackPreview(index)
        prefetchIndices.forEach { requestPlaybackPreview(it) }
        invalidate()
    }

    fun stopPlaybackPreview(index: Int) {
        if (!playbackPreviewActive) return
        playbackPreviewActive = false
        playbackPreviewFrame = -1
        playbackPreviewBitmap = null
        // Pending decodes may race with the selected frame being loaded into the
        // editable cache. Ignore those results so an incomplete image is never cached.
        previewGeneration++
        previewJobs.clear()
        setFrame(index)
        invalidate()
    }

    fun invalidatePlaybackPreview(index: Int) {
        playbackPreviews.remove(index)?.let { if (!it.isRecycled) it.recycle() }
        if (playbackPreviewFrame == index) playbackPreviewBitmap = null
        previewGeneration++
        previewJobs.clear()
        invalidate()
    }

    fun clearPlaybackPreviews() {
        playbackPreviewActive = false
        playbackPreviewFrame = -1
        playbackPreviewBitmap = null
        previewGeneration++
        previewJobs.clear()
        playbackPreviews.values.forEach { if (!it.isRecycled) it.recycle() }
        playbackPreviews.clear()
        invalidate()
    }

    fun shutdownPlaybackPreviews() {
        editablePrefetchGeneration++
        editablePrefetchJobs.clear()
        clearPlaybackPreviews()
        previewExecutor.shutdownNow()
    }

    private fun frameFile(index: Int): File {
        val existing = frameBitmapFiles[index]
        if (existing != null) return existing
        val created = File(frameBitmapDirectory, "frame_${java.util.UUID.randomUUID()}.png")
        frameBitmapFiles[index] = created
        return created
    }

    private fun spillFrameBitmap(index: Int) {
        val bitmap = frameBitmaps[index] ?: return
        if (bitmap.isRecycled) {
            frameBitmaps.remove(index)
            return
        }
        val target = frameFile(index)
        val temp = File(target.parentFile, target.name + ".tmp")
        val saved = try {
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw java.io.IOException("No se pudo comprimir el plano ${index + 1}")
                }
                out.flush()
            }
            if (target.exists()) target.delete()
            temp.renameTo(target) || temp.copyTo(target, overwrite = true).let { temp.delete(); true }
        } catch (_: Exception) {
            temp.delete()
            false
        }
        if (saved) {
            frameBitmaps.remove(index)
            bitmap.recycle()
        } else {
            throw IllegalStateException("No se pudo liberar la memoria del plano ${index + 1}. Se conservó el dibujo para evitar pérdida de datos.")
        }
    }

    private fun spillInactiveFrameBitmaps(keepIndex: Int) {
        while (frameBitmaps.size > 4) {
            val oldest = frameBitmaps.keys.firstOrNull { it != keepIndex } ?: break
            spillFrameBitmap(oldest)
        }
    }

    private fun bitmapFor(index: Int = frame): Bitmap {
        frameBitmaps[index]?.let {
            if (!it.isRecycled) {
                frameBitmaps.remove(index)
                frameBitmaps[index] = it
                return it
            }
            frameBitmaps.remove(index)
        }
        val file = frameBitmapFiles[index]
        val loaded = if (file != null && file.isFile && file.length() > 0L) {
            try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null }
        } else null
        if (loaded != null) {
            frameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
        }
        val bitmap = if (loaded != null) {
            // BitmapFactory.decodeFile() returns an immutable bitmap by default.
            // Every frame bitmap is an editable surface and MUST be mutable before
            // it is wrapped by Canvas(target) for drawing, erasing, lasso and imports.
            if (loaded.width == 1920 && loaded.height == 1080 &&
                loaded.config == Bitmap.Config.ARGB_8888 && loaded.isMutable) {
                loaded
            } else {
                val normalized = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
                Canvas(normalized).drawBitmap(
                    loaded, null, Rect(0, 0, 1920, 1080),
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                )
                if (!loaded.isRecycled) loaded.recycle()
                normalized
            }
        } else {
            if (file != null && file.exists() && file.length() > 0L) {
                throw IllegalStateException("No se pudo recuperar el contenido del plano ${index + 1}")
            }
            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        }
        frameBitmaps[index] = bitmap
        spillInactiveFrameBitmaps(index)
        return bitmap
    }

    private fun prefetchEditableFrame(index: Int) {
        if (index < 0 || index == frame || frameBitmaps[index]?.isRecycled == false) return
        if (editablePrefetchJobs.isNotEmpty()) return
        val file = frameBitmapFiles[index]?.takeIf { it.isFile && it.length() > 0L } ?: return
        if (!editablePrefetchJobs.add(index)) return
        val generation = editablePrefetchGeneration
        previewExecutor.execute {
            val decoded = try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null }
            val prepared = try {
                if (decoded == null) null
                else if (decoded.width == 1920 && decoded.height == 1080 &&
                    decoded.config == Bitmap.Config.ARGB_8888 && decoded.isMutable) decoded
                else Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                    Canvas(target).drawBitmap(
                        decoded, null, Rect(0, 0, 1920, 1080),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    )
                    if (!decoded.isRecycled) decoded.recycle()
                }
            } catch (_: Exception) {
                decoded?.let { if (!it.isRecycled) it.recycle() }
                null
            }
            previewHandler.post {
                editablePrefetchJobs.remove(index)
                if (prepared != null) {
                    if (generation != editablePrefetchGeneration || !isAttachedToWindow ||
                        index != frame + 1 || frameBitmaps[index]?.isRecycled == false) {
                        if (!prepared.isRecycled) prepared.recycle()
                    } else {
                        frameBitmapFiles.remove(index)?.let { if (it.isFile) it.delete() }
                        frameBitmaps[index] = prepared
                        spillInactiveFrameBitmaps(frame)
                    }
                }
                if (generation == editablePrefetchGeneration && isAttachedToWindow && index != frame + 1) {
                    prefetchEditableFrame(frame + 1)
                }
            }
        }
    }

    private fun deleteStoredFrame(index: Int) {
        frameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
        frameBitmaps.remove(index)?.let { if (!it.isRecycled) it.recycle() }
    }

    private fun shiftStoredFrameFiles(mapIndex: (Int) -> Int?) {
        val moved = mutableMapOf<Int, File>()
        frameBitmapFiles.forEach { (old, file) -> mapIndex(old)?.let { moved[it] = file } ?: file.delete() }
        frameBitmapFiles.clear()
        frameBitmapFiles.putAll(moved)
    }
    private fun backgroundFrameFile(index: Int): File {
        backgroundFrameBitmapFiles[index]?.let { return it }
        return File(backgroundFrameBitmapDirectory, "background_" + index + "_" + java.util.UUID.randomUUID() + ".png")
            .also { backgroundFrameBitmapFiles[index] = it }
    }

    private fun spillBackgroundFrameBitmap(index: Int) {
        val bitmap = backgroundFrameBitmaps[index] ?: return
        if (bitmap.isRecycled) {
            backgroundFrameBitmaps.remove(index)
            return
        }
        val target = backgroundFrameFile(index)
        val temp = File(target.parentFile, target.name + ".tmp")
        val saved = try {
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw java.io.IOException("No se pudo comprimir el fondo del plano " + (index + 1))
                }
                out.flush()
            }
            if (target.exists()) target.delete()
            temp.renameTo(target) || temp.copyTo(target, overwrite = true).let { temp.delete(); true }
        } catch (_: Exception) {
            temp.delete()
            false
        }
        if (saved) {
            backgroundFrameBitmaps.remove(index)
            bitmap.recycle()
        } else {
            throw IllegalStateException("No se pudo liberar la memoria del fondo del plano " + (index + 1))
        }
    }

    private fun spillInactiveBackgroundFrameBitmaps(keepIndex: Int) {
        while (backgroundFrameBitmaps.size > 3) {
            val oldest = backgroundFrameBitmaps.keys.firstOrNull { it != keepIndex } ?: break
            spillBackgroundFrameBitmap(oldest)
        }
    }

    private fun backgroundBitmapFor(index: Int = frame, createIfMissing: Boolean = true): Bitmap? {
        backgroundFrameBitmaps[index]?.let {
            if (!it.isRecycled) {
                backgroundFrameBitmaps.remove(index)
                backgroundFrameBitmaps[index] = it
                return it
            }
            backgroundFrameBitmaps.remove(index)
        }
        val file = backgroundFrameBitmapFiles[index]
        val loaded = if (file != null && file.isFile && file.length() > 0L) {
            try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null }
        } else null
        val bitmap = if (loaded != null) {
            val normalized = if (loaded.width == 1920 && loaded.height == 1080 &&
                loaded.config == Bitmap.Config.ARGB_8888 && loaded.isMutable) {
                loaded
            } else {
                Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                    Canvas(target).drawBitmap(
                        loaded, null, Rect(0, 0, 1920, 1080),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    )
                    if (!loaded.isRecycled) loaded.recycle()
                }
            }
            backgroundFrameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
            normalized
        } else {
            if (file != null && file.exists() && file.length() > 0L) {
                throw IllegalStateException("No se pudo recuperar el fondo del plano " + (index + 1))
            }
            if (!createIfMissing) return null
            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        }
        backgroundFrameBitmaps[index] = bitmap
        spillInactiveBackgroundFrameBitmaps(index)
        return bitmap
    }

    private fun deleteStoredBackgroundFrame(index: Int) {
        backgroundFrameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
        backgroundFrameBitmaps.remove(index)?.let { if (!it.isRecycled) it.recycle() }
    }

    private fun shiftStoredBackgroundFrameFiles(mapIndex: (Int) -> Int?) {
        val moved = mutableMapOf<Int, File>()
        backgroundFrameBitmapFiles.forEach { (old, file) ->
            mapIndex(old)?.let { moved[it] = file } ?: file.delete()
        }
        backgroundFrameBitmapFiles.clear()
        backgroundFrameBitmapFiles.putAll(moved)
    }

    private fun thirdFrameFile(index: Int): File {
        thirdFrameBitmapFiles[index]?.let { return it }
        return File(thirdFrameBitmapDirectory, "third_" + index + "_" + java.util.UUID.randomUUID() + ".png")
            .also { thirdFrameBitmapFiles[index] = it }
    }

    private fun spillThirdFrameBitmap(index: Int) {
        val bitmap = thirdFrameBitmaps[index] ?: return
        if (bitmap.isRecycled) {
            thirdFrameBitmaps.remove(index)
            return
        }
        val target = thirdFrameFile(index)
        val temp = File(target.parentFile, target.name + ".tmp")
        val saved = try {
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw java.io.IOException("No se pudo comprimir el tercera capa del plano " + (index + 1))
                }
                out.flush()
            }
            if (target.exists()) target.delete()
            temp.renameTo(target) || temp.copyTo(target, overwrite = true).let { temp.delete(); true }
        } catch (_: Exception) {
            temp.delete()
            false
        }
        if (saved) {
            thirdFrameBitmaps.remove(index)
            bitmap.recycle()
        } else {
            throw IllegalStateException("No se pudo liberar la memoria del tercera capa del plano " + (index + 1))
        }
    }

    private fun spillInactiveThirdFrameBitmaps(keepIndex: Int) {
        while (thirdFrameBitmaps.size > 3) {
            val oldest = thirdFrameBitmaps.keys.firstOrNull { it != keepIndex } ?: break
            spillThirdFrameBitmap(oldest)
        }
    }

    private fun thirdBitmapFor(index: Int = frame, createIfMissing: Boolean = true): Bitmap? {
        thirdFrameBitmaps[index]?.let {
            if (!it.isRecycled) {
                thirdFrameBitmaps.remove(index)
                thirdFrameBitmaps[index] = it
                return it
            }
            thirdFrameBitmaps.remove(index)
        }
        val file = thirdFrameBitmapFiles[index]
        val loaded = if (file != null && file.isFile && file.length() > 0L) {
            try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null }
        } else null
        val bitmap = if (loaded != null) {
            val normalized = if (loaded.width == 1920 && loaded.height == 1080 &&
                loaded.config == Bitmap.Config.ARGB_8888 && loaded.isMutable) {
                loaded
            } else {
                Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                    Canvas(target).drawBitmap(
                        loaded, null, Rect(0, 0, 1920, 1080),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    )
                    if (!loaded.isRecycled) loaded.recycle()
                }
            }
            thirdFrameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
            normalized
        } else {
            if (file != null && file.exists() && file.length() > 0L) {
                throw IllegalStateException("No se pudo recuperar el tercera capa del plano " + (index + 1))
            }
            if (!createIfMissing) return null
            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        }
        thirdFrameBitmaps[index] = bitmap
        spillInactiveThirdFrameBitmaps(index)
        return bitmap
    }

    private fun deleteStoredThirdFrame(index: Int) {
        thirdFrameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
        thirdFrameBitmaps.remove(index)?.let { if (!it.isRecycled) it.recycle() }
    }

    private fun shiftStoredThirdFrameFiles(mapIndex: (Int) -> Int?) {
        val moved = mutableMapOf<Int, File>()
        thirdFrameBitmapFiles.forEach { (old, file) ->
            mapIndex(old)?.let { moved[it] = file } ?: file.delete()
        }
        thirdFrameBitmapFiles.clear()
        thirdFrameBitmapFiles.putAll(moved)
    }

    private fun referenceImageFile(index: Int): File {
        referenceFrameBitmapFiles[index]?.let { return it }
        return File(referenceFrameBitmapDirectory, "reference_" + index + "_" + java.util.UUID.randomUUID() + ".png")
            .also { referenceFrameBitmapFiles[index] = it }
    }
    private fun collageBaseFile(index: Int): File {
        referenceCollageBaseFiles[index]?.let { return it }
        return File(referenceCollageBaseDirectory, "collage_" + index + "_" + java.util.UUID.randomUUID() + ".png")
            .also { referenceCollageBaseFiles[index] = it }
    }
    private fun spillCollageBase(index: Int) {
        val bitmap = referenceCollageBaseBitmaps[index] ?: return
        if (bitmap.isRecycled) { referenceCollageBaseBitmaps.remove(index); return }
        val target = collageBaseFile(index)
        val temp = File(target.parentFile, target.name + ".tmp")
        val saved = try {
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("No se pudo guardar el collage")
                out.flush()
            }
            if (target.exists()) target.delete()
            temp.renameTo(target) || temp.copyTo(target, overwrite = true).let { temp.delete(); true }
        } catch (_: Exception) { temp.delete(); false }
        if (saved) { referenceCollageBaseBitmaps.remove(index); bitmap.recycle() }
        else throw IllegalStateException("No se pudo guardar el collage del plano " + (index + 1))
    }
    private fun spillInactiveCollageBases(keepIndex: Int) {
        while (referenceCollageBaseBitmaps.size > 3) {
            val oldest = referenceCollageBaseBitmaps.keys.firstOrNull { it != keepIndex } ?: break
            spillCollageBase(oldest)
        }
    }

    private fun collageBaseFor(index: Int, create: Boolean = false): Bitmap? {
        referenceCollageBaseBitmaps[index]?.let {
            if (!it.isRecycled) {
                referenceCollageBaseBitmaps.remove(index)
                referenceCollageBaseBitmaps[index] = it
                return it
            }
            referenceCollageBaseBitmaps.remove(index)
        }
        val file = referenceCollageBaseFiles[index]
        val loaded = if (file != null && file.isFile) try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null } else null
        if (loaded != null) {
            referenceCollageBaseFiles.remove(index)?.let { if (it.exists()) it.delete() }
            val normalized = if (loaded.width == 1920 && loaded.height == 1080 && loaded.config == Bitmap.Config.ARGB_8888 && loaded.isMutable) loaded
            else Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                Canvas(target).drawBitmap(loaded, null, Rect(0, 0, 1920, 1080), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                if (!loaded.isRecycled) loaded.recycle()
            }
            referenceCollageBaseBitmaps[index] = normalized
            spillInactiveCollageBases(index)
            return normalized
        }
        return if (create) Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also {
            referenceCollageBaseBitmaps[index] = it
            spillInactiveCollageBases(index)
        } else null
    }
    private fun deleteCollageBase(index: Int) {
        referenceCollageBaseFiles.remove(index)?.let { if (it.exists()) it.delete() }
        referenceCollageBaseBitmaps.remove(index)?.let { if (!it.isRecycled) it.recycle() }
    }
    private fun shiftStoredCollageBaseFiles(mapIndex: (Int) -> Int?) {
        val moved = mutableMapOf<Int, File>()
        referenceCollageBaseFiles.forEach { (old, file) ->
            mapIndex(old)?.let { moved[it] = file } ?: file.delete()
        }
        referenceCollageBaseFiles.clear(); referenceCollageBaseFiles.putAll(moved)
    }
    private fun commitPendingReferenceImage(index: Int = frame) {
        val pending = referenceImageFor(index, false) ?: return
        val base = collageBaseFor(index, true)!!
        val c = Canvas(base)
        c.save()
        c.translate(960f + (referenceImageTransformXByFrame[index] ?: 0f), 540f + (referenceImageTransformYByFrame[index] ?: 0f))
        c.rotate(referenceImageTransformRotationByFrame[index] ?: 0f)
        (referenceImageTransformScaleByFrame[index] ?: 1f).coerceIn(0.1f, 8f).let { scale -> c.scale(scale, scale) }
        c.translate(-960f, -540f)
        c.clipRect(0f, 0f, 1920f, 1080f)
        c.drawBitmap(pending, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (referenceImageOpacityByFrame[index] ?: 100).coerceIn(0, 100) * 255 / 100
        })
        c.restore()
        deleteStoredReferenceImage(index)
        referenceImageTransformXByFrame.remove(index); referenceImageTransformYByFrame.remove(index)
        referenceImageTransformScaleByFrame.remove(index); referenceImageTransformRotationByFrame.remove(index)
        referenceImageOpacityByFrame[index] = 100
        if (index != frame) spillCollageBase(index)
    }

    private fun spillReferenceImage(index: Int) {
        val bitmap = referenceFrameBitmaps[index] ?: return
        if (bitmap.isRecycled) {
            referenceFrameBitmaps.remove(index)
            return
        }
        val target = referenceImageFile(index)
        val temp = File(target.parentFile, target.name + ".tmp")
        val saved = try {
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw java.io.IOException("No se pudo comprimir la imagen de referencia del plano " + (index + 1))
                }
                out.flush()
            }
            if (target.exists()) target.delete()
            temp.renameTo(target) || temp.copyTo(target, overwrite = true).let { temp.delete(); true }
        } catch (_: Exception) {
            temp.delete()
            false
        }
        if (saved) {
            referenceFrameBitmaps.remove(index)
            bitmap.recycle()
        } else {
            throw IllegalStateException("No se pudo liberar la memoria de la imagen de referencia del plano " + (index + 1))
        }
    }

    private fun spillInactiveReferenceImages(keepIndex: Int) {
        while (referenceFrameBitmaps.size > 3) {
            val oldest = referenceFrameBitmaps.keys.firstOrNull { it != keepIndex } ?: break
            spillReferenceImage(oldest)
        }
    }

    private fun referenceImageFor(index: Int = frame, createIfMissing: Boolean = false): Bitmap? {
        referenceFrameBitmaps[index]?.let {
            if (!it.isRecycled) {
                referenceFrameBitmaps.remove(index)
                referenceFrameBitmaps[index] = it
                return it
            }
            referenceFrameBitmaps.remove(index)
        }
        val file = referenceFrameBitmapFiles[index]
        val loaded = if (file != null && file.isFile && file.length() > 0L) {
            try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null }
        } else null
        if (loaded == null) {
            if (file != null && file.exists() && file.length() > 0L) {
                throw IllegalStateException("No se pudo recuperar la imagen de referencia del plano " + (index + 1))
            }
            if (!createIfMissing) return null
            return Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also {
                referenceFrameBitmaps[index] = it
                spillInactiveReferenceImages(index)
            }
        }
        referenceFrameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
        val normalized = if (loaded.width == 1920 && loaded.height == 1080 &&
            loaded.config == Bitmap.Config.ARGB_8888) {
            loaded
        } else {
            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                Canvas(target).drawBitmap(
                    loaded, null, Rect(0, 0, 1920, 1080),
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                )
                if (!loaded.isRecycled) loaded.recycle()
            }
        }
        referenceFrameBitmaps[index] = normalized
        spillInactiveReferenceImages(index)
        return normalized
    }

    private fun deleteStoredReferenceImage(index: Int) {
        referenceFrameBitmapFiles.remove(index)?.let { if (it.exists()) it.delete() }
        referenceFrameBitmaps.remove(index)?.let { if (!it.isRecycled) it.recycle() }
    }

    private fun shiftStoredReferenceImageFiles(mapIndex: (Int) -> Int?) {
        val moved = mutableMapOf<Int, File>()
        referenceFrameBitmapFiles.forEach { (old, file) ->
            mapIndex(old)?.let { moved[it] = file } ?: file.delete()
        }
        referenceFrameBitmapFiles.clear()
        referenceFrameBitmapFiles.putAll(moved)
    }

    private fun calculateReferenceImageBounds(bitmap: Bitmap?): RectF? {
        if (bitmap == null || bitmap.isRecycled) return null
        val row = IntArray(bitmap.width)
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (x in 0 until bitmap.width) {
                if (Color.alpha(row[x]) > 8) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX >= minX && maxY >= minY) RectF(minX.toFloat(), minY.toFloat(), (maxX + 1).toFloat(), (maxY + 1).toFloat()) else null
    }

    private fun drawReferenceImageLayer(canvas: Canvas, index: Int, showTransformHandles: Boolean = false) {
        if (!(referenceImageVisibleByFrame[index] ?: true)) return
        val opacity = (referenceImageOpacityByFrame[index] ?: 100).coerceIn(0, 100)
        if (opacity <= 0) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = opacity * 255 / 100 }
        collageBaseFor(index, false)?.let { base ->
            canvas.save(); canvas.clipRect(0f, 0f, 1920f, 1080f)
            canvas.drawBitmap(base, 0f, 0f, paint); canvas.restore()
        }
        val image = referenceImageFor(index, false)
        val imageScale = (referenceImageTransformScaleByFrame[index] ?: 1f).coerceIn(0.1f, 8f)
        if (image != null) {
            canvas.save()
            canvas.clipRect(0f, 0f, 1920f, 1080f)
            canvas.translate(960f + (referenceImageTransformXByFrame[index] ?: 0f), 540f + (referenceImageTransformYByFrame[index] ?: 0f))
            canvas.rotate(referenceImageTransformRotationByFrame[index] ?: 0f)
            canvas.scale(imageScale, imageScale)
            canvas.translate(-960f, -540f)
            canvas.drawBitmap(image, 0f, 0f, paint)
            canvas.restore()
        }
        if (showTransformHandles && index == frame && referenceTransformActive && image != null) {
            canvas.save()
            canvas.clipRect(0f, 0f, 1920f, 1080f)
            canvas.translate(960f + (referenceImageTransformXByFrame[index] ?: 0f), 540f + (referenceImageTransformYByFrame[index] ?: 0f))
            canvas.rotate(referenceImageTransformRotationByFrame[index] ?: 0f)
            canvas.scale(imageScale, imageScale)
            canvas.translate(-960f, -540f)
            val bounds = referenceTransformImageBounds
            if (bounds != null) {
                val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(35, 155, 235)
                    style = Paint.Style.STROKE
                    strokeWidth = 4f
                }
                val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(35, 155, 235)
                    style = Paint.Style.FILL
                }
                canvas.drawRect(bounds, border)
                canvas.drawCircle(bounds.right, bounds.top, 18f, handle)
                canvas.drawCircle(bounds.left, bounds.top, 12f, handle)
                canvas.drawCircle(bounds.right, bounds.bottom, 12f, handle)
                canvas.drawCircle(bounds.left, bounds.bottom, 12f, handle)
            }
            canvas.restore()
        }
    }

        private fun rasterizeStroke(target: Bitmap, stroke: Stroke) {
        if (stroke.points.isEmpty()) return
        val c = Canvas(target)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = stroke.color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            xfermode = if (stroke.erase) PorterDuffXfermode(PorterDuff.Mode.CLEAR) else null
        }
        if (stroke.points.size == 1) {
            paint.style = Paint.Style.FILL
            c.drawCircle(stroke.points[0].x, stroke.points[0].y, stroke.widths.firstOrNull()?.div(2f) ?: 2f, paint)
        } else {
            for (i in 1 until stroke.points.size) {
                paint.strokeWidth = ((stroke.widths.getOrElse(i-1) { 4f }) + (stroke.widths.getOrElse(i) { 4f })) / 2f
                c.drawLine(stroke.points[i-1].x, stroke.points[i-1].y, stroke.points[i].x, stroke.points[i].y, paint)
            }
        }
        paint.xfermode = null
    }
    private fun bakeLegacyFrame(index: Int) {
        val hasLegacy = !frames[index].isNullOrEmpty() || importedImages[index] != null
        if (!hasLegacy) return
        val target = bitmapFor(index)
        importedImages[index]?.let { image ->
            val dst = RectF(0f, 0f, 1920f, 1080f)
            val scale = min(1920f / image.width, 1080f / image.height)
            val w = image.width * scale; val h = image.height * scale
            val left = (1920f - w) / 2f; val top = (1080f - h) / 2f
            Canvas(target).drawBitmap(image, null, RectF(left, top, left+w, top+h), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
        frames[index].orEmpty().forEach { rasterizeStroke(target, it) }
        frames.remove(index)
        importedImages.remove(index)?.let { if (!it.isRecycled) it.recycle() }
    }
    private val notes = mutableMapOf<Int, MutableList<String>>()
    private val noteColors = mutableMapOf<Int, Int>()
    private var frame = 0
    fun currentFrameIndex(): Int = frame
    private var current: Stroke? = null
    private data class BrushSettings(var size: Float, var color: Int, var opacity: Int)
    private val pencilSettings = BrushSettings(4f, Color.BLACK, 255)
    private val eraserSettings = BrushSettings(20f, Color.BLACK, 255)
    private val backgroundPencilSettings = BrushSettings(4f, Color.BLACK, 255)
    private val backgroundEraserSettings = BrushSettings(20f, Color.BLACK, 255)
    private val thirdPencilSettings = BrushSettings(4f, Color.BLACK, 255)
    private val thirdEraserSettings = BrushSettings(20f, Color.BLACK, 255)
    private val importedImages = mutableMapOf<Int, Bitmap>()
    // Reusable wet-ink surface. Samples are rasterized once as they arrive; onDraw
    // only composites this bitmap instead of rebuilding the entire stroke every frame.
    private var inProgressBitmap: Bitmap? = null
    private var inProgressCanvas: Canvas? = null
    // Separate masked preview prevents repeated DST_IN operations from reducing
    // antialiased edge alpha as each S Pen sample arrives.
    private var inProgressMaskedBitmap: Bitmap? = null
    private val inProgressMaskedCopyPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    private val inProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isDither = true
    }
    // Reused by DrawingView.onDraw to avoid per-frame object allocation.
    private val bitmapFilterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boardBounds = RectF(0f, 0f, 1920f, 1080f)
    private val boardPaperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val selectionBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val selectionOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(35, 155, 235)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val selectionHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(35, 155, 235)
        style = Paint.Style.FILL
    }
    private val selectionHandleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val selectionWarpMatrix = Matrix()
    private val selectionOutlinePath = Path()
    private val lassoPath = Path()
    private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(35, 155, 235)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 7f), 0f)
    }
    private val inProgressDisplayPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val inProgressDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val clearDirtyPaint = Paint().apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    }
    private val inProgressErasePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        // The in-progress bitmap is an alpha mask. DST_OUT erases only where the
        // mask contains painted pixels; CLEAR would erase its entire rectangular bounds.
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    }
    private var inProgressBounds: RectF? = null
    private var inProgressLastPoint: PointF? = null
    private var inProgressLastWidth = 0f
    private var inProgressErase = false
    private var inProgressBackground = false
    private var inProgressThirdLayer = false
    private var inProgressSelectionMask: Bitmap? = null
    private val pixelSelectionModes = mutableMapOf<Int, Int>()
    private val pixelSelectionBaseMasks = mutableMapOf<Int, Bitmap>()
    private val pixelSelectionMasks = mutableMapOf<Int, Bitmap>()
    private val selectionMaskPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var inProgressColor = Color.BLACK
    private var inProgressAlpha = 255
    // Pointer indices can change between MotionEvents. Keep the active S Pen by stable pointer ID.
    private var activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
    private val rasterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var pressureSensitivity = true
    private var eraser = false
    private var backgroundPencil = false
    private var backgroundEraser = false
    private var thirdPencil = false
    private var thirdEraser = false
    private var eyedropperActive = false
    private var eyedropperTouchInProgress = false
    private var paperColor = Color.WHITE
    private val framePaperColors = mutableMapOf<Int, Int>()

    // Editable lasso selection: original strokes remain vector-like point/pressure data.
    private var lassoEnabled = false
    private val lassoPoints = mutableListOf<PointF>()
    private val selectedStrokes = mutableListOf<Stroke>()
    private var selectedPixels: Bitmap? = null
    private var selectedBackgroundPixels: Bitmap? = null
    private var selectedThirdPixels: Bitmap? = null
    private var selectionPixelBounds = RectF()
    private var selectionRestorePath: Path? = null
    private var selectionWarpCorners: Array<PointF>? = null
    private var activeSelectionCorner = -1
    private var selectionCenterX = 0f
    private var selectionCenterY = 0f
    private var selectionTranslateX = 0f
    private var selectionTranslateY = 0f
    private var selectionRotation = 0f
    private var selectionScale = 1f
    private var selectionLastX = 0f
    private var selectionLastY = 0f
    private var selectionLastSpan = 0f
    private var selectionLastAngle = 0f
    private var referenceTransformActive = false
    private var referenceTransformIsNewImage = false
    private var referenceTransformStartX = 0f
    private var referenceTransformStartY = 0f
    private var referenceTransformStartScale = 1f
    private var referenceTransformStartRotation = 0f
    private var referenceTransformLastX = 0f
    private var referenceTransformLastY = 0f
    private var referenceTransformLastSpan = 0f
    private var referenceTransformLastAngle = 0f
    private var referenceTransformImageBounds: RectF? = null
    private var selectionOriginals = mutableListOf<Stroke>()
    private var selectionFrameBackup: MutableList<Stroke>? = null
    private val selectionParts = mutableListOf<Pair<Boolean, Stroke>>()

    // Viewport transform: drawings remain stored in their original 1920x1080 coordinates.
    private var viewportScale = 1f
    private var viewportRotation = 0f
    private var viewportPanX = 0f
    private var viewportPanY = 0f
    private var lastFingerX = 0f
    private var lastFingerY = 0f
    private var fingerTapStartX = 0f
    private var fingerTapStartY = 0f
    private var fingerTapStartTime = 0L
    private var previousTapSide = 0
    private var previousTapTime = 0L
    private var twoFingerTapStartTime = 0L
    private var twoFingerTapStartX = 0f
    private var twoFingerTapStartY = 0f
    private var twoFingerTapCandidate = false
    private var previousTwoFingerTapTime = 0L
    private var previousSpan = 0f
    private var previousAngle = 0f
    private var previousMidX = 0f
    private var previousMidY = 0f

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 28f
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        style = Paint.Style.FILL
    }

    init {
        isFocusable = true
    }

    fun releaseCachedBitmaps(clearUndoHistory: Boolean = false, releaseActive: Boolean = true) {
        editablePrefetchGeneration++
        editablePrefetchJobs.clear()
        if (releaseActive) {
            cancelSelection()
            frameBitmaps.keys.toList().forEach { spillFrameBitmap(it) }
            backgroundFrameBitmaps.keys.toList().forEach { spillBackgroundFrameBitmap(it) }
            thirdFrameBitmaps.keys.toList().forEach { spillThirdFrameBitmap(it) }
            referenceFrameBitmaps.keys.toList().forEach { spillReferenceImage(it) }
            referenceCollageBaseBitmaps.keys.toList().forEach { spillCollageBase(it) }
            releaseInProgressSurface()
        } else {
            frameBitmaps.keys.toList().filter { it != frame }.forEach { spillFrameBitmap(it) }
            backgroundFrameBitmaps.keys.toList().filter { it != frame }.forEach { spillBackgroundFrameBitmap(it) }
            thirdFrameBitmaps.keys.toList().filter { it != frame }.forEach { spillThirdFrameBitmap(it) }
            referenceFrameBitmaps.keys.toList().filter { it != frame }.forEach { spillReferenceImage(it) }
            referenceCollageBaseBitmaps.keys.toList().filter { it != frame }.forEach { spillCollageBase(it) }
            if (current == null) releaseInProgressSurface()
        }
    }

    private fun releaseInProgressSurface() {
        inProgressBitmap?.let { if (!it.isRecycled) it.recycle() }
        inProgressMaskedBitmap?.let { if (!it.isRecycled) it.recycle() }
        inProgressBitmap = null
        inProgressCanvas = null
        inProgressMaskedBitmap = null
        inProgressBounds = null
        inProgressLastPoint = null
    }

    private fun ensureInProgressSurface() {
        if (inProgressBitmap == null || inProgressBitmap?.isRecycled == true) {
            inProgressBitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            inProgressCanvas = Canvas(inProgressBitmap!!)
        }
    }

    private fun beginInProgressStroke(point: PointF, width: Float, stroke: Stroke) {
        ensureInProgressSurface()
        inProgressErase = stroke.erase
        inProgressColor = Color.rgb(Color.red(stroke.color), Color.green(stroke.color), Color.blue(stroke.color))
        inProgressAlpha = Color.alpha(stroke.color)
        inProgressPaint.color = if (stroke.erase) Color.argb(inProgressAlpha, 255, 255, 255) else inProgressColor
        inProgressLastPoint = PointF(point.x, point.y)
        // Widths are already expressed in 1920x1080 drawing coordinates. Do not
        // multiply them again: preview and committed pixels must have identical size.
        inProgressLastWidth = width.coerceAtLeast(0.5f)
        inProgressBounds = RectF(point.x, point.y, point.x, point.y)
        inProgressDotPaint.color = inProgressPaint.color
        inProgressCanvas?.drawCircle(point.x, point.y, inProgressLastWidth * 0.5f, inProgressDotPaint)
        expandInProgressBounds(point, inProgressLastWidth)
    }

    private fun inProgressDisplayBitmap(): Bitmap? =
        if (inProgressSelectionMask != null) inProgressMaskedBitmap else inProgressBitmap

    private fun applyInProgressSelectionMask(region: RectF? = inProgressBounds) {
        val mask = inProgressSelectionMask ?: return
        val source = inProgressBitmap ?: return
        if (mask.isRecycled || source.isRecycled) return
        val bounds = region ?: return
        var masked = inProgressMaskedBitmap
        if (masked == null || masked.isRecycled) {
            masked = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            inProgressMaskedBitmap = masked
        }
        val left = kotlin.math.floor(bounds.left).toInt().coerceIn(0, source.width)
        val top = kotlin.math.floor(bounds.top).toInt().coerceIn(0, source.height)
        val right = kotlin.math.ceil(bounds.right).toInt().coerceIn(0, source.width)
        val bottom = kotlin.math.ceil(bounds.bottom).toInt().coerceIn(0, source.height)
        if (right <= left || bottom <= top) return
        val dirty = Rect(left, top, right, bottom)
        val maskedCanvas = Canvas(masked)
        maskedCanvas.save()
        maskedCanvas.clipRect(dirty)
        // Only refresh the pixels touched by the newest segment. SRC replaces even
        // transparent pixels in that rectangle, then DST_IN applies the alpha mask.
        maskedCanvas.drawBitmap(source, 0f, 0f, inProgressMaskedCopyPaint)
        maskedCanvas.drawBitmap(mask, 0f, 0f, selectionMaskPaint)
        maskedCanvas.restore()
    }

    private fun expandInProgressBounds(point: PointF, width: Float) {
        val pad = width * 0.5f + 3f
        val bounds = inProgressBounds ?: RectF(point.x, point.y, point.x, point.y).also { inProgressBounds = it }
        bounds.union(point.x - pad, point.y - pad, point.x + pad, point.y + pad)
    }

    private fun appendInProgressSample(point: PointF, width: Float) {
        val previous = inProgressLastPoint ?: run {
            inProgressLastPoint = PointF(point.x, point.y)
            return
        }
        val distance = kotlin.math.hypot((point.x - previous.x).toDouble(), (point.y - previous.y).toDouble()).toFloat()
        if (distance < 0.65f) return
        val nextWidth = width.coerceAtLeast(0.5f)
        inProgressPaint.strokeWidth = ((inProgressLastWidth + nextWidth) * 0.5f).coerceAtLeast(1f)
        inProgressPaint.color = if (inProgressErase) Color.argb(inProgressAlpha, 255, 255, 255) else inProgressColor
        // Round joins/caps overlap adjacent samples, preventing visible gaps while
        // keeping the live bitmap as the exact committed result (no end-of-stroke redraw).
        inProgressPaint.strokeCap = Paint.Cap.ROUND
        inProgressPaint.strokeJoin = Paint.Join.ROUND
        inProgressCanvas?.drawLine(previous.x, previous.y, point.x, point.y, inProgressPaint)
        inProgressLastPoint = PointF(point.x, point.y)
        inProgressLastWidth = nextWidth
        expandInProgressBounds(previous, inProgressPaint.strokeWidth)
        expandInProgressBounds(point, nextWidth)
        val segmentPad = max(inProgressPaint.strokeWidth, nextWidth) * 0.5f + 3f
        val segmentBounds = RectF(
            min(previous.x, point.x) - segmentPad,
            min(previous.y, point.y) - segmentPad,
            max(previous.x, point.x) + segmentPad,
            max(previous.y, point.y) + segmentPad
        )
        applyInProgressSelectionMask(segmentBounds)
    }

    private fun clearInProgressDirtyRegion() {
        val bounds = inProgressBounds
        if (bounds != null) {
            inProgressCanvas?.drawRect(bounds, clearDirtyPaint)
            inProgressMaskedBitmap?.takeIf { !it.isRecycled }?.let {
                Canvas(it).drawRect(bounds, clearDirtyPaint)
            }
        }
        inProgressBounds = null
        inProgressLastPoint = null
    }

    /**
     * Commits the exact bitmap used for the live preview. This avoids rebuilding a
     * second, geometrically different stroke from thousands of stored points when
     * the pen is lifted. It also makes eraser preview and final erasure identical.
     */
    private fun commitInProgressBitmap(target: Bitmap) {
        val source = inProgressDisplayBitmap() ?: return
        val bounds = inProgressBounds ?: return
        val left = kotlin.math.floor(bounds.left).toInt().coerceIn(0, target.width)
        val top = kotlin.math.floor(bounds.top).toInt().coerceIn(0, target.height)
        val right = kotlin.math.ceil(bounds.right).toInt().coerceIn(0, target.width)
        val bottom = kotlin.math.ceil(bounds.bottom).toInt().coerceIn(0, target.height)
        if (right <= left || bottom <= top) return

        val region = Rect(left, top, right, bottom)
        val commitPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (inProgressErase) {
            commitPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        } else {
            commitPaint.alpha = inProgressAlpha
        }
        Canvas(target).drawBitmap(source, region, region, commitPaint)
        commitPaint.xfermode = null
    }

    @android.annotation.SuppressLint("WrongConstant")
    private fun drawNote(canvas: Canvas, index: Int) {
        notes[index]?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { note ->
            // Render the note as a framed caption entirely inside the 1920x1080 board.
            // StaticLayout wraps long text and limits the visible block to five lines.
            val marginX = 64f
            val marginBottom = 36f
            val horizontalPadding = 26f
            val verticalPadding = 17f
            val boxWidth = 1920f - marginX * 2f
            val textWidth = (boxWidth - horizontalPadding * 2f).toInt().coerceAtLeast(1)

            val notePaint = android.text.TextPaint(textPaint).apply {
                textSize = 34f
                color = noteColors[index] ?: Color.RED
                isAntiAlias = true
            }
            val layout = android.text.StaticLayout.Builder
                .obtain(note, 0, note.length, notePaint, textWidth)
                .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setMaxLines(5)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                .build()

            val boxHeight = layout.height + verticalPadding * 2f
            val boxTop = (1080f - marginBottom - boxHeight).coerceAtLeast(24f)
            val box = RectF(marginX, boxTop, 1920f - marginX, boxTop + boxHeight)

            val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                // White caption background at 50% opacity, without a visible border.
                color = 0x80FFFFFF.toInt()
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(box, 12f, 12f, backgroundPaint)

            canvas.save()
            canvas.translate(box.left + horizontalPadding, box.top + verticalPadding)
            canvas.clipRect(0f, 0f, textWidth.toFloat(), layout.height.toFloat())
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun strokes() = frames.getOrPut(frame) { mutableListOf() }

    fun setFrame(index: Int) {
        if (index != frame) clearPixelSelectionMasks()
        if (index == frame) { bitmapFor(index); prefetchEditableFrame(index + 1); invalidate(); return }
        cancelSelection()
        frame = index
        bitmapFor(frame)
        prefetchEditableFrame(frame + 1)
        invalidate()
    }
    fun clearProject() {
        editablePrefetchGeneration++
        editablePrefetchJobs.clear()
        clearPlaybackPreviews()
        clearPixelSelectionMasks()
        // Restore/dispose any floating lasso selection before deleting the source frame.
        cancelSelection()
        frames.clear()
        frameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        frameBitmaps.clear()
        frameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        frameBitmapFiles.clear()
        frameBitmapDirectory.listFiles()?.forEach { it.delete() }
        backgroundFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        backgroundFrameBitmaps.clear()
        thirdFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        thirdFrameBitmaps.clear()
        backgroundFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        backgroundFrameBitmapFiles.clear()
        thirdFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        thirdFrameBitmapFiles.clear()
        backgroundFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        thirdFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        thirdVisibleByFrame.clear()
        referenceFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        referenceFrameBitmaps.clear()
        referenceFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        referenceFrameBitmapFiles.clear()
        referenceFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        referenceCollageBaseBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        referenceCollageBaseBitmaps.clear()
        referenceCollageBaseFiles.values.forEach { if (it.exists()) it.delete() }
        referenceCollageBaseFiles.clear()
        referenceCollageBaseDirectory.listFiles()?.forEach { it.delete() }
        referenceImageVisibleByFrame.clear()
        referenceImageOpacityByFrame.clear()
        referenceImageTransformXByFrame.clear()
        referenceImageTransformYByFrame.clear()
        referenceImageTransformScaleByFrame.clear()
        referenceImageTransformRotationByFrame.clear()
        foregroundVisibleByFrame.clear()
        backgroundVisibleByFrame.clear()
        backgroundPencil = false
        backgroundEraser = false
        thirdPencil = false
        thirdEraser = false
        thirdFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        thirdFrameBitmaps.clear()
        thirdFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        thirdFrameBitmapFiles.clear()
        thirdFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        thirdVisibleByFrame.clear()
        paperColor = Color.WHITE
        framePaperColors.clear()
        eyedropperActive = false
        eyedropperTouchInProgress = false
        inProgressBackground = false
        inProgressThirdLayer = false
        inProgressSelectionMask = null
        activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
        notes.clear()
        noteColors.clear()
        importedImages.values.distinct().forEach { if (!it.isRecycled) it.recycle() }
        importedImages.clear()
        current = null
        inProgressBounds = null
        inProgressLastPoint = null
        inProgressCanvas?.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        invalidate()
        onChanged?.invoke()
    }
    private fun activeSettings(): BrushSettings = when {
        thirdPencil -> thirdPencilSettings
        thirdEraser -> thirdEraserSettings
        backgroundPencil -> backgroundPencilSettings
        backgroundEraser -> backgroundEraserSettings
        eraser -> eraserSettings
        else -> pencilSettings
    }

    private fun compositeSourceOver(source: Int, destination: Int): Int {
        val sourceAlpha = Color.alpha(source) / 255f
        if (sourceAlpha <= 0f) return destination
        if (sourceAlpha >= 1f) return source
        val destinationAlpha = Color.alpha(destination) / 255f
        val outputAlpha = sourceAlpha + destinationAlpha * (1f - sourceAlpha)
        if (outputAlpha <= 0f) return Color.TRANSPARENT
        val destinationWeight = destinationAlpha * (1f - sourceAlpha)
        val red = ((Color.red(source) * sourceAlpha + Color.red(destination) * destinationWeight) / outputAlpha).roundToInt()
        val green = ((Color.green(source) * sourceAlpha + Color.green(destination) * destinationWeight) / outputAlpha).roundToInt()
        val blue = ((Color.blue(source) * sourceAlpha + Color.blue(destination) * destinationWeight) / outputAlpha).roundToInt()
        return Color.argb(
            (outputAlpha * 255f).roundToInt().coerceIn(0, 255),
            red.coerceIn(0, 255), green.coerceIn(0, 255), blue.coerceIn(0, 255)
        )
    }

    private fun sampleCompositeColor(point: PointF): Int? {
        if (point.x !in 0f..1920f || point.y !in 0f..1080f) return null
        val pixelX = kotlin.math.floor(point.x).toInt().coerceIn(0, 1919)
        val pixelY = kotlin.math.floor(point.y).toInt().coerceIn(0, 1079)
        bakeLegacyFrame(frame)
        var result = canvasPaperColor(frame)
        val reference = referenceImageFor(frame, createIfMissing = false)
        if (reference != null && isReferenceImageVisible(frame)) {
            val pixel = reference.getPixel(pixelX, pixelY)
            val alpha = (Color.alpha(pixel) * referenceImageOpacity(frame) / 100f).roundToInt().coerceIn(0, 255)
            result = compositeSourceOver(Color.argb(alpha, Color.red(pixel), Color.green(pixel), Color.blue(pixel)), result)
        }
        thirdBitmapFor(frame, false)?.takeIf { isThirdVisible(frame) }?.let { result = compositeSourceOver(it.getPixel(pixelX, pixelY), result) }
        backgroundBitmapFor(frame, createIfMissing = false)?.let { layer ->
            result = compositeSourceOver(layer.getPixel(pixelX, pixelY), result)
        }
        result = compositeSourceOver(bitmapFor(frame).getPixel(pixelX, pixelY), result)
        return result
    }

    private fun pickColorAt(point: PointF): Boolean {
        val picked = sampleCompositeColor(point) ?: return false
        activeSettings().color = picked
        eyedropperActive = false
        eyedropperTouchInProgress = true
        invalidate()
        onColorPicked?.invoke(picked)
        return true
    }

    // Exactly one of the six layer tools is active at a time. Each layer keeps
    // its own pencil/eraser pair; the S Pen side button switches only that pair.
    private fun selectLayerTool(toolId: Int) {
        eraser = toolId == 1
        backgroundPencil = toolId == 2
        backgroundEraser = toolId == 3
        thirdPencil = toolId == 4
        thirdEraser = toolId == 5
        eyedropperActive = false
        invalidate()
    }
    fun setEraser(value: Boolean) {
        selectLayerTool(if (value) 1 else 0)
    }
    fun pixelSelectionMode(layer: Int): Int = pixelSelectionModes[layer] ?: 0

    private fun clearPixelSelectionMasks() {
        pixelSelectionBaseMasks.values.forEach { if (!it.isRecycled) it.recycle() }
        pixelSelectionMasks.values.filter { mask -> pixelSelectionBaseMasks.values.none { it === mask } }
            .forEach { if (!it.isRecycled) it.recycle() }
        pixelSelectionBaseMasks.clear()
        pixelSelectionMasks.clear()
        pixelSelectionModes.clear()
        inProgressSelectionMask = null
    }

    private fun selectionSourceForLayer(layer: Int): Bitmap? = when (layer) {
        2 -> thirdBitmapFor(frame, false)
        1 -> backgroundBitmapFor(frame, false)
        else -> bitmapFor(frame)
    }

    fun clearPixelSelection(layer: Int) {
        val base = pixelSelectionBaseMasks.remove(layer)
        val active = pixelSelectionMasks.remove(layer)
        if (active != null && active !== base && !active.isRecycled) active.recycle()
        if (base != null && !base.isRecycled) base.recycle()
        pixelSelectionModes.remove(layer)
        invalidate()
    }

    private fun createPixelAlphaMask(source: Bitmap?): Bitmap {
        // Use a conventional 32-bit alpha mask rather than relying on ALPHA_8
        // Canvas compositing, which can vary between Android rendering backends.
        val mask = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val maskCanvas = Canvas(mask)
        maskCanvas.drawColor(Color.WHITE)
        if (source != null && !source.isRecycled) {
            val alphaPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            maskCanvas.drawBitmap(source, 0f, 0f, alphaPaint)
            alphaPaint.xfermode = null
        }
        return mask
    }

    fun cyclePixelSelection(layer: Int): Int {
        require(layer in 0..2)
        // Materialize legacy/vector strokes before reading alpha. Otherwise the
        // foreground bitmap can still be empty even though the layer visibly has ink.
        bakeLegacyFrame(frame)
        val currentMode = pixelSelectionModes[layer] ?: 0
        val nextMode = (currentMode + 1) % 3
        when (nextMode) {
            1 -> {
                // A new selection replaces the previous source, regardless of layer.
                clearPixelSelectionMasks()
                val base = createPixelAlphaMask(selectionSourceForLayer(layer))
                pixelSelectionBaseMasks[layer] = base
                pixelSelectionMasks[layer] = base
            }
            2 -> {
                // Preserve the source mask only while inverting this same selection.
                val base = pixelSelectionBaseMasks[layer] ?: createPixelAlphaMask(null)
                    .also { pixelSelectionBaseMasks[layer] = it }
                val inverse = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
                val inverseCanvas = Canvas(inverse)
                inverseCanvas.drawColor(Color.WHITE)
                val erasePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                }
                inverseCanvas.drawBitmap(base, 0f, 0f, erasePaint)
                erasePaint.xfermode = null
                pixelSelectionMasks[layer]?.takeIf { it !== base }?.let { if (!it.isRecycled) it.recycle() }
                pixelSelectionMasks[layer] = inverse
            }
            else -> clearPixelSelectionMasks()
        }
        pixelSelectionModes[layer] = nextMode
        invalidate()
        return nextMode
    }

    fun setThirdPencil(value: Boolean) {
        if (value) selectLayerTool(4) else if (thirdPencil) { thirdPencil = false; invalidate() }
    }
    fun setThirdEraser(value: Boolean) {
        if (value) selectLayerTool(5) else if (thirdEraser) { thirdEraser = false; invalidate() }
    }
    fun setBackgroundPencil(value: Boolean) {
        if (value) selectLayerTool(2) else if (backgroundPencil) { backgroundPencil = false; invalidate() }
    }
    fun setBackgroundEraser(value: Boolean) {
        if (value) selectLayerTool(3) else if (backgroundEraser) { backgroundEraser = false; invalidate() }
    }
    fun activateEyedropper() {
        cancelSelection()
        eyedropperActive = true
        invalidate()
    }
    fun isEyedropperActive(): Boolean = eyedropperActive

    fun togglePencilEraser() {
        when {
            thirdPencil -> setThirdEraser(true)
            thirdEraser -> setThirdPencil(true)
            backgroundPencil -> setBackgroundEraser(true)
            backgroundEraser -> setBackgroundPencil(true)
            eraser -> setEraser(false)
            else -> setEraser(true)
        }
    }
    fun activeToolId(): Int = when {
        thirdPencil -> 4
        thirdEraser -> 5
        backgroundPencil -> 2
        backgroundEraser -> 3
        eraser -> 1
        else -> 0
    }
    fun setActiveTool(id: Int) {
        selectLayerTool(id.coerceIn(0, 5))
    }
    fun isBackgroundPencil(): Boolean = backgroundPencil
    fun isBackgroundEraser(): Boolean = backgroundEraser
    fun isEraser(): Boolean = eraser
    fun activeBrushSize(): Float = activeSettings().size
    fun pencilToolSize(): Float = pencilSettings.size
    fun eraserToolSize(): Float = eraserSettings.size
    fun setActiveBrushSize(size: Float) {
        activeSettings().size = size.coerceIn(1f, 200f)
    }
    fun setColor(value: Int) {
        activeSettings().color = value
        invalidate()
    }
    fun currentColor(): Int = activeSettings().color
    fun canvasPaperColor(index: Int = frame): Int = framePaperColors[index] ?: paperColor
    fun setCanvasPaperColor(value: Int, index: Int = frame) {
        if (canvasPaperColor(index) == value) return
        if (value == paperColor) framePaperColors.remove(index) else framePaperColors[index] = value
        invalidatePlaybackPreview(index)
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }
    fun currentHue(): Float {
        val hsv = FloatArray(3)
        Color.colorToHSV(currentColor(), hsv)
        return hsv[0]
    }
    fun currentSaturation(): Float {
        val hsv = FloatArray(3)
        Color.colorToHSV(currentColor(), hsv)
        return hsv[1] * 100f
    }
    fun currentValue(): Float {
        val hsv = FloatArray(3)
        Color.colorToHSV(currentColor(), hsv)
        return hsv[2] * 100f
    }
    fun setColorFromHsv(h: Float, s: Float, v: Float) {
        activeSettings().color = Color.HSVToColor(floatArrayOf(
            h.coerceIn(0f, 359f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)
        ))
        invalidate()
    }
    fun changeBrush(delta: Float) { setActiveBrushSize(activeBrushSize() + delta) }
    fun brushSize(): Float = activeBrushSize()
    fun isForegroundVisible(index: Int = frame): Boolean = foregroundVisibleByFrame[index] ?: true

    fun isBackgroundVisible(index: Int = frame): Boolean = backgroundVisibleByFrame[index] ?: true
    fun isThirdPencil(): Boolean = thirdPencil
    fun isThirdEraser(): Boolean = thirdEraser
    fun isThirdVisible(index: Int = frame): Boolean = thirdVisibleByFrame[index] ?: true

    fun toggleForegroundVisibility(): Boolean {
        val next = !isForegroundVisible(frame)
        foregroundVisibleByFrame[frame] = next
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
        return next
    }

    fun toggleThirdVisibility(): Boolean {
        val next = !isThirdVisible(frame); thirdVisibleByFrame[frame] = next
        invalidate(); onChanged?.invoke(); onHistoryAction?.invoke(); return next
    }

    fun toggleBackgroundVisibility(): Boolean {
        val next = !isBackgroundVisible(frame)
        backgroundVisibleByFrame[frame] = next
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
        return next
    }

    fun hasPendingReferenceImage(index: Int = frame): Boolean {
        val resident = referenceFrameBitmaps[index]
        val stored = referenceFrameBitmapFiles[index]
        return (resident != null && !resident.isRecycled) || (stored != null && stored.isFile && stored.length() > 0L)
    }
    fun hasReferenceImage(index: Int = frame): Boolean {
        val baseResident = referenceCollageBaseBitmaps[index]
        val baseStored = referenceCollageBaseFiles[index]
        return hasPendingReferenceImage(index) ||
            (baseResident != null && !baseResident.isRecycled) ||
            (baseStored != null && baseStored.isFile && baseStored.length() > 0L)
    }

    fun isReferenceImageVisible(index: Int = frame): Boolean =
        hasReferenceImage(index) && (referenceImageVisibleByFrame[index] ?: true)

    fun referenceImageOpacity(index: Int = frame): Int =
        (referenceImageOpacityByFrame[index] ?: 100).coerceIn(0, 100)

    fun beginReferenceImageTransform(): Boolean {
        if (!hasReferenceImage() || referenceImageFor(frame, false) == null) return false
        if (referenceTransformActive) return true
        referenceTransformImageBounds = calculateReferenceImageBounds(referenceImageFor(frame, false))
        referenceTransformStartX = referenceImageTransformXByFrame[frame] ?: 0f
        referenceTransformStartY = referenceImageTransformYByFrame[frame] ?: 0f
        referenceTransformStartScale = referenceImageTransformScaleByFrame[frame] ?: 1f
        referenceTransformStartRotation = referenceImageTransformRotationByFrame[frame] ?: 0f
        referenceTransformIsNewImage = false
        referenceTransformActive = true; invalidate(); return true
    }
    fun confirmReferenceImageTransform() {
        if (!referenceTransformActive) return
        val source = referenceImageFor(frame, false)
        if (source != null) {
            // Keep the imported image as one independent layer; do not merge it
            // into a collage/background bitmap when applying the transform.
            val scale = (referenceImageTransformScaleByFrame[frame] ?: 1f).coerceIn(0.1f, 8f)
            val transformed = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(transformed)
                canvas.save()
                canvas.translate(960f + (referenceImageTransformXByFrame[frame] ?: 0f),
                    540f + (referenceImageTransformYByFrame[frame] ?: 0f))
                canvas.rotate(referenceImageTransformRotationByFrame[frame] ?: 0f)
                canvas.scale(scale, scale)
                canvas.translate(-960f, -540f)
                canvas.drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = (referenceImageOpacityByFrame[frame] ?: 100).coerceIn(0, 100) * 255 / 100
                })
                canvas.restore()
            } catch (error: Exception) {
                transformed.recycle()
                throw error
            }
            deleteStoredReferenceImage(frame)
            deleteCollageBase(frame)
            referenceFrameBitmaps[frame] = transformed
            referenceImageOpacityByFrame[frame] = 100
            referenceImageTransformXByFrame[frame] = 0f
            referenceImageTransformYByFrame[frame] = 0f
            referenceImageTransformScaleByFrame[frame] = 1f
            referenceImageTransformRotationByFrame[frame] = 0f
        }
        referenceTransformActive = false
        referenceTransformIsNewImage = false
        referenceTransformImageBounds = null
        invalidatePlaybackPreview(frame); invalidate(); onChanged?.invoke(); onHistoryAction?.invoke()
    }
    fun cancelReferenceImageTransform() {
        if (!referenceTransformActive) return
        if (referenceTransformIsNewImage) {
            deleteStoredReferenceImage(frame)
            referenceImageTransformXByFrame.remove(frame); referenceImageTransformYByFrame.remove(frame)
            referenceImageTransformScaleByFrame.remove(frame); referenceImageTransformRotationByFrame.remove(frame)
        } else {
            referenceImageTransformXByFrame[frame] = referenceTransformStartX
            referenceImageTransformYByFrame[frame] = referenceTransformStartY
            referenceImageTransformScaleByFrame[frame] = referenceTransformStartScale
            referenceImageTransformRotationByFrame[frame] = referenceTransformStartRotation
        }
        referenceTransformActive = false; referenceTransformIsNewImage = false
        referenceTransformImageBounds = null
        invalidatePlaybackPreview(frame); invalidate()
    }
    fun isReferenceImageTransformActive() = referenceTransformActive

    fun toggleReferenceImageVisibility(): Boolean {
        if (!hasReferenceImage(frame)) return false
        val next = !isReferenceImageVisible(frame)
        referenceImageVisibleByFrame[frame] = next
        invalidatePlaybackPreview(frame)
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
        return next
    }

    fun setReferenceImageOpacity(percent: Int) {
        if (!hasReferenceImage(frame)) return
        val next = percent.coerceIn(0, 100)
        if (referenceImageOpacity(frame) == next) return
        referenceImageOpacityByFrame[frame] = next
        invalidatePlaybackPreview(frame)
        invalidate()
        onChanged?.invoke()
    }

    fun addReferenceImage(bitmap: Bitmap) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            throw IllegalArgumentException("La imagen no contiene datos válidos")
        }
        val maxW = 1920
        val maxH = 1080
        val scale = min(maxW.toFloat() / bitmap.width, maxH.toFloat() / bitmap.height)
        val imageWidth = max(1, (bitmap.width * scale).toInt())
        val imageHeight = max(1, (bitmap.height * scale).toInt())
        val left = (maxW - imageWidth) / 2f
        val top = (maxH - imageHeight) / 2f
        val replacement = Bitmap.createBitmap(maxW, maxH, Bitmap.Config.ARGB_8888)
        try {
            Canvas(replacement).drawBitmap(
                bitmap, null, RectF(left, top, left + imageWidth, top + imageHeight),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            )
        } catch (error: Exception) {
            replacement.recycle()
            throw error
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }

        if (referenceTransformActive) cancelReferenceImageTransform()
        deleteStoredReferenceImage(frame)
        deleteCollageBase(frame)
        referenceFrameBitmaps[frame] = replacement
        referenceImageVisibleByFrame[frame] = true
        referenceImageOpacityByFrame[frame] = 100
        referenceImageTransformXByFrame[frame] = 0f; referenceImageTransformYByFrame[frame] = 0f
        referenceImageTransformScaleByFrame[frame] = 1f; referenceImageTransformRotationByFrame[frame] = 0f
        referenceTransformStartX = 0f; referenceTransformStartY = 0f
        referenceTransformStartScale = 1f; referenceTransformStartRotation = 0f
        referenceTransformImageBounds = calculateReferenceImageBounds(replacement)
        referenceTransformIsNewImage = true; referenceTransformActive = true
        spillInactiveReferenceImages(frame)
        invalidatePlaybackPreview(frame); invalidate(); onChanged?.invoke(); onHistoryAction?.invoke()
    }
    fun brushOpacity(): Int = (activeSettings().opacity * 100f / 255f).roundToInt().coerceIn(0, 100)
    fun pressureEnabled(): Boolean = pressureSensitivity
    fun configureBrush(size: Float, opacity: Int, pressure: Boolean) {
        setActiveBrushSize(size)
        // Opacity belongs to the selected tool, independently from the other three.
        activeSettings().opacity = opacity.coerceIn(0, 255)
        pressureSensitivity = pressure
    }

    private fun writeToolSetting(key: String, settings: BrushSettings, target: JSONObject) {
        target.put(key, JSONObject().apply {
            put("size", settings.size.toDouble())
            put("color", settings.color)
            put("opacity", settings.opacity)
        })
    }

    fun toolSettingsSnapshot(): JSONObject = JSONObject().apply {
        writeToolSetting("pencil", pencilSettings, this)
        writeToolSetting("eraser", eraserSettings, this)
        writeToolSetting("backgroundPencil", backgroundPencilSettings, this)
        writeToolSetting("backgroundEraser", backgroundEraserSettings, this)
        writeToolSetting("thirdPencil", thirdPencilSettings, this)
        writeToolSetting("thirdEraser", thirdEraserSettings, this)
        put("pressureSensitivity", pressureSensitivity)
    }

    fun restoreToolSettings(snapshot: JSONObject) {
        fun readSetting(key: String, settings: BrushSettings) {
            val saved = snapshot.optJSONObject(key) ?: return
            settings.size = saved.optDouble("size", settings.size.toDouble()).toFloat().coerceIn(1f, 200f)
            settings.color = saved.optInt("color", settings.color)
            settings.opacity = saved.optInt("opacity", settings.opacity).coerceIn(0, 255)
        }
        readSetting("pencil", pencilSettings)
        readSetting("eraser", eraserSettings)
        readSetting("backgroundPencil", backgroundPencilSettings)
        readSetting("backgroundEraser", backgroundEraserSettings)
        readSetting("thirdPencil", thirdPencilSettings)
        readSetting("thirdEraser", thirdEraserSettings)
        pressureSensitivity = snapshot.optBoolean("pressureSensitivity", pressureSensitivity)
    }

    fun clearForegroundLayer() {
        bakeLegacyFrame(frame)
        deleteStoredFrame(frame)
        frames.remove(frame)
        importedImages.remove(frame)?.let { if (!it.isRecycled) it.recycle() }
        invalidatePlaybackPreview(frame)
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }

    fun clearThirdLayer() {
        deleteStoredThirdFrame(frame)
        invalidatePlaybackPreview(frame); invalidate(); onChanged?.invoke(); onHistoryAction?.invoke()
    }

    fun clearBackgroundLayer() {
        deleteStoredBackgroundFrame(frame)
        invalidatePlaybackPreview(frame)
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }

    fun clearReferenceImage() {
        deleteStoredReferenceImage(frame)
        deleteCollageBase(frame)
        referenceTransformActive = false; referenceTransformIsNewImage = false; referenceTransformImageBounds = null
        referenceImageVisibleByFrame.remove(frame)
        referenceImageOpacityByFrame.remove(frame)
        referenceImageTransformXByFrame.remove(frame)
        referenceImageTransformYByFrame.remove(frame)
        referenceImageTransformScaleByFrame.remove(frame)
        referenceImageTransformRotationByFrame.remove(frame)
        invalidatePlaybackPreview(frame)
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }

    fun clear() {
        bakeLegacyFrame(frame)
        deleteStoredFrame(frame)
        frames.remove(frame)
        importedImages.remove(frame)?.let { if (!it.isRecycled) it.recycle() }
        deleteStoredBackgroundFrame(frame)
        deleteStoredThirdFrame(frame)
        deleteStoredReferenceImage(frame)
        deleteCollageBase(frame)
        referenceTransformActive = false
        referenceTransformIsNewImage = false
        referenceTransformImageBounds = null
        referenceImageVisibleByFrame.remove(frame)
        referenceImageOpacityByFrame.remove(frame)
        referenceImageTransformXByFrame.remove(frame)
        referenceImageTransformYByFrame.remove(frame)
        referenceImageTransformScaleByFrame.remove(frame)
        referenceImageTransformRotationByFrame.remove(frame)
        invalidatePlaybackPreview(frame)
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }

    fun currentNote(): String = notes[frame]?.firstOrNull().orEmpty()

    fun setFrameText(value: String, textColor: Int) {
        if (value.isBlank()) {
            notes.remove(frame)
            noteColors.remove(frame)
        } else {
            notes[frame] = mutableListOf(value)
            noteColors[frame] = Color.RED
        }
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }

    private fun duplicateStoredFrameAsset(sourceFile: File?, directory: File, prefix: String): File? {
        if (sourceFile == null || !sourceFile.isFile || sourceFile.length() <= 0L) return null
        val destination = File(directory, prefix + java.util.UUID.randomUUID() + ".png")
        return try {
            try { android.system.Os.link(sourceFile.absolutePath, destination.absolutePath) }
            catch (_: Exception) { sourceFile.copyTo(destination, overwrite = true) }
            destination
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    fun duplicateFrame(source: Int, target: Int) {
        // Frame indices change: discard previews cached under the previous ordering.
        clearPlaybackPreviews()
        bakeLegacyFrame(source)
        val sourceBitmap = bitmapFor(source).copy(Bitmap.Config.ARGB_8888, true)
        val sourceBackgroundBitmap = backgroundFrameBitmaps[source]?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, true)
        val sourceBackgroundFile = if (sourceBackgroundBitmap == null) duplicateStoredFrameAsset(
            backgroundFrameBitmapFiles[source], backgroundFrameBitmapDirectory, "background_duplicate_"
        ) else null
        val sourceThirdBitmap = thirdFrameBitmaps[source]?.takeIf { !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, true)
        val sourceThirdFile = if (sourceThirdBitmap == null) duplicateStoredFrameAsset(
            thirdFrameBitmapFiles[source], thirdFrameBitmapDirectory, "third_duplicate_"
        ) else null
        val sourceThirdVisible = thirdVisibleByFrame[source] ?: true
        val sourceReferenceBitmap = referenceFrameBitmaps[source]?.takeIf { !it.isRecycled }
            ?.copy(Bitmap.Config.ARGB_8888, true)
        val sourceReferenceFile = if (sourceReferenceBitmap == null) duplicateStoredFrameAsset(
            referenceFrameBitmapFiles[source], referenceFrameBitmapDirectory, "reference_duplicate_"
        ) else null
        val sourceCollageBase = referenceCollageBaseBitmaps[source]?.takeIf { !it.isRecycled }
            ?.copy(Bitmap.Config.ARGB_8888, true)
        val sourceCollageBaseFile = if (sourceCollageBase == null) duplicateStoredFrameAsset(
            referenceCollageBaseFiles[source], referenceCollageBaseDirectory, "collage_duplicate_"
        ) else null
        val sourceReferenceVisible = isReferenceImageVisible(source)
        val sourceReferenceOpacity = referenceImageOpacity(source)
        val sourceTransformX = referenceImageTransformXByFrame[source] ?: 0f
        val sourceTransformY = referenceImageTransformYByFrame[source] ?: 0f
        val sourceTransformScale = referenceImageTransformScaleByFrame[source] ?: 1f
        val sourceTransformRotation = referenceImageTransformRotationByFrame[source] ?: 0f
        val sourceForegroundVisible = isForegroundVisible(source)
        val sourceBackgroundVisible = isBackgroundVisible(source)
        val sourceStrokes = frames[source]?.let { cloneStrokes(it) }
        val sourceNotes = notes[source]?.take(1)?.toMutableList()
        val sourceNoteColor = noteColors[source]
        val sourcePaperColor = canvasPaperColor(source)
        shiftFramesForInsert(target)
        if (sourceStrokes != null) frames[target] = sourceStrokes
        sourceBitmap?.let { frameBitmaps[target] = it }
        sourceBackgroundBitmap?.let { backgroundFrameBitmaps[target] = it }
        sourceBackgroundFile?.let { backgroundFrameBitmapFiles[target] = it }
        sourceThirdBitmap?.let { thirdFrameBitmaps[target] = it }
        sourceThirdFile?.let { thirdFrameBitmapFiles[target] = it }
        thirdVisibleByFrame[target] = sourceThirdVisible
        sourceCollageBase?.let { referenceCollageBaseBitmaps[target] = it }
        sourceCollageBaseFile?.let { referenceCollageBaseFiles[target] = it }
        sourceReferenceBitmap?.let { referenceFrameBitmaps[target] = it }
        sourceReferenceFile?.let { referenceFrameBitmapFiles[target] = it }
        if (sourceReferenceBitmap != null || sourceReferenceFile != null) {
            referenceImageVisibleByFrame[target] = sourceReferenceVisible
            referenceImageOpacityByFrame[target] = sourceReferenceOpacity
            referenceImageTransformXByFrame[target] = sourceTransformX
            referenceImageTransformYByFrame[target] = sourceTransformY
            referenceImageTransformScaleByFrame[target] = sourceTransformScale
            referenceImageTransformRotationByFrame[target] = sourceTransformRotation
        }
        foregroundVisibleByFrame[target] = sourceForegroundVisible
        backgroundVisibleByFrame[target] = sourceBackgroundVisible
        if (sourceNotes != null) notes[target] = sourceNotes
        sourceNoteColor?.let { noteColors[target] = it }
        if (sourcePaperColor != paperColor) framePaperColors[target] = sourcePaperColor
        importedImages[source]?.let { importedImages[target] = it.copy(it.config ?: Bitmap.Config.ARGB_8888, true) }
    }

    private fun cloneStrokes(source: List<Stroke>) = source.map { s ->
        Stroke(
            s.points.map { PointF(it.x, it.y) }.toMutableList(),
            s.widths.toMutableList(),
            s.color,
            s.erase
        )
    }.toMutableList()

    private fun shiftFramesForInsert(at: Int) {
        val newFrames = mutableMapOf<Int, MutableList<Stroke>>()
        frames.forEach { (key, value) -> newFrames[if (key >= at) key + 1 else key] = value }
        frames.clear()
        frames.putAll(newFrames)
        val shiftedBitmaps = mutableMapOf<Int, Bitmap>(); frameBitmaps.forEach { (k,v) -> shiftedBitmaps[if(k>=at) k+1 else k]=v }; frameBitmaps.clear(); frameBitmaps.putAll(shiftedBitmaps)
        shiftStoredFrameFiles { old -> if (old >= at) old + 1 else old }
        val shiftedBackgroundBitmaps = mutableMapOf<Int, Bitmap>()
        backgroundFrameBitmaps.forEach { (k, v) -> shiftedBackgroundBitmaps[if (k >= at) k + 1 else k] = v }
        backgroundFrameBitmaps.clear(); backgroundFrameBitmaps.putAll(shiftedBackgroundBitmaps)
        shiftStoredBackgroundFrameFiles { old -> if (old >= at) old + 1 else old }
        val shiftedThirdBitmaps = mutableMapOf<Int, Bitmap>()
        thirdFrameBitmaps.forEach { (k, v) -> shiftedThirdBitmaps[if (k >= at) k + 1 else k] = v }
        thirdFrameBitmaps.clear(); thirdFrameBitmaps.putAll(shiftedThirdBitmaps)
        shiftStoredThirdFrameFiles { old -> if (old >= at) old + 1 else old }
        val shiftedThirdVisibility = mutableMapOf<Int, Boolean>()
        thirdVisibleByFrame.forEach { (k, v) -> shiftedThirdVisibility[if (k >= at) k + 1 else k] = v }
        thirdVisibleByFrame.clear(); thirdVisibleByFrame.putAll(shiftedThirdVisibility)
        val shiftedReferenceBitmaps = mutableMapOf<Int, Bitmap>()
        referenceFrameBitmaps.forEach { (k, v) -> shiftedReferenceBitmaps[if (k >= at) k + 1 else k] = v }
        referenceFrameBitmaps.clear(); referenceFrameBitmaps.putAll(shiftedReferenceBitmaps)
        shiftStoredReferenceImageFiles { old -> if (old >= at) old + 1 else old }
        val shiftedCollageBases = mutableMapOf<Int, Bitmap>()
        referenceCollageBaseBitmaps.forEach { (k, v) -> shiftedCollageBases[if (k >= at) k + 1 else k] = v }
        referenceCollageBaseBitmaps.clear(); referenceCollageBaseBitmaps.putAll(shiftedCollageBases)
        shiftStoredCollageBaseFiles { old -> if (old >= at) old + 1 else old }
        val shiftedReferenceVisibility = mutableMapOf<Int, Boolean>()
        referenceImageVisibleByFrame.forEach { (k, v) -> shiftedReferenceVisibility[if (k >= at) k + 1 else k] = v }
        referenceImageVisibleByFrame.clear(); referenceImageVisibleByFrame.putAll(shiftedReferenceVisibility)
        val shiftedReferenceOpacity = mutableMapOf<Int, Int>()
        referenceImageOpacityByFrame.forEach { (k, v) -> shiftedReferenceOpacity[if (k >= at) k + 1 else k] = v }
        referenceImageOpacityByFrame.clear(); referenceImageOpacityByFrame.putAll(shiftedReferenceOpacity)
        fun shiftTransformMap(source: MutableMap<Int, Float>, mapper: (Int) -> Int?) {
            val shifted = mutableMapOf<Int, Float>()
            source.forEach { (k,v) -> mapper(k)?.let { shifted[it] = v } }
            source.clear(); source.putAll(shifted)
        }
        shiftTransformMap(referenceImageTransformXByFrame) { if (it >= at) it + 1 else it }
        shiftTransformMap(referenceImageTransformYByFrame) { if (it >= at) it + 1 else it }
        shiftTransformMap(referenceImageTransformScaleByFrame) { if (it >= at) it + 1 else it }
        shiftTransformMap(referenceImageTransformRotationByFrame) { if (it >= at) it + 1 else it }
        val shiftedForegroundVisibility = mutableMapOf<Int, Boolean>()
        foregroundVisibleByFrame.forEach { (k, v) -> shiftedForegroundVisibility[if (k >= at) k + 1 else k] = v }
        foregroundVisibleByFrame.clear(); foregroundVisibleByFrame.putAll(shiftedForegroundVisibility)
        val shiftedBackgroundVisibility = mutableMapOf<Int, Boolean>()
        backgroundVisibleByFrame.forEach { (k, v) -> shiftedBackgroundVisibility[if (k >= at) k + 1 else k] = v }
        backgroundVisibleByFrame.clear(); backgroundVisibleByFrame.putAll(shiftedBackgroundVisibility)
        val shiftedImages = mutableMapOf<Int, Bitmap>(); importedImages.forEach { (k,v) -> shiftedImages[if(k>=at) k+1 else k]=v }; importedImages.clear(); importedImages.putAll(shiftedImages)
        val newNotes = mutableMapOf<Int, MutableList<String>>()
        notes.forEach { (key, value) -> newNotes[if (key >= at) key + 1 else key] = value }
        notes.clear()
        notes.putAll(newNotes)
        val shiftedNoteColors = mutableMapOf<Int, Int>()
        noteColors.forEach { (key, value) -> shiftedNoteColors[if (key >= at) key + 1 else key] = value }
        noteColors.clear()
        noteColors.putAll(shiftedNoteColors)
        val shiftedPaperColors = mutableMapOf<Int, Int>()
        framePaperColors.forEach { (key, value) -> shiftedPaperColors[if (key >= at) key + 1 else key] = value }
        framePaperColors.clear()
        framePaperColors.putAll(shiftedPaperColors)
    }

    fun removeFrame(index: Int) {
        // Frame indices change: discard previews cached under the previous ordering.
        clearPlaybackPreviews()
        val newFrames = mutableMapOf<Int, MutableList<Stroke>>()
        frames.forEach { (key, value) -> if (key != index) newFrames[if (key > index) key - 1 else key] = value }
        frames.clear()
        frames.putAll(newFrames)
        deleteStoredFrame(index)
        deleteStoredBackgroundFrame(index)
        deleteStoredThirdFrame(index)
        deleteStoredReferenceImage(index)
        deleteCollageBase(index)
        referenceImageVisibleByFrame.remove(index)
        referenceImageOpacityByFrame.remove(index)
        referenceImageTransformXByFrame.remove(index)
        referenceImageTransformYByFrame.remove(index)
        referenceImageTransformScaleByFrame.remove(index)
        referenceImageTransformRotationByFrame.remove(index)
        foregroundVisibleByFrame.remove(index)
        backgroundVisibleByFrame.remove(index)
        thirdVisibleByFrame.remove(index)
        val shiftedBitmaps = mutableMapOf<Int, Bitmap>(); frameBitmaps.forEach { (k,v) -> shiftedBitmaps[if(k>index) k-1 else k]=v }; frameBitmaps.clear(); frameBitmaps.putAll(shiftedBitmaps)
        shiftStoredFrameFiles { old -> if (old == index) null else if (old > index) old - 1 else old }
        val shiftedBackgroundBitmaps = mutableMapOf<Int, Bitmap>()
        backgroundFrameBitmaps.forEach { (k, v) -> shiftedBackgroundBitmaps[if (k > index) k - 1 else k] = v }
        backgroundFrameBitmaps.clear(); backgroundFrameBitmaps.putAll(shiftedBackgroundBitmaps)
        shiftStoredBackgroundFrameFiles { old -> if (old == index) null else if (old > index) old - 1 else old }
        val shiftedThirdBitmaps = mutableMapOf<Int, Bitmap>()
        thirdFrameBitmaps.forEach { (k, v) -> if (k != index) shiftedThirdBitmaps[if (k > index) k - 1 else k] = v }
        thirdFrameBitmaps.clear(); thirdFrameBitmaps.putAll(shiftedThirdBitmaps)
        shiftStoredThirdFrameFiles { old -> if (old == index) null else if (old > index) old - 1 else old }
        val shiftedThirdVisibility = mutableMapOf<Int, Boolean>()
        thirdVisibleByFrame.forEach { (k, v) -> if (k != index) shiftedThirdVisibility[if (k > index) k - 1 else k] = v }
        thirdVisibleByFrame.clear(); thirdVisibleByFrame.putAll(shiftedThirdVisibility)
        val shiftedReferenceBitmaps = mutableMapOf<Int, Bitmap>()
        referenceFrameBitmaps.forEach { (k, v) -> if (k != index) shiftedReferenceBitmaps[if (k > index) k - 1 else k] = v }
        referenceFrameBitmaps.clear(); referenceFrameBitmaps.putAll(shiftedReferenceBitmaps)
        shiftStoredReferenceImageFiles { old -> if (old == index) null else if (old > index) old - 1 else old }
        val shiftedCollageBases = mutableMapOf<Int, Bitmap>()
        referenceCollageBaseBitmaps.forEach { (k, v) -> if (k != index) shiftedCollageBases[if (k > index) k - 1 else k] = v }
        referenceCollageBaseBitmaps.clear(); referenceCollageBaseBitmaps.putAll(shiftedCollageBases)
        shiftStoredCollageBaseFiles { old -> if (old == index) null else if (old > index) old - 1 else old }
        val shiftedReferenceVisibility = mutableMapOf<Int, Boolean>()
        referenceImageVisibleByFrame.forEach { (k, v) -> if (k != index) shiftedReferenceVisibility[if (k > index) k - 1 else k] = v }
        referenceImageVisibleByFrame.clear(); referenceImageVisibleByFrame.putAll(shiftedReferenceVisibility)
        val shiftedReferenceOpacity = mutableMapOf<Int, Int>()
        referenceImageOpacityByFrame.forEach { (k, v) -> if (k != index) shiftedReferenceOpacity[if (k > index) k - 1 else k] = v }
        referenceImageOpacityByFrame.clear(); referenceImageOpacityByFrame.putAll(shiftedReferenceOpacity)
        fun removeShiftTransformMap(source: MutableMap<Int, Float>) {
            val shifted = mutableMapOf<Int, Float>()
            source.forEach { (k,v) -> if (k != index) shifted[if (k > index) k - 1 else k] = v }
            source.clear(); source.putAll(shifted)
        }
        removeShiftTransformMap(referenceImageTransformXByFrame)
        removeShiftTransformMap(referenceImageTransformYByFrame)
        removeShiftTransformMap(referenceImageTransformScaleByFrame)
        removeShiftTransformMap(referenceImageTransformRotationByFrame)
        val shiftedForegroundVisibility = mutableMapOf<Int, Boolean>()
        foregroundVisibleByFrame.forEach { (k, v) -> if (k != index) shiftedForegroundVisibility[if (k > index) k - 1 else k] = v }
        foregroundVisibleByFrame.clear(); foregroundVisibleByFrame.putAll(shiftedForegroundVisibility)
        val shiftedBackgroundVisibility = mutableMapOf<Int, Boolean>()
        backgroundVisibleByFrame.forEach { (k, v) -> if (k != index) shiftedBackgroundVisibility[if (k > index) k - 1 else k] = v }
        backgroundVisibleByFrame.clear(); backgroundVisibleByFrame.putAll(shiftedBackgroundVisibility)
        val shiftedImages = mutableMapOf<Int, Bitmap>(); importedImages.forEach { (k,v) -> if(k!=index) shiftedImages[if(k>index) k-1 else k]=v }; importedImages.clear(); importedImages.putAll(shiftedImages)
        val newNotes = mutableMapOf<Int, MutableList<String>>()
        notes.forEach { (key, value) -> if (key != index) newNotes[if (key > index) key - 1 else key] = value }
        notes.clear()
        notes.putAll(newNotes)
        val shiftedNoteColors = mutableMapOf<Int, Int>()
        noteColors.forEach { (key, value) -> if (key != index) shiftedNoteColors[if (key > index) key - 1 else key] = value }
        noteColors.clear()
        noteColors.putAll(shiftedNoteColors)
        val shiftedPaperColors = mutableMapOf<Int, Int>()
        framePaperColors.forEach { (key, value) ->
            if (key != index) shiftedPaperColors[if (key > index) key - 1 else key] = value
        }
        framePaperColors.clear()
        framePaperColors.putAll(shiftedPaperColors)
        invalidate()
    }

    fun moveFrame(from: Int, to: Int) {
        // Frame indices change: discard previews cached under the previous ordering.
        clearPlaybackPreviews()
        if (from == to) return
        val allKeys = (frames.keys + frameBitmaps.keys + frameBitmapFiles.keys + backgroundFrameBitmaps.keys +
            backgroundFrameBitmapFiles.keys + thirdFrameBitmaps.keys + thirdFrameBitmapFiles.keys + thirdVisibleByFrame.keys + referenceFrameBitmaps.keys + referenceFrameBitmapFiles.keys +
            referenceCollageBaseBitmaps.keys + referenceCollageBaseFiles.keys + referenceImageVisibleByFrame.keys + referenceImageOpacityByFrame.keys +
            referenceImageTransformXByFrame.keys + referenceImageTransformYByFrame.keys +
            referenceImageTransformScaleByFrame.keys + referenceImageTransformRotationByFrame.keys + foregroundVisibleByFrame.keys +
            backgroundVisibleByFrame.keys + notes.keys +
            importedImages.keys + framePaperColors.keys).toSet()
        val newFrames = mutableMapOf<Int, MutableList<Stroke>>()
        val newNotes = mutableMapOf<Int, MutableList<String>>()
        allKeys.forEach { old ->
            val new = when {
                old == from -> to
                from < to && old in (from + 1)..to -> old - 1
                from > to && old in to until from -> old + 1
                else -> old
            }
            frames[old]?.let { newFrames[new] = it }
            notes[old]?.let { newNotes[new] = it }
        }
        frames.clear(); frames.putAll(newFrames)
        val movedBitmaps = mutableMapOf<Int, Bitmap>(); frameBitmaps.forEach { (old,bmp) -> val new = when { old==from -> to; from<to && old in (from+1)..to -> old-1; from>to && old in to until from -> old+1; else -> old }; movedBitmaps[new]=bmp }; frameBitmaps.clear(); frameBitmaps.putAll(movedBitmaps)
        shiftStoredFrameFiles { old -> when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old } }
        val movedBackgroundBitmaps = mutableMapOf<Int, Bitmap>()
        backgroundFrameBitmaps.forEach { (old, bmp) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedBackgroundBitmaps[new] = bmp
        }
        backgroundFrameBitmaps.clear(); backgroundFrameBitmaps.putAll(movedBackgroundBitmaps)
        shiftStoredBackgroundFrameFiles { old -> when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old } }
        val movedThirdBitmaps = mutableMapOf<Int, Bitmap>()
        thirdFrameBitmaps.forEach { (old, bmp) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedThirdBitmaps[new] = bmp
        }
        thirdFrameBitmaps.clear(); thirdFrameBitmaps.putAll(movedThirdBitmaps)
        shiftStoredThirdFrameFiles { old -> when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old } }
        val movedThirdVisibility = mutableMapOf<Int, Boolean>()
        thirdVisibleByFrame.forEach { (old, value) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedThirdVisibility[new] = value
        }
        thirdVisibleByFrame.clear(); thirdVisibleByFrame.putAll(movedThirdVisibility)
        val movedReferenceBitmaps = mutableMapOf<Int, Bitmap>()
        referenceFrameBitmaps.forEach { (old, bmp) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedReferenceBitmaps[new] = bmp
        }
        referenceFrameBitmaps.clear(); referenceFrameBitmaps.putAll(movedReferenceBitmaps)
        shiftStoredReferenceImageFiles { old -> when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old } }
        val movedCollageBases = mutableMapOf<Int, Bitmap>()
        referenceCollageBaseBitmaps.forEach { (old, bmp) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedCollageBases[new] = bmp
        }
        referenceCollageBaseBitmaps.clear(); referenceCollageBaseBitmaps.putAll(movedCollageBases)
        shiftStoredCollageBaseFiles { old -> when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old } }
        val movedReferenceVisibility = mutableMapOf<Int, Boolean>()
        referenceImageVisibleByFrame.forEach { (old, value) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedReferenceVisibility[new] = value
        }
        referenceImageVisibleByFrame.clear(); referenceImageVisibleByFrame.putAll(movedReferenceVisibility)
        val movedReferenceOpacity = mutableMapOf<Int, Int>()
        referenceImageOpacityByFrame.forEach { (old, value) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedReferenceOpacity[new] = value
        }
        referenceImageOpacityByFrame.clear(); referenceImageOpacityByFrame.putAll(movedReferenceOpacity)
        fun moveTransformMap(source: MutableMap<Int, Float>) {
            val moved = mutableMapOf<Int, Float>()
            source.forEach { (old,value) ->
                val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
                moved[new] = value
            }
            source.clear(); source.putAll(moved)
        }
        moveTransformMap(referenceImageTransformXByFrame)
        moveTransformMap(referenceImageTransformYByFrame)
        moveTransformMap(referenceImageTransformScaleByFrame)
        moveTransformMap(referenceImageTransformRotationByFrame)
        val movedForegroundVisibility = mutableMapOf<Int, Boolean>()
        foregroundVisibleByFrame.forEach { (old, value) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedForegroundVisibility[new] = value
        }
        foregroundVisibleByFrame.clear(); foregroundVisibleByFrame.putAll(movedForegroundVisibility)
        val movedBackgroundVisibility = mutableMapOf<Int, Boolean>()
        backgroundVisibleByFrame.forEach { (old, value) ->
            val new = when { old == from -> to; from < to && old in (from + 1)..to -> old - 1; from > to && old in to until from -> old + 1; else -> old }
            movedBackgroundVisibility[new] = value
        }
        backgroundVisibleByFrame.clear(); backgroundVisibleByFrame.putAll(movedBackgroundVisibility)
        val movedImages = mutableMapOf<Int, Bitmap>(); importedImages.forEach { (old, bmp) -> val new = when { old==from -> to; from<to && old in (from+1)..to -> old-1; from>to && old in to until from -> old+1; else -> old }; movedImages[new]=bmp }; importedImages.clear(); importedImages.putAll(movedImages)
        notes.clear(); notes.putAll(newNotes)
        val movedNoteColors = mutableMapOf<Int, Int>()
        noteColors.forEach { (old, value) ->
            val new = when {
                old == from -> to
                from < to && old in (from + 1)..to -> old - 1
                from > to && old in to until from -> old + 1
                else -> old
            }
            movedNoteColors[new] = value
        }
        noteColors.clear(); noteColors.putAll(movedNoteColors)
        val movedPaperColors = mutableMapOf<Int, Int>()
        framePaperColors.forEach { (old, value) ->
            val new = when {
                old == from -> to
                from < to && old in (from + 1)..to -> old - 1
                from > to && old in to until from -> old + 1
                else -> old
            }
            movedPaperColors[new] = value
        }
        framePaperColors.clear()
        framePaperColors.putAll(movedPaperColors)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(45, 50, 57))
        val targetW = width * 0.94f
        val targetH = height * 0.90f
        val boardScale = min(targetW / 16f, targetH / 9f)
        val w = 16f * boardScale
        val h = 9f * boardScale
        val left = (width - w) / 2f
        val top = (height - h) / 2f

        canvas.save()
        canvas.translate(width / 2f + viewportPanX, height / 2f + viewportPanY)
        canvas.rotate(viewportRotation)
        canvas.scale(viewportScale, viewportScale)
        canvas.translate(-width / 2f, -height / 2f)

        canvas.save()
        canvas.translate(left, top)
        canvas.scale(boardScale / 120f, boardScale / 120f)
        // Playback uses a reduced composite; editable bitmaps remain untouched until stop.
        val playbackImage = playbackPreviewBitmap
        if (playbackPreviewActive && playbackImage != null && !playbackImage.isRecycled) {
            canvas.drawBitmap(
                playbackImage, null, boardBounds,
                bitmapFilterPaint
            )
            canvas.restore()
            canvas.restore()
            return
        }
        // The editable bitmap stays transparent; the paper color is composited underneath.
        boardPaperPaint.color = canvasPaperColor(frame)
        canvas.drawRect(boardBounds, boardPaperPaint)
        // Reference image is always behind the background-pencil and foreground-pencil layers.
        drawReferenceImageLayer(canvas, frame, showTransformHandles = true)
        // One RGBA bitmap is the complete artwork for this frame; transparency is preserved.
        val thirdBitmap = thirdBitmapFor(frame, createIfMissing = false)
        val backgroundBitmap = backgroundBitmapFor(frame, createIfMissing = false)
        val unifiedBitmap = bitmapFor(frame)
        val wetBitmap = inProgressDisplayBitmap()
        val wetBounds = inProgressBounds

        val showThird = isThirdVisible(frame)
        val showBackground = isBackgroundVisible(frame)
        val showForeground = isForegroundVisible(frame)
        if (showThird) {
            if (current != null && inProgressThirdLayer && wetBitmap != null && wetBounds != null && inProgressErase) {
                // Preview erasing on layer 3 with the same destination-out compositing
                // used by the other layer erasers; do not show the mask as white ink.
                val thirdLayer = canvas.saveLayer(boardBounds, null)
                thirdBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bitmapFilterPaint) }
                canvas.save()
                canvas.clipRect(wetBounds)
                canvas.drawBitmap(wetBitmap, 0f, 0f, inProgressErasePaint)
                canvas.restore()
                canvas.restoreToCount(thirdLayer)
            } else {
                thirdBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bitmapFilterPaint) }
                if (current != null && inProgressThirdLayer && wetBitmap != null && wetBounds != null) {
                    canvas.save()
                    canvas.clipRect(wetBounds)
                    inProgressDisplayPaint.alpha = inProgressAlpha
                    canvas.drawBitmap(wetBitmap, 0f, 0f, inProgressDisplayPaint)
                    inProgressDisplayPaint.alpha = 255
                    canvas.restore()
                }
            }
        }

        if (showBackground) {
            if (current != null && inProgressBackground && wetBitmap != null && wetBounds != null) {
                if (inProgressErase) {
                    val bgLayer = canvas.saveLayer(boardBounds, null)
                    backgroundBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bitmapFilterPaint) }
                    canvas.save()
                    canvas.clipRect(wetBounds)
                    canvas.drawBitmap(wetBitmap, 0f, 0f, inProgressErasePaint)
                    canvas.restore()
                    canvas.restoreToCount(bgLayer)
                } else {
                    backgroundBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bitmapFilterPaint) }
                    canvas.save()
                    canvas.clipRect(wetBounds)
                    inProgressDisplayPaint.alpha = inProgressAlpha
                    canvas.drawBitmap(wetBitmap, 0f, 0f, inProgressDisplayPaint)
                    inProgressDisplayPaint.alpha = 255
                    canvas.restore()
                }
            } else {
                backgroundBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bitmapFilterPaint) }
            }
        }

        if (showForeground) {
            if (current != null && inProgressErase && !inProgressBackground && !inProgressThirdLayer && wetBitmap != null && wetBounds != null) {
                val inkLayer = canvas.saveLayer(boardBounds, null)
                canvas.drawBitmap(unifiedBitmap, 0f, 0f, bitmapFilterPaint)
                canvas.save()
                canvas.clipRect(wetBounds)
                canvas.drawBitmap(wetBitmap, 0f, 0f, inProgressErasePaint)
                canvas.restore()
                canvas.restoreToCount(inkLayer)
            } else {
                canvas.drawBitmap(unifiedBitmap, 0f, 0f, bitmapFilterPaint)
                if (current != null && !inProgressBackground && !inProgressThirdLayer && wetBitmap != null && wetBounds != null) {
                    canvas.save()
                    canvas.clipRect(wetBounds)
                    inProgressDisplayPaint.alpha = inProgressAlpha
                    canvas.drawBitmap(wetBitmap, 0f, 0f, inProgressDisplayPaint)
                    inProgressDisplayPaint.alpha = 255
                    canvas.restore()
                }
            }
        }
        drawNote(canvas, frame)
        val layer = canvas.save()
        if (hasSelection() && (selectedPixels != null || selectedBackgroundPixels != null || selectedThirdPixels != null)) {
            // A four-point projective matrix maps the original rectangular crop to
            // the independently movable corner pins without resampling source data.
            val matrix = selectionBitmapMatrix()
            if (matrix != null) {
                selectedThirdPixels?.let { canvas.drawBitmap(it, matrix, selectionBitmapPaint) }
                selectedBackgroundPixels?.let { canvas.drawBitmap(it, matrix, selectionBitmapPaint) }
                selectedPixels?.let { canvas.drawBitmap(it, matrix, selectionBitmapPaint) }
                drawSelectionCornerFrame(canvas, boardScale)
            } else {
                canvas.save()
                canvas.translate(selectionTranslateX, selectionTranslateY)
                canvas.rotate(selectionRotation, selectionCenterX, selectionCenterY)
                canvas.scale(selectionScale, selectionScale, selectionCenterX, selectionCenterY)
                selectedThirdPixels?.let { canvas.drawBitmap(it, selectionPixelBounds.left, selectionPixelBounds.top, selectionBitmapPaint) }
                selectedBackgroundPixels?.let { canvas.drawBitmap(it, selectionPixelBounds.left, selectionPixelBounds.top, selectionBitmapPaint) }
                selectedPixels?.let { canvas.drawBitmap(it, selectionPixelBounds.left, selectionPixelBounds.top, selectionBitmapPaint) }
                canvas.drawRect(selectionPixelBounds, selectionOutlinePaint)
                canvas.restore()
            }
        } else if (hasSelection()) {
            canvas.save()
            canvas.translate(selectionTranslateX, selectionTranslateY)
            canvas.rotate(selectionRotation, selectionCenterX, selectionCenterY)
            canvas.scale(selectionScale, selectionScale, selectionCenterX, selectionCenterY)
            selectedStrokes.forEach { drawStroke(canvas, it) }
            val bounds = selectionBounds()
            canvas.drawRect(bounds, selectionOutlinePaint)
            canvas.restore()
        }
        if (lassoEnabled && lassoPoints.size > 1) {
            lassoPath.reset()
            lassoPath.moveTo(lassoPoints[0].x, lassoPoints[0].y)
            for (i in 1 until lassoPoints.size) lassoPath.lineTo(lassoPoints[i].x, lassoPoints[i].y)
            canvas.drawPath(lassoPath, lassoPaint)
        }
        canvas.restoreToCount(layer)
        canvas.restore()
    }

    fun startLassoSelection() {
        cancelSelection()
        lassoEnabled = true
        onLassoStateChanged?.invoke(true)
        lassoPoints.clear()
        selectedStrokes.clear()
        selectedPixels?.recycle(); selectedPixels = null
        selectedBackgroundPixels?.recycle(); selectedBackgroundPixels = null
        selectedThirdPixels?.recycle(); selectedThirdPixels = null
        selectionOriginals.clear()
        selectionFrameBackup = null
        selectionParts.clear()
        selectionTranslateX = 0f
        selectionTranslateY = 0f
        selectionRotation = 0f
        selectionScale = 1f
        invalidate()
    }

    fun hasSelection(): Boolean = selectedPixels != null || selectedBackgroundPixels != null || selectedThirdPixels != null || selectedStrokes.isNotEmpty()

    fun confirmSelection(copySource: Boolean = false) {
        if (selectedPixels != null || selectedBackgroundPixels != null || selectedThirdPixels != null) {
            val baseCorners = selectionBaseCorners()
            val warpCorners = selectionWarpCorners ?: baseCorners
            val warpChanged = warpCorners.indices.any { index ->
                kotlin.math.abs(warpCorners[index].x - baseCorners[index].x) > 0.01f ||
                    kotlin.math.abs(warpCorners[index].y - baseCorners[index].y) > 0.01f
            }
            val transformChanged = warpChanged || kotlin.math.abs(selectionTranslateX) > 0.01f ||
                kotlin.math.abs(selectionTranslateY) > 0.01f ||
                kotlin.math.abs(selectionRotation) > 0.01f ||
                kotlin.math.abs(selectionScale - 1f) > 0.001f
            val selectionMatrix = selectionBitmapMatrix()
            fun applyLayerSelection(selection: Bitmap?, target: Bitmap?) {
                if (selection == null || target == null) return
                val targetCanvas = Canvas(target)
                if (copySource) {
                    val restorePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
                    targetCanvas.save()
                    selectionRestorePath?.let { targetCanvas.clipPath(it) }
                    targetCanvas.drawBitmap(selection, selectionPixelBounds.left, selectionPixelBounds.top, restorePaint)
                    targetCanvas.restore()
                    restorePaint.xfermode = null
                }
                if (!copySource || transformChanged) {
                    if (selectionMatrix != null) {
                        targetCanvas.drawBitmap(selection, selectionMatrix,
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    } else {
                        targetCanvas.drawBitmap(selection, selectionPixelBounds.left, selectionPixelBounds.top,
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    }
                }
                if (!selection.isRecycled) selection.recycle()
            }
            applyLayerSelection(selectedThirdPixels, if (selectedThirdPixels != null) thirdBitmapFor(frame, true) else null)
            applyLayerSelection(selectedBackgroundPixels, if (selectedBackgroundPixels != null) backgroundBitmapFor(frame, true) else null)
            applyLayerSelection(selectedPixels, if (selectedPixels != null) bitmapFor(frame) else null)
            selectedPixels = null
            selectedBackgroundPixels = null
            selectedThirdPixels = null
            resetPixelSelectionTransform()
            invalidate(); onChanged?.invoke(); onHistoryAction?.invoke()
            return
        }
        if (selectedStrokes.isEmpty()) {
            lassoEnabled = false
            onLassoStateChanged?.invoke(false)
            lassoPoints.clear()
            invalidate()
            return
        }
        selectedStrokes.forEach { stroke ->
            stroke.points.forEach { point ->
                val x = point.x - selectionCenterX
                val y = point.y - selectionCenterY
                val scaledX = x * selectionScale
                val scaledY = y * selectionScale
                val radians = Math.toRadians(selectionRotation.toDouble())
                val cos = kotlin.math.cos(radians).toFloat()
                val sin = kotlin.math.sin(radians).toFloat()
                point.x = selectionCenterX + scaledX * cos - scaledY * sin + selectionTranslateX
                point.y = selectionCenterY + scaledX * sin + scaledY * cos + selectionTranslateY
            }
            if (selectionScale != 1f) {
                for (i in stroke.widths.indices) stroke.widths[i] = (stroke.widths[i] * selectionScale).coerceAtLeast(0.5f)
            }
        }
        if (selectionParts.isNotEmpty()) {
            frames[frame] = selectionParts.map { it.second }.toMutableList()
        }
        selectedStrokes.clear()
        selectionOriginals.clear()
        selectionFrameBackup = null
        selectionParts.clear()
        lassoPoints.clear()
        lassoEnabled = false
        onLassoStateChanged?.invoke(false)
        selectionTranslateX = 0f
        selectionTranslateY = 0f
        selectionRotation = 0f
        selectionScale = 1f
        invalidate()
        onChanged?.invoke()
        onHistoryAction?.invoke()
    }

    fun cancelSelection() {
        fun restoreLayerSelection(selection: Bitmap?, target: Bitmap?) {
            if (selection == null) return
            if (target != null) {
                val restorePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
                val targetCanvas = Canvas(target)
                targetCanvas.save()
                selectionRestorePath?.let { targetCanvas.clipPath(it) }
                targetCanvas.drawBitmap(selection, selectionPixelBounds.left, selectionPixelBounds.top, restorePaint)
                targetCanvas.restore()
                restorePaint.xfermode = null
            }
            if (!selection.isRecycled) selection.recycle()
        }
        restoreLayerSelection(selectedThirdPixels, if (selectedThirdPixels != null) thirdBitmapFor(frame, true) else null)
        restoreLayerSelection(selectedBackgroundPixels, if (selectedBackgroundPixels != null) backgroundBitmapFor(frame, true) else null)
        restoreLayerSelection(selectedPixels, if (selectedPixels != null) bitmapFor(frame) else null)
        selectedPixels = null
        selectedBackgroundPixels = null
        selectedThirdPixels = null
        resetPixelSelectionTransform()
        selectionFrameBackup?.let { backup -> frames[frame] = cloneStrokes(backup) }
        selectedStrokes.clear()
        selectionOriginals.clear()
        selectionFrameBackup = null
        selectionParts.clear()
        lassoPoints.clear()
        lassoEnabled = false
        onLassoStateChanged?.invoke(false)
        selectionTranslateX = 0f
        selectionTranslateY = 0f
        selectionRotation = 0f
        selectionScale = 1f
        invalidate()
    }

    private fun resetPixelSelectionTransform() {
        selectionTranslateX = 0f; selectionTranslateY = 0f; selectionRotation = 0f; selectionScale = 1f
        selectionPixelBounds = RectF()
        selectionRestorePath = null
        selectionWarpCorners = null
        activeSelectionCorner = -1
    }

    private fun selectionBaseCorners(): Array<PointF> = arrayOf(
        PointF(selectionPixelBounds.left, selectionPixelBounds.top),
        PointF(selectionPixelBounds.right, selectionPixelBounds.top),
        PointF(selectionPixelBounds.right, selectionPixelBounds.bottom),
        PointF(selectionPixelBounds.left, selectionPixelBounds.bottom)
    )

    private fun selectionAffinePoint(point: PointF): PointF {
        val radians = Math.toRadians(selectionRotation.toDouble())
        val cosine = kotlin.math.cos(radians).toFloat()
        val sine = kotlin.math.sin(radians).toFloat()
        val x = (point.x - selectionCenterX) * selectionScale
        val y = (point.y - selectionCenterY) * selectionScale
        return PointF(
            selectionCenterX + x * cosine - y * sine + selectionTranslateX,
            selectionCenterY + x * sine + y * cosine + selectionTranslateY
        )
    }

    private fun selectionInverseAffinePoint(point: PointF): PointF {
        val scale = selectionScale.coerceAtLeast(0.0001f)
        val radians = Math.toRadians(-selectionRotation.toDouble())
        val cosine = kotlin.math.cos(radians).toFloat()
        val sine = kotlin.math.sin(radians).toFloat()
        val x = (point.x - selectionCenterX - selectionTranslateX) / scale
        val y = (point.y - selectionCenterY - selectionTranslateY) / scale
        return PointF(selectionCenterX + x * cosine - y * sine, selectionCenterY + x * sine + y * cosine)
    }

    private fun selectionDisplayCorners(): Array<PointF> =
        (selectionWarpCorners ?: selectionBaseCorners()).map { selectionAffinePoint(it) }.toTypedArray()

    private fun selectionBitmapMatrix(): Matrix? {
        val width = selectionPixelBounds.width()
        val height = selectionPixelBounds.height()
        if (width <= 0f || height <= 0f) return null
        val corners = selectionDisplayCorners()
        val source = floatArrayOf(0f, 0f, width, 0f, width, height, 0f, height)
        val destination = FloatArray(8)
        corners.forEachIndexed { index, point ->
            destination[index * 2] = point.x
            destination[index * 2 + 1] = point.y
        }
        return selectionWarpMatrix.takeIf { it.setPolyToPoly(source, 0, destination, 0, 4) }
    }

    private fun drawSelectionCornerFrame(canvas: Canvas, boardScale: Float) {
        val corners = selectionDisplayCorners()
        selectionOutlinePath.reset()
        selectionOutlinePath.moveTo(corners[0].x, corners[0].y)
        for (index in 1 until corners.size) selectionOutlinePath.lineTo(corners[index].x, corners[index].y)
        selectionOutlinePath.close()
        canvas.drawPath(selectionOutlinePath, selectionOutlinePaint)
        val radius = (9f * resources.displayMetrics.density * 120f / (boardScale * viewportScale)).coerceIn(7f, 64f)
        corners.forEach { point ->
            canvas.drawCircle(point.x, point.y, radius, selectionHandlePaint)
            canvas.drawCircle(point.x, point.y, radius, selectionHandleBorderPaint)
        }
    }

    private fun hitSelectionCorner(point: PointF, boardScale: Float): Int {
        if (selectedPixels == null && selectedBackgroundPixels == null && selectedThirdPixels == null) return -1
        val radius = (22f * resources.displayMetrics.density * 120f / (boardScale * viewportScale)).coerceIn(16f, 100f)
        val radiusSquared = radius * radius
        val corners = selectionDisplayCorners()
        var closest = -1
        var closestDistance = Float.MAX_VALUE
        corners.forEachIndexed { index, corner ->
            val dx = corner.x - point.x
            val dy = corner.y - point.y
            val distance = dx * dx + dy * dy
            if (distance < closestDistance) { closestDistance = distance; closest = index }
        }
        return closest.takeIf { it >= 0 && closestDistance <= radiusSquared } ?: -1
    }

    private fun selectionBounds(): RectF {
        val pts = selectedStrokes.flatMap { it.points }
        if (pts.isEmpty()) return RectF()
        val left = pts.minOf { it.x }; val right = pts.maxOf { it.x }
        val top = pts.minOf { it.y }; val bottom = pts.maxOf { it.y }
        return RectF(left, top, right, bottom)
    }

    private fun pointInPolygon(point: PointF, polygon: List<PointF>): Boolean {
        var inside = false
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val a = polygon[i]; val b = polygon[j]
            if (((a.y > point.y) != (b.y > point.y)) &&
                (point.x < (b.x - a.x) * (point.y - a.y) / ((b.y - a.y).takeIf { it != 0f } ?: 0.0001f) + a.x)) inside = !inside
            j = i
        }
        return inside
    }

    private fun finishLasso() {
        lassoEnabled = false
        onLassoStateChanged?.invoke(false)
        if (lassoPoints.size < 3) { lassoPoints.clear(); releaseInProgressSurface(); invalidate(); return }
        bakeLegacyFrame(frame)
        val foregroundSource = bitmapFor(frame)
        val backgroundSource = backgroundBitmapFor(frame, false)
        val thirdSource = thirdBitmapFor(frame, false)
        val bounds = RectF(
            (lassoPoints.minOf { it.x } - 2f).coerceAtLeast(0f),
            (lassoPoints.minOf { it.y } - 2f).coerceAtLeast(0f),
            (lassoPoints.maxOf { it.x } + 2f).coerceAtMost(1920f),
            (lassoPoints.maxOf { it.y } + 2f).coerceAtMost(1080f)
        )
        val left = bounds.left.toInt(); val top = bounds.top.toInt()
        val right = bounds.right.toInt(); val bottom = bounds.bottom.toInt()
        if (right <= left || bottom <= top) { lassoPoints.clear(); releaseInProgressSurface(); invalidate(); return }
        releaseInProgressSurface()
        val maskPath = Path().apply {
            moveTo(lassoPoints[0].x-left, lassoPoints[0].y-top)
            for (i in 1 until lassoPoints.size) lineTo(lassoPoints[i].x-left, lassoPoints[i].y-top)
            close()
        }
        fun extractLayer(source: Bitmap?): Bitmap? {
            if (source == null) return null
            val crop = Bitmap.createBitmap(right-left, bottom-top, Bitmap.Config.ARGB_8888)
            val cropCanvas = Canvas(crop)
            cropCanvas.save()
            cropCanvas.clipPath(maskPath)
            cropCanvas.drawBitmap(source, -left.toFloat(), -top.toFloat(),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            cropCanvas.restore()
            if (!selectionHasPixels(crop)) { crop.recycle(); return null }
            return crop
        }
        val foregroundSelection = extractLayer(foregroundSource)
        val backgroundSelection = extractLayer(backgroundSource)
        val thirdSelection = extractLayer(thirdSource)
        if (foregroundSelection == null && backgroundSelection == null && thirdSelection == null) {
            lassoPoints.clear(); releaseInProgressSurface(); invalidate(); return
        }
        val absoluteMaskPath = Path().apply {
            moveTo(lassoPoints[0].x, lassoPoints[0].y)
            for (i in 1 until lassoPoints.size) lineTo(lassoPoints[i].x, lassoPoints[i].y)
            close()
        }
        selectionRestorePath = Path(absoluteMaskPath)
        fun clearSelectedArea(source: Bitmap?) {
            if (source == null) return
            val eraseCanvas = Canvas(source)
            eraseCanvas.save()
            eraseCanvas.clipPath(absoluteMaskPath)
            eraseCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            eraseCanvas.restore()
        }
        clearSelectedArea(foregroundSource)
        clearSelectedArea(backgroundSource)
        clearSelectedArea(thirdSource)
        selectedPixels = foregroundSelection
        selectedBackgroundPixels = backgroundSelection
        selectedThirdPixels = thirdSelection
        releaseInProgressSurface()
        selectionPixelBounds = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        selectionCenterX = selectionPixelBounds.centerX(); selectionCenterY = selectionPixelBounds.centerY()
        selectionWarpCorners = selectionBaseCorners()
        activeSelectionCorner = -1
        selectionTranslateX = 0f; selectionTranslateY = 0f; selectionRotation = 0f; selectionScale = 1f
        lassoPoints.clear()
        invalidate()
    }

    private fun selectionHasPixels(bitmap: Bitmap): Boolean {
        // A full-size IntArray can allocate another 8 MB for a 1920x1080
        // selection. Scan one row at a time to keep temporary memory bounded.
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (pixel in row) if (Color.alpha(pixel) != 0) return true
        }
        return false
    }

    private fun viewToDrawingPoint(
        viewX: Float,
        viewY: Float,
        left: Float,
        top: Float,
        boardScale: Float
    ): PointF {
        val dx = (viewX - width / 2f - viewportPanX) / viewportScale
        val dy = (viewY - height / 2f - viewportPanY) / viewportScale
        val radians = Math.toRadians(viewportRotation.toDouble())
        val cos = kotlin.math.cos(radians).toFloat()
        val sin = kotlin.math.sin(radians).toFloat()
        val unrotatedX = cos * dx + sin * dy + width / 2f
        val unrotatedY = -sin * dx + cos * dy + height / 2f
        return PointF(
            ((unrotatedX - left) / boardScale) * 120f,
            ((unrotatedY - top) / boardScale) * 120f
        )
    }

    private fun updateTwoFingerTransform(event: MotionEvent) {
        if (event.pointerCount < 2) return
        val x1 = event.getX(0)
        val y1 = event.getY(0)
        val x2 = event.getX(1)
        val y2 = event.getY(1)
        val midX = (x1 + x2) / 2f
        val midY = (y1 + y2) / 2f
        val dx = x2 - x1
        val dy = y2 - y1
        val span = kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
        val angle = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()

        if (previousSpan > 0f) {
            val oldScale = viewportScale
            val oldRotation = viewportRotation
            val oldPanX = viewportPanX
            val oldPanY = viewportPanY
            val nextScale = (oldScale * (span / previousSpan)).coerceIn(0.25f, 6f)
            var angleDelta = angle - previousAngle
            while (angleDelta > 180f) angleDelta -= 360f
            while (angleDelta < -180f) angleDelta += 360f
            val nextRotation = oldRotation + angleDelta
            val oldRadians = Math.toRadians(oldRotation.toDouble())
            val oldCos = kotlin.math.cos(oldRadians).toFloat()
            val oldSin = kotlin.math.sin(oldRadians).toFloat()
            val oldLocalX = (previousMidX - width / 2f - oldPanX) / oldScale
            val oldLocalY = (previousMidY - height / 2f - oldPanY) / oldScale
            val anchorX = width / 2f + oldCos * oldLocalX + oldSin * oldLocalY
            val anchorY = height / 2f - oldSin * oldLocalX + oldCos * oldLocalY
            val nextRadians = Math.toRadians(nextRotation.toDouble())
            val nextCos = kotlin.math.cos(nextRadians).toFloat()
            val nextSin = kotlin.math.sin(nextRadians).toFloat()
            val relativeX = anchorX - width / 2f
            val relativeY = anchorY - height / 2f
            viewportScale = nextScale
            viewportRotation = nextRotation
            viewportPanX = midX - width / 2f - nextScale * (nextCos * relativeX - nextSin * relativeY)
            viewportPanY = midY - height / 2f - nextScale * (nextSin * relativeX + nextCos * relativeY)
            invalidate()
        }
        previousSpan = span
        previousAngle = angle
        previousMidX = midX
        previousMidY = midY
    }

    fun resetViewport() {
        viewportScale = 1f
        viewportRotation = 0f
        viewportPanX = 0f
        viewportPanY = 0f
        invalidate()
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        if (stroke.points.isEmpty()) return
        if (stroke.erase) {
            drawStrokeRaw(canvas, stroke)
            return
        }
        val alpha = Color.alpha(stroke.color)
        if (alpha >= 255) {
            drawStrokeRaw(canvas, stroke)
            return
        }
        // Render all connected samples opaque into one temporary layer, then apply
        // the requested transparency once to the completed stroke. This prevents
        // joins and dense samples from becoming darker/greyer than the chosen color.
        val opaqueStroke = stroke.copy(color = Color.rgb(
            Color.red(stroke.color), Color.green(stroke.color), Color.blue(stroke.color)
        ))
        val padding = (stroke.widths.maxOrNull() ?: 4f) * 2f + 4f
        val layerBounds = RectF(
            (stroke.points.minOf { it.x } - padding).coerceAtLeast(0f),
            (stroke.points.minOf { it.y } - padding).coerceAtLeast(0f),
            (stroke.points.maxOf { it.x } + padding).coerceAtMost(1920f),
            (stroke.points.maxOf { it.y } + padding).coerceAtMost(1080f)
        )
        val alphaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.alpha = alpha }
        // The compositing paint belongs to saveLayer; restoreToCount only accepts
        // the save count. Alpha is applied once to the completed stroke layer.
        val layer = canvas.saveLayer(layerBounds, alphaPaint)
        drawStrokeRaw(canvas, opaqueStroke)
        canvas.restoreToCount(layer)
    }

    private fun drawStrokeRaw(canvas: Canvas, stroke: Stroke) {
        if (stroke.points.isEmpty()) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = stroke.color
            isDither = true
            if (stroke.erase) xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        }
        val fillPaint = Paint(paint).apply { style = Paint.Style.FILL }
        val baseWidth = (stroke.widths.firstOrNull() ?: 4f).coerceAtLeast(0.5f) * 2f
        if (stroke.points.size == 1) {
            val point = stroke.points[0]
            canvas.drawCircle(point.x, point.y, baseWidth / 2f, fillPaint)
            return
        }

        // Build a smoothed centerline through midpoint quadratic segments.
        val smoothed = Path().apply {
            moveTo(stroke.points.first().x, stroke.points.first().y)
            for (i in 1 until stroke.points.lastIndex) {
                val currentPoint = stroke.points[i]
                val nextPoint = stroke.points[i + 1]
                val midX = (currentPoint.x + nextPoint.x) * 0.5f
                val midY = (currentPoint.y + nextPoint.y) * 0.5f
                quadTo(currentPoint.x, currentPoint.y, midX, midY)
            }
            val last = stroke.points.last()
            lineTo(last.x, last.y)
        }

        // Resample the smoothed centerline at a fixed spatial interval. The old
        // implementation capped every stroke at 420 samples and spaced those
        // samples farther apart as the stroke grew, which produced visible angular
        // corners on long strokes. A fixed interval keeps curvature resolution
        // independent of total stroke length.
        val measure = PathMeasure(smoothed, false)
        val length = measure.length
        if (!length.isFinite() || length <= 0.001f) {
            val point = stroke.points.last()
            canvas.drawCircle(point.x, point.y, baseWidth * 0.5f, fillPaint)
            return
        }

        // Width samples are associated with input positions, which are not
        // guaranteed to be evenly spaced. Build cumulative input distance so
        // pressure is interpolated by travelled distance rather than point index.
        val cumulativeInputDistance = FloatArray(stroke.points.size)
        for (i in 1 until stroke.points.size) {
            val a = stroke.points[i - 1]
            val b = stroke.points[i]
            val segmentLength = kotlin.math.hypot(
                (b.x - a.x).toDouble(), (b.y - a.y).toDouble()
            ).toFloat()
            cumulativeInputDistance[i] = cumulativeInputDistance[i - 1] + segmentLength
        }
        val inputLength = cumulativeInputDistance.last().coerceAtLeast(0.001f)

        fun widthAtPathDistance(pathDistance: Float): Float {
            val targetDistance = (pathDistance / length).coerceIn(0f, 1f) * inputLength
            var low = 0
            var high = cumulativeInputDistance.lastIndex
            while (low < high) {
                val mid = (low + high) ushr 1
                if (cumulativeInputDistance[mid] < targetDistance) low = mid + 1 else high = mid
            }
            val upper = low.coerceIn(0, stroke.points.lastIndex)
            val lower = (upper - 1).coerceAtLeast(0)
            val span = cumulativeInputDistance[upper] - cumulativeInputDistance[lower]
            val fraction = if (span > 0.0001f) {
                ((targetDistance - cumulativeInputDistance[lower]) / span).coerceIn(0f, 1f)
            } else 0f
            val w0 = stroke.widths.getOrElse(lower) { 4f }
            val w1 = stroke.widths.getOrElse(upper) { w0 }
            return (w0 + (w1 - w0) * fraction).coerceAtLeast(0.5f) * 2f
        }

        // 2 drawing units between render samples gives smooth curves even on
        // very long strokes. There is deliberately no fixed 420-point ceiling.
        val sampleCount = kotlin.math.ceil(length / 2f).toInt().coerceAtLeast(1)
        val position = FloatArray(2)
        val tangent = FloatArray(2)
        var previousPoint: PointF? = null
        var previousWidth = widthAtPathDistance(0f)
        for (sample in 0..sampleCount) {
            val distance = if (sample == sampleCount) length else length * sample / sampleCount
            if (!measure.getPosTan(distance, position, tangent)) continue
            val point = PointF(position[0], position[1])
            val width = widthAtPathDistance(distance)
            val previous = previousPoint
            if (previous != null) {
                paint.strokeWidth = (previousWidth + width) * 0.5f
                canvas.drawLine(previous.x, previous.y, point.x, point.y, paint)
            } else {
                fillPaint.strokeWidth = width
                canvas.drawCircle(point.x, point.y, width * 0.5f, fillPaint)
            }
            previousPoint = point
            previousWidth = width
        }
        previousPoint?.let { canvas.drawCircle(it.x, it.y, previousWidth * 0.5f, fillPaint) }
    }

    private fun isStylusTool(toolType: Int): Boolean =
        toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

    private fun beginStylusStroke(
        event: MotionEvent,
        pointerIndex: Int,
        left: Float,
        top: Float,
        boardScale: Float
    ): Boolean {
        if (pointerIndex !in 0 until event.pointerCount || !isStylusTool(event.getToolType(pointerIndex))) return false
        val point = viewToDrawingPoint(event.getX(pointerIndex), event.getY(pointerIndex), left, top, boardScale)
        // Permite iniciar el trazo fuera del área visible del lienzo. El bitmap
        // recorta naturalmente los píxeles externos y el segmento aparece al entrar.

        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(event)
        parent?.requestDisallowInterceptTouchEvent(true)
        activeStylusPointerId = event.getPointerId(pointerIndex)

        val eraseStroke = eraser || backgroundEraser || thirdEraser || event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_ERASER
        inProgressThirdLayer = thirdPencil || thirdEraser
        inProgressBackground = backgroundPencil || backgroundEraser
        val activeSettings = activeSettings()
        if (!eraseStroke) onColorUsed?.invoke(activeSettings.color)
        val strokeColor = Color.argb(
            activeSettings.opacity,
            Color.red(activeSettings.color),
            Color.green(activeSettings.color),
            Color.blue(activeSettings.color)
        )
        val pressure = event.getPressure(pointerIndex).coerceIn(0.05f, 1f)
        val initialWidth = if (pressureSensitivity) {
            activeSettings.size * (0.18f + pressure * pressure * 1.12f)
        } else activeSettings.size
        val stroke = Stroke(mutableListOf(point), mutableListOf(initialWidth), strokeColor, eraseStroke)
        val activeLayer = if (inProgressThirdLayer) 2 else if (inProgressBackground) 1 else 0
        // The single active alpha mask constrains strokes from all three pencil layers.
        inProgressSelectionMask = pixelSelectionMasks.values.firstOrNull()
        current = stroke
        beginInProgressStroke(point, initialWidth, stroke)
        applyInProgressSelectionMask()
        invalidate()
        return true
    }

    fun isStrokeInProgress(): Boolean = current != null

    private fun finishStylusStroke() {
        val completed = current
        if (completed != null) {
            val targetLayer = if (inProgressThirdLayer) 2 else if (inProgressBackground) 1 else 0
            val targetBitmap = when (targetLayer) { 2 -> thirdBitmapFor(frame, true)!!; 1 -> backgroundBitmapFor(frame, true)!!; else -> bitmapFor(frame) }
            // Keep the exact pixels before and after the committed stroke.
            // The two small regions are compressed asynchronously off the UI thread.
            val bounds = inProgressBounds
            if (bounds != null) {
                val left = kotlin.math.floor(bounds.left).toInt().coerceIn(0, targetBitmap.width)
                val top = kotlin.math.floor(bounds.top).toInt().coerceIn(0, targetBitmap.height)
                val right = kotlin.math.ceil(bounds.right).toInt().coerceIn(0, targetBitmap.width)
                val bottom = kotlin.math.ceil(bounds.bottom).toInt().coerceIn(0, targetBitmap.height)
                if (right > left && bottom > top) {
                    val patchWidth = right - left
                    val patchHeight = bottom - top
                    val beforeBitmap = Bitmap.createBitmap(targetBitmap, left, top, patchWidth, patchHeight)
                    try {
                        commitInProgressBitmap(targetBitmap)
                        val afterBitmap = Bitmap.createBitmap(targetBitmap, left, top, patchWidth, patchHeight)
                        val historyPatch = StrokeHistoryPatch(
                            frame, targetLayer, left, top, beforeBitmap, afterBitmap
                        )
                        val callback = onStrokeCommitted
                        if (callback != null) callback(historyPatch) else {
                            beforeBitmap.recycle()
                            afterBitmap.recycle()
                        }
                    } catch (error: Exception) {
                        if (!beforeBitmap.isRecycled) beforeBitmap.recycle()
                        throw error
                    }
                } else {
                    commitInProgressBitmap(targetBitmap)
                }
            } else {
                commitInProgressBitmap(targetBitmap)
            }
            clearInProgressDirtyRegion()
            frames.remove(frame)
        }
        current = null
        inProgressBackground = false
        activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
        invalidate()
        parent?.requestDisallowInterceptTouchEvent(false)
        if (completed != null) onChanged?.invoke()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (playbackPreviewActive) return true
        val actionIndex = event.actionIndex.coerceIn(0, event.pointerCount - 1)
        val actionTool = event.getToolType(actionIndex)
        // Never assume pointer index 0 is the S Pen. Android can reorder pointer indices
        // between events; the pointer ID is the stable identity for the active stylus.
        val stylusPointerIndex = (0 until event.pointerCount).firstOrNull {
            isStylusTool(event.getToolType(it))
        } ?: -1
        val hasStylusPointer = stylusPointerIndex >= 0

        val boardScale = min((width * 0.94f) / 16f, (height * 0.90f) / 9f)
        val boardW = 16f * boardScale
        val boardH = 9f * boardScale
        val left = (width - boardW) / 2f
        val top = (height - boardH) / 2f

        if (referenceTransformActive) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    referenceTransformLastX = event.x; referenceTransformLastY = event.y
                    referenceTransformLastSpan = 0f
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2) {
                        val p0 = viewToDrawingPoint(event.getX(0), event.getY(0), left, top, boardScale)
                        val p1 = viewToDrawingPoint(event.getX(1), event.getY(1), left, top, boardScale)
                        val cx = (p0.x+p1.x)/2f; val cy = (p0.y+p1.y)/2f
                        val dx = p1.x-p0.x; val dy = p1.y-p0.y
                        val span = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val angle = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
                        if (referenceTransformLastSpan > 0f && span > 0f) {
                            referenceImageTransformScaleByFrame[frame] = ((referenceImageTransformScaleByFrame[frame] ?: 1f)*span/referenceTransformLastSpan).coerceIn(0.1f,8f)
                            var da = angle-referenceTransformLastAngle
                            while (da > 180f) da -= 360f
                            while (da < -180f) da += 360f
                            referenceImageTransformRotationByFrame[frame] = (referenceImageTransformRotationByFrame[frame] ?: 0f)+da
                            referenceImageTransformXByFrame[frame] = (referenceImageTransformXByFrame[frame] ?: 0f)+cx-referenceTransformLastX
                            referenceImageTransformYByFrame[frame] = (referenceImageTransformYByFrame[frame] ?: 0f)+cy-referenceTransformLastY
                        }
                        referenceTransformLastX=cx; referenceTransformLastY=cy
                        referenceTransformLastSpan=span; referenceTransformLastAngle=angle
                    } else if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        val point=viewToDrawingPoint(event.x,event.y,left,top,boardScale)
                        val prev=viewToDrawingPoint(referenceTransformLastX,referenceTransformLastY,left,top,boardScale)
                        referenceImageTransformXByFrame[frame]=(referenceImageTransformXByFrame[frame] ?: 0f)+point.x-prev.x
                        referenceImageTransformYByFrame[frame]=(referenceImageTransformYByFrame[frame] ?: 0f)+point.y-prev.y
                        referenceTransformLastX=event.x; referenceTransformLastY=event.y
                    }
                    invalidate(); return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    referenceTransformLastSpan=0f
                    val remaining=if(event.actionIndex==0) 1 else 0
                    if(remaining<event.pointerCount){referenceTransformLastX=event.getX(remaining);referenceTransformLastY=event.getY(remaining)}
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    referenceTransformLastSpan=0f
                    parent?.requestDisallowInterceptTouchEvent(false); return true
                }
            }
            return true
        }

        if (eyedropperTouchInProgress) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                eyedropperTouchInProgress = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }

        if (eyedropperActive) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val point = viewToDrawingPoint(event.x, event.y, left, top, boardScale)
                    if (pickColorAt(point)) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> return true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_CANCEL && current != null) {
            finishStylusStroke()
            return true
        }

        if (lassoEnabled || hasSelection()) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (lassoEnabled) {
                        lassoPoints.clear()
                        lassoPoints.add(viewToDrawingPoint(event.x, event.y, left, top, boardScale))
                    } else {
                        selectionLastX = event.x; selectionLastY = event.y
                        selectionLastSpan = 0f
                        activeSelectionCorner = hitSelectionCorner(
                            viewToDrawingPoint(event.x, event.y, left, top, boardScale), boardScale
                        )
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (hasSelection() && event.pointerCount >= 2) {
                        val p0 = viewToDrawingPoint(event.getX(0), event.getY(0), left, top, boardScale)
                        val p1 = viewToDrawingPoint(event.getX(1), event.getY(1), left, top, boardScale)
                        selectionLastX = (p0.x + p1.x) / 2f
                        selectionLastY = (p0.y + p1.y) / 2f
                        selectionLastSpan = kotlin.math.hypot((p1.x-p0.x).toDouble(), (p1.y-p0.y).toDouble()).toFloat()
                        selectionLastAngle = Math.toDegrees(kotlin.math.atan2((p1.y-p0.y).toDouble(), (p1.x-p0.x).toDouble())).toFloat()
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (lassoEnabled) {
                        val point = viewToDrawingPoint(event.x, event.y, left, top, boardScale)
                        val last = lassoPoints.lastOrNull()
                        if ((last == null || kotlin.math.hypot((point.x-last.x).toDouble(), (point.y-last.y).toDouble()) >= 3.5) && lassoPoints.size < 1800) {
                            lassoPoints.add(point)
                        }
                    } else if (hasSelection() && activeSelectionCorner >= 0 && event.pointerCount == 1) {
                        val point = viewToDrawingPoint(event.x, event.y, left, top, boardScale)
                        val basePoint = selectionInverseAffinePoint(point)
                        selectionWarpCorners?.get(activeSelectionCorner)?.set(basePoint.x, basePoint.y)
                    } else if (hasSelection() && event.pointerCount >= 2) {
                        val p0 = viewToDrawingPoint(event.getX(0), event.getY(0), left, top, boardScale)
                        val p1 = viewToDrawingPoint(event.getX(1), event.getY(1), left, top, boardScale)
                        val cx = (p0.x+p1.x)/2f; val cy = (p0.y+p1.y)/2f
                        val span = kotlin.math.hypot((p1.x-p0.x).toDouble(), (p1.y-p0.y).toDouble()).toFloat()
                        val angle = Math.toDegrees(kotlin.math.atan2((p1.y-p0.y).toDouble(), (p1.x-p0.x).toDouble())).toFloat()
                        selectionTranslateX += cx-selectionLastX; selectionTranslateY += cy-selectionLastY
                        if (selectionLastSpan > 0f && span > 0f) selectionScale = (selectionScale * span/selectionLastSpan).coerceIn(0.1f, 8f)
                        var da = angle-selectionLastAngle
                        while (da > 180f) da -= 360f
                        while (da < -180f) da += 360f
                        selectionRotation += da
                        selectionLastX = cx; selectionLastY = cy; selectionLastSpan = span; selectionLastAngle = angle
                    } else if (hasSelection()) {
                        val point = viewToDrawingPoint(event.x, event.y, left, top, boardScale)
                        val previous = viewToDrawingPoint(selectionLastX, selectionLastY, left, top, boardScale)
                        selectionTranslateX += point.x-previous.x
                        selectionTranslateY += point.y-previous.y
                        selectionLastX = event.x; selectionLastY = event.y
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (lassoEnabled) finishLasso()
                    activeSelectionCorner = -1
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (lassoEnabled) {
                        lassoEnabled = false
                        lassoPoints.clear()
                        releaseInProgressSurface()
                        onLassoStateChanged?.invoke(false)
                        invalidate()
                    }
                    activeSelectionCorner = -1
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }

        if (!hasStylusPointer) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    current = null
                    lastFingerX = event.x
                    lastFingerY = event.y
                    fingerTapStartX = event.x
                    fingerTapStartY = event.y
                    fingerTapStartTime = SystemClock.uptimeMillis()
                    previousSpan = 0f
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        fingerTapStartTime = 0L
                        previousTapSide = 0
                        previousTapTime = 0L
                        twoFingerTapStartTime = SystemClock.uptimeMillis()
                        twoFingerTapStartX = (event.getX(0) + event.getX(1)) * 0.5f
                        twoFingerTapStartY = (event.getY(0) + event.getY(1)) * 0.5f
                        twoFingerTapCandidate = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        previousSpan = 0f
                        updateTwoFingerTransform(event)
                    } else {
                        twoFingerTapCandidate = false
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2) {
                        if (twoFingerTapCandidate) {
                            val cx = (event.getX(0) + event.getX(1)) * 0.5f
                            val cy = (event.getY(0) + event.getY(1)) * 0.5f
                            val limit = 18f * resources.displayMetrics.density
                            if (kotlin.math.hypot((cx-twoFingerTapStartX).toDouble(), (cy-twoFingerTapStartY).toDouble()) > limit) {
                                twoFingerTapCandidate = false
                            }
                        }
                        updateTwoFingerTransform(event)
                    } else {
                        val panDeltaX = event.x - lastFingerX
                        val panDeltaY = event.y - lastFingerY
                        viewportPanX += panDeltaX
                        viewportPanY += panDeltaY
                        lastFingerX = event.x
                        lastFingerY = event.y
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.pointerCount == 2 && twoFingerTapCandidate) {
                        val elapsed = SystemClock.uptimeMillis() - twoFingerTapStartTime
                        val remainingIndex = if (event.actionIndex == 0) 1 else 0
                        val rx = event.getX(remainingIndex)
                        val ry = event.getY(remainingIndex)
                        val limit = 18f * resources.displayMetrics.density
                        if (kotlin.math.hypot((rx-twoFingerTapStartX).toDouble(), (ry-twoFingerTapStartY).toDouble()) > limit || elapsed !in 1L..280L) {
                            twoFingerTapCandidate = false
                        }
                    } else if (event.pointerCount > 2) twoFingerTapCandidate = false
                    previousSpan = 0f
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    if (remaining < event.pointerCount) {
                        lastFingerX = event.getX(remaining)
                        lastFingerY = event.getY(remaining)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    previousSpan = 0f
                    if (twoFingerTapCandidate) {
                        val now = SystemClock.uptimeMillis()
                        val elapsed = now - twoFingerTapStartTime
                        val dx = event.x - twoFingerTapStartX
                        val dy = event.y - twoFingerTapStartY
                        val limit = 18f * resources.displayMetrics.density
                        if (elapsed in 1L..350L && kotlin.math.hypot(dx.toDouble(), dy.toDouble()) <= limit) {
                            if (previousTwoFingerTapTime > 0L && now - previousTwoFingerTapTime in 1L..450L) {
                                onFullscreenGesture?.invoke()
                                previousTwoFingerTapTime = 0L
                            } else previousTwoFingerTapTime = now
                        } else previousTwoFingerTapTime = 0L
                    }
                    twoFingerTapCandidate = false
                    val dx = event.x - fingerTapStartX
                    val dy = event.y - fingerTapStartY
                    val elapsed = SystemClock.uptimeMillis() - fingerTapStartTime
                    val isTap = abs(dx) <= 24f * resources.displayMetrics.density &&
                        abs(dy) <= 24f * resources.displayMetrics.density &&
                        elapsed in 1L..250L
                    if (isTap) {
                        val side = if (fingerTapStartX < width / 2f) -1 else 1
                        val now = SystemClock.uptimeMillis()
                        if (side == previousTapSide && now - previousTapTime in 1L..350L) {
                            if (side < 0) onUndoGesture?.invoke() else onRedoGesture?.invoke()
                            previousTapSide = 0
                            previousTapTime = 0L
                        } else {
                            previousTapSide = side
                            previousTapTime = now
                        }
                    } else {
                        previousTapSide = 0
                        previousTapTime = 0L
                    }
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    previousSpan = 0f
                    twoFingerTapCandidate = false
                    previousTwoFingerTapTime = 0L
                    previousTapSide = 0
                    previousTapTime = 0L
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (hasStylusPointer) beginStylusStroke(event, stylusPointerIndex, left, top, boardScale)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // The S Pen may be introduced after a finger/palm contact. Start it from
                // the action pointer, not from pointer index zero.
                if (isStylusTool(actionTool)) beginStylusStroke(event, actionIndex, left, top, boardScale)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = if (activeStylusPointerId != MotionEvent.INVALID_POINTER_ID) {
                    event.findPointerIndex(activeStylusPointerId)
                } else {
                    stylusPointerIndex
                }
                if (pointerIndex < 0 || !isStylusTool(event.getToolType(pointerIndex))) return true
                val stroke = current ?: return true

                fun appendSample(x: Float, y: Float, rawPressure: Float) {
                    val pressure = rawPressure.coerceIn(0.05f, 1f)
                    val point = viewToDrawingPoint(x, y, left, top, boardScale)
                    if (point.x in 0f..1920f && point.y in 0f..1080f) {
                        val prior = stroke.points.lastOrNull()
                        val distance = if (prior == null) 999f else kotlin.math.hypot(
                            (point.x - prior.x).toDouble(), (point.y - prior.y).toDouble()
                        ).toFloat()
                        if (distance >= 0.65f) {
                            val pressureFactor = if (pressureSensitivity) {
                                val curved = pressure * pressure
                                0.18f + curved * 1.12f
                            } else 1f
                            val nextWidth = (activeBrushSize() * pressureFactor).coerceAtLeast(0.5f)
                            stroke.points.add(point)
                            stroke.widths.add(nextWidth)
                            appendInProgressSample(point, nextWidth)
                        }
                    }
                }

                // MotionEvent batches are chronological: consume all earlier samples
                // before the current coordinates for this exact stylus pointer ID.
                for (history in 0 until event.historySize) {
                    appendSample(
                        event.getHistoricalX(pointerIndex, history),
                        event.getHistoricalY(pointerIndex, history),
                        event.getHistoricalPressure(pointerIndex, history)
                    )
                }
                appendSample(
                    event.getX(pointerIndex),
                    event.getY(pointerIndex),
                    event.getPressure(pointerIndex)
                )
                postInvalidateOnAnimation()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // A finger/palm leaving must not finish the pen stroke. Only finish when
                // the pointer being lifted is the active S Pen.
                if (isStylusTool(actionTool) &&
                    event.getPointerId(actionIndex) == activeStylusPointerId) {
                    finishStylusStroke()
                    // If a finger/palm remains on the screen, resume panning from its
                    // current location rather than from a stale pre-ink coordinate.
                    val remainingFinger = (0 until event.pointerCount).firstOrNull {
                        it != actionIndex && !isStylusTool(event.getToolType(it))
                    }
                    if (remainingFinger != null) {
                        lastFingerX = event.getX(remainingFinger)
                        lastFingerY = event.getY(remainingFinger)
                        previousSpan = 0f
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                finishStylusStroke()
                return true
            }
        }
        return true
    }

    private fun applyStoredPatchImage(patch: StoredStrokeHistoryPatch, file: File) {
        val target = when (patch.layer) { 2 -> thirdBitmapFor(patch.frame, true)!!; 1 -> backgroundBitmapFor(patch.frame, true)!!; else -> bitmapFor(patch.frame) }
        val image = BitmapFactory.decodeFile(file.absolutePath)
            ?: throw IllegalStateException("No se pudo recuperar un trazo del historial")
        val paint = Paint().apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
        }
        try {
            Canvas(target).drawBitmap(image, patch.left.toFloat(), patch.top.toFloat(), paint)
        } finally {
            paint.xfermode = null
            image.recycle()
        }
    }

    fun applyHistoryPatch(patch: StoredStrokeHistoryPatch, useAfter: Boolean) {
        applyStoredPatchImage(patch, if (useAfter) patch.afterFile else patch.beforeFile)
        if (patch.layer == 2) { if (patch.frame != frame) spillThirdFrameBitmap(patch.frame) }
        else if (patch.layer == 1) { if (patch.frame != frame) spillBackgroundFrameBitmap(patch.frame) }
        else if (patch.frame != frame) {
            spillFrameBitmap(patch.frame)
        }
        invalidatePlaybackPreview(patch.frame)
        invalidate()
    }

    fun applyHistoryPatches(patches: List<StoredStrokeHistoryPatch>) {
        if (patches.isEmpty()) return
        patches.groupBy { it.frame }.forEach { (frameIndex, framePatches) ->
            val foregroundPatches = framePatches.filter { it.layer == 0 }
            if (foregroundPatches.isNotEmpty()) {
                val target = bitmapFor(frameIndex)
                val paint = Paint().apply {
                    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
                }
                foregroundPatches.forEach { patch ->
                    val image = BitmapFactory.decodeFile(patch.afterFile.absolutePath)
                        ?: throw IllegalStateException("No se pudo recuperar un trazo del historial")
                    try {
                        Canvas(target).drawBitmap(image, patch.left.toFloat(), patch.top.toFloat(), paint)
                    } finally {
                        image.recycle()
                    }
                }
                paint.xfermode = null
                if (frameIndex != frame) spillFrameBitmap(frameIndex)
            }

            val thirdPatches = framePatches.filter { it.layer == 2 }
            if (thirdPatches.isNotEmpty()) {
                val target = thirdBitmapFor(frameIndex, true)!!
                val paint = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC) }
                thirdPatches.forEach { patch ->
                    val image = BitmapFactory.decodeFile(patch.afterFile.absolutePath) ?: throw IllegalStateException("No se pudo recuperar un trazo de la tercera capa")
                    try { Canvas(target).drawBitmap(image, patch.left.toFloat(), patch.top.toFloat(), paint) } finally { image.recycle() }
                }
                paint.xfermode = null
                if (frameIndex != frame) spillThirdFrameBitmap(frameIndex)
            }
            val backgroundPatches = framePatches.filter { it.layer == 1 }
            if (backgroundPatches.isNotEmpty()) {
                val target = backgroundBitmapFor(frameIndex, createIfMissing = true)!!
                val paint = Paint().apply {
                    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
                }
                backgroundPatches.forEach { patch ->
                    val image = BitmapFactory.decodeFile(patch.afterFile.absolutePath)
                        ?: throw IllegalStateException("No se pudo recuperar un trazo del historial de fondo")
                    try {
                        Canvas(target).drawBitmap(image, patch.left.toFloat(), patch.top.toFloat(), paint)
                    } finally {
                        image.recycle()
                    }
                }
                paint.xfermode = null
                if (frameIndex != frame) spillBackgroundFrameBitmap(frameIndex)
            }
        }
        clearPlaybackPreviews()
        invalidate()
    }

    fun toJson(includeBitmapData: Boolean = true, releaseInactiveBitmaps: Boolean = true): JSONObject {
        val root = JSONObject()
        root.put("brushSize", pencilSettings.size.toDouble())
        root.put("eraserSize", eraserSettings.size.toDouble())
        val legacyHsv = FloatArray(3)
        Color.colorToHSV(pencilSettings.color, legacyHsv)
        root.put("hue", legacyHsv[0].toDouble()); root.put("saturation", legacyHsv[1].toDouble()); root.put("value", legacyHsv[2].toDouble())
        root.put("brushColor", pencilSettings.color)
        root.put("brushOpacity", pencilSettings.opacity)
        root.put("pressureSensitivity", pressureSensitivity)
        root.put("toolSettings", toolSettingsSnapshot())
        root.put("paperColor", paperColor)
        val frameArray = JSONArray()
        val indices = (frameBitmaps.keys + frameBitmapFiles.keys + frames.keys + notes.keys + importedImages.keys +
            backgroundFrameBitmaps.keys + backgroundFrameBitmapFiles.keys + thirdFrameBitmaps.keys + thirdFrameBitmapFiles.keys + thirdVisibleByFrame.keys + referenceFrameBitmaps.keys +
            referenceFrameBitmapFiles.keys + referenceCollageBaseBitmaps.keys + referenceCollageBaseFiles.keys + referenceImageVisibleByFrame.keys + referenceImageOpacityByFrame.keys +
            foregroundVisibleByFrame.keys + backgroundVisibleByFrame.keys + framePaperColors.keys).toSet().sorted()
        indices.forEach { index ->
            val frameObject = JSONObject()
            frameObject.put("index", index)
            frameObject.put("paperColor", canvasPaperColor(index))
            frameObject.put("foregroundVisible", foregroundVisibleByFrame[index] ?: true)
            frameObject.put("backgroundVisible", backgroundVisibleByFrame[index] ?: true)
            frameObject.put("thirdVisible", thirdVisibleByFrame[index] ?: true)
            bakeLegacyFrame(index)

            if (includeBitmapData) {
                val resident = frameBitmaps[index]
                val storedFile = frameBitmapFiles[index]
                val pngBytes = when {
                    resident != null && !resident.isRecycled -> java.io.ByteArrayOutputStream().use { out ->
                        if (!resident.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("No se pudo guardar el plano " + (index + 1))
                        out.toByteArray()
                    }
                    storedFile != null && storedFile.isFile && storedFile.length() > 0L -> storedFile.readBytes()
                    else -> {
                        val bitmap = bitmapFor(index)
                        java.io.ByteArrayOutputStream().use { out ->
                            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("No se pudo guardar el plano " + (index + 1))
                            out.toByteArray()
                        }.also { if (index != frame) spillFrameBitmap(index) }
                    }
                }
                frameObject.put("bitmap", Base64.encodeToString(pngBytes, Base64.NO_WRAP))
            } else {
                frameObject.put("bitmapEntry", "frames/frame_" + index + ".png")
            }

            val backgroundResident = backgroundFrameBitmaps[index]
            val backgroundStored = backgroundFrameBitmapFiles[index]
            val hasBackground = (backgroundResident != null && !backgroundResident.isRecycled) ||
                (backgroundStored != null && backgroundStored.isFile && backgroundStored.length() > 0L)
            if (hasBackground) {
                if (includeBitmapData) {
                    val backgroundBytes = when {
                        backgroundResident != null && !backgroundResident.isRecycled ->
                            java.io.ByteArrayOutputStream().use { out ->
                                if (!backgroundResident.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                    throw java.io.IOException("No se pudo guardar el fondo del plano " + (index + 1))
                                }
                                out.toByteArray()
                            }
                        backgroundStored != null -> backgroundStored.readBytes()
                        else -> ByteArray(0)
                    }
                    frameObject.put("backgroundBitmap", Base64.encodeToString(backgroundBytes, Base64.NO_WRAP))
                } else {
                    frameObject.put("backgroundBitmapEntry", "background/frame_" + index + ".png")
                }
            }

            val thirdResident = thirdFrameBitmaps[index]?.takeIf { !it.isRecycled }
            val thirdStored = thirdFrameBitmapFiles[index]
            val hasThird = thirdResident != null || (thirdStored != null && thirdStored.isFile && thirdStored.length() > 0L)
            if (hasThird) {
                if (includeBitmapData) {
                    val bytes = if (thirdResident != null) java.io.ByteArrayOutputStream().use { out -> thirdResident.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() } else thirdStored!!.readBytes()
                    frameObject.put("thirdLayerBitmap", Base64.encodeToString(bytes, Base64.NO_WRAP))
                } else frameObject.put("thirdLayerBitmapEntry", "third_layer/frame_" + index + ".png")
            }
            val referenceResident = referenceFrameBitmaps[index]?.takeIf { !it.isRecycled }
            val referenceStored = referenceFrameBitmapFiles[index]
            val hasReference = referenceResident != null ||
                (referenceStored != null && referenceStored.isFile && referenceStored.length() > 0L)
            val collageBase = if (includeBitmapData) collageBaseFor(index, false)
                else referenceCollageBaseBitmaps[index]?.takeIf { !it.isRecycled }
            val collageBaseStored = referenceCollageBaseFiles[index]
            val hasCollageBase = collageBase != null || (collageBaseStored != null && collageBaseStored.isFile && collageBaseStored.length() > 0L)
            if (hasCollageBase) {
                if (includeBitmapData) {
                    val baseBytes = if (collageBase != null) java.io.ByteArrayOutputStream().use { out ->
                        if (!collageBase.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("No se pudo guardar el collage")
                        out.toByteArray()
                    } else collageBaseStored!!.readBytes()
                    frameObject.put("referenceCollageBase", Base64.encodeToString(baseBytes, Base64.NO_WRAP))
                } else frameObject.put("referenceCollageBaseEntry", "reference_collage/frame_" + index + ".png")
            }
            if (hasReference || hasCollageBase) {
                frameObject.put("referenceImageVisible", referenceImageVisibleByFrame[index] ?: true)
                frameObject.put("referenceImageOpacity", (referenceImageOpacityByFrame[index] ?: 100).coerceIn(0, 100))
            }
            if (hasReference) {
                frameObject.put("referenceTransformX", referenceImageTransformXByFrame[index] ?: 0f)
                frameObject.put("referenceTransformY", referenceImageTransformYByFrame[index] ?: 0f)
                frameObject.put("referenceTransformScale", referenceImageTransformScaleByFrame[index] ?: 1f)
                frameObject.put("referenceTransformRotation", referenceImageTransformRotationByFrame[index] ?: 0f)
                if (includeBitmapData) {
                    val referenceBytes = when {
                        referenceResident != null -> java.io.ByteArrayOutputStream().use { out ->
                            if (!referenceResident.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                throw java.io.IOException("No se pudo guardar la imagen de referencia del plano " + (index + 1))
                            }
                            out.toByteArray()
                        }
                        referenceStored != null -> referenceStored.readBytes()
                        else -> throw java.io.IOException("No se pudo recuperar la imagen de referencia del plano " + (index + 1))
                    }
                    frameObject.put("referenceImage", Base64.encodeToString(referenceBytes, Base64.NO_WRAP))
                } else {
                    frameObject.put("referenceImageEntry", "reference/frame_" + index + ".png")
                }
            }

            val noteArray = JSONArray()
            notes[index]?.firstOrNull()?.let { noteArray.put(it) }
            frameObject.put("notes", noteArray)
            noteColors[index]?.let { frameObject.put("noteColor", it) }
            frameArray.put(frameObject)
            if (!includeBitmapData && releaseInactiveBitmaps && index != frame) {
                spillFrameBitmap(index)
                spillBackgroundFrameBitmap(index)
                spillReferenceImage(index)
                spillCollageBase(index)
            }
        }
        root.put("frames", frameArray)
        bitmapFor(frame)
        return root
    }

    fun writeFramePngEntries(zip: ZipOutputStream) {
        val indices = (frameBitmaps.keys + frameBitmapFiles.keys + frames.keys + notes.keys + importedImages.keys +
            backgroundFrameBitmaps.keys + backgroundFrameBitmapFiles.keys + thirdFrameBitmaps.keys + thirdFrameBitmapFiles.keys + thirdVisibleByFrame.keys + referenceFrameBitmaps.keys +
            referenceFrameBitmapFiles.keys + referenceCollageBaseBitmaps.keys + referenceCollageBaseFiles.keys + referenceImageVisibleByFrame.keys + referenceImageOpacityByFrame.keys +
            foregroundVisibleByFrame.keys + backgroundVisibleByFrame.keys + framePaperColors.keys).toSet().sorted()
        indices.forEach { index ->
            bakeLegacyFrame(index)
            zip.putNextEntry(ZipEntry("frames/frame_" + index + ".png"))
            val resident = frameBitmaps[index]
            val stored = frameBitmapFiles[index]
            when {
                resident != null && !resident.isRecycled -> {
                    if (!resident.compress(Bitmap.CompressFormat.PNG, 100, zip)) throw java.io.IOException("No se pudo guardar el plano " + (index + 1))
                }
                stored != null && stored.isFile && stored.length() > 0L -> stored.inputStream().buffered().use { it.copyTo(zip, 64 * 1024) }
                else -> {
                    val bitmap = bitmapFor(index)
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) throw java.io.IOException("No se pudo guardar el plano " + (index + 1))
                    if (index != frame) spillFrameBitmap(index)
                }
            }
            zip.closeEntry()

            val backgroundResident = backgroundFrameBitmaps[index]
            val backgroundStored = backgroundFrameBitmapFiles[index]
            val hasBackground = (backgroundResident != null && !backgroundResident.isRecycled) ||
                (backgroundStored != null && backgroundStored.isFile && backgroundStored.length() > 0L)
            if (hasBackground) {
                zip.putNextEntry(ZipEntry("frames/background/frame_" + index + ".png"))
                when {
                    backgroundResident != null && !backgroundResident.isRecycled -> {
                        if (!backgroundResident.compress(Bitmap.CompressFormat.PNG, 100, zip)) {
                            throw java.io.IOException("No se pudo guardar el fondo del plano " + (index + 1))
                        }
                    }
                    backgroundStored != null && backgroundStored.isFile -> backgroundStored.inputStream().buffered().use {
                        it.copyTo(zip, 64 * 1024)
                    }
                }
                zip.closeEntry()
                if (index != frame) spillBackgroundFrameBitmap(index)
            }

            val thirdResident = thirdFrameBitmaps[index]?.takeIf { !it.isRecycled }
            val thirdStored = thirdFrameBitmapFiles[index]
            if (thirdResident != null || (thirdStored != null && thirdStored.isFile && thirdStored.length() > 0L)) {
                zip.putNextEntry(ZipEntry("frames/third_layer/frame_" + index + ".png"))
                if (thirdResident != null) thirdResident.compress(Bitmap.CompressFormat.PNG, 100, zip)
                else thirdStored!!.inputStream().buffered().use { it.copyTo(zip, 64 * 1024) }
                zip.closeEntry()
                if (index != frame) spillThirdFrameBitmap(index)
            }

            val referenceResident = referenceFrameBitmaps[index]?.takeIf { !it.isRecycled }
            val referenceStored = referenceFrameBitmapFiles[index]
            val hasReference = referenceResident != null ||
                (referenceStored != null && referenceStored.isFile && referenceStored.length() > 0L)
            val collageBase = collageBaseFor(index, false)
            val collageBaseStored = referenceCollageBaseFiles[index]
            val hasCollageBase = collageBase != null || (collageBaseStored != null && collageBaseStored.isFile && collageBaseStored.length() > 0L)
            if (hasCollageBase) {
                zip.putNextEntry(ZipEntry("frames/reference_collage/frame_" + index + ".png"))
                if (collageBase != null) collageBase.compress(Bitmap.CompressFormat.PNG, 100, zip)
                else collageBaseStored!!.inputStream().buffered().use { it.copyTo(zip, 64 * 1024) }
                zip.closeEntry()
                if (index != frame) spillCollageBase(index)
            }
            if (hasReference) {
                zip.putNextEntry(ZipEntry("frames/reference/frame_" + index + ".png"))
                when {
                    referenceResident != null -> {
                        if (!referenceResident.compress(Bitmap.CompressFormat.PNG, 100, zip)) {
                            throw java.io.IOException("No se pudo guardar la imagen de referencia del plano " + (index + 1))
                        }
                    }
                    referenceStored != null && referenceStored.isFile -> referenceStored.inputStream().buffered().use {
                        it.copyTo(zip, 64 * 1024)
                    }
                }
                zip.closeEntry()
                if (index != frame) spillReferenceImage(index)
            }

        }
    }

    internal fun createSaveBitmapSnapshot(snapshotDirectory: File): List<SaveBitmapEntry> {
        val entries = mutableListOf<SaveBitmapEntry>()
        var fileCounter = 0
        fun addBitmap(archivePath: String, bitmap: Bitmap?) {
            if (bitmap == null || bitmap.isRecycled) return
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw java.io.IOException("No se pudo capturar ${archivePath}")
            entries.add(SaveBitmapEntry(archivePath, bitmap = copy))
        }
        fun addFile(archivePath: String, source: File?) {
            if (source == null || !source.isFile || source.length() <= 0L) return
            val snapshotFile = File(snapshotDirectory, "asset_${fileCounter++}.png")
            try { android.system.Os.link(source.absolutePath, snapshotFile.absolutePath) }
            catch (_: Exception) { source.copyTo(snapshotFile, overwrite = true) }
            if (!snapshotFile.isFile || snapshotFile.length() <= 0L) throw java.io.IOException("No se pudo proteger el recurso ${archivePath}")
            entries.add(SaveBitmapEntry(archivePath, file = snapshotFile))
        }
        try {
            val indices = (frameBitmaps.keys + frameBitmapFiles.keys + frames.keys + notes.keys + importedImages.keys +
                backgroundFrameBitmaps.keys + backgroundFrameBitmapFiles.keys + thirdFrameBitmaps.keys +
                thirdFrameBitmapFiles.keys + thirdVisibleByFrame.keys + referenceFrameBitmaps.keys +
                referenceFrameBitmapFiles.keys + referenceCollageBaseBitmaps.keys + referenceCollageBaseFiles.keys +
                referenceImageVisibleByFrame.keys + referenceImageOpacityByFrame.keys + foregroundVisibleByFrame.keys +
                backgroundVisibleByFrame.keys + framePaperColors.keys).toSet().sorted()
            indices.forEach { index ->
                bakeLegacyFrame(index)
                val foreground = frameBitmaps[index]?.takeIf { !it.isRecycled }
                if (foreground != null) addBitmap("frames/frame_${index}.png", foreground)
                else {
                    val stored = frameBitmapFiles[index]
                    if (stored != null && stored.isFile && stored.length() > 0L) addFile("frames/frame_${index}.png", stored)
                    else addBitmap("frames/frame_${index}.png", bitmapFor(index))
                }
                val background = backgroundFrameBitmaps[index]?.takeIf { !it.isRecycled }
                if (background != null) addBitmap("frames/background/frame_${index}.png", background)
                else addFile("frames/background/frame_${index}.png", backgroundFrameBitmapFiles[index])
                val third = thirdFrameBitmaps[index]?.takeIf { !it.isRecycled }
                if (third != null) addBitmap("frames/third_layer/frame_${index}.png", third)
                else addFile("frames/third_layer/frame_${index}.png", thirdFrameBitmapFiles[index])
                val reference = referenceFrameBitmaps[index]?.takeIf { !it.isRecycled }
                if (reference != null) addBitmap("frames/reference/frame_${index}.png", reference)
                else addFile("frames/reference/frame_${index}.png", referenceFrameBitmapFiles[index])
                val collage = referenceCollageBaseBitmaps[index]?.takeIf { !it.isRecycled }
                if (collage != null) addBitmap("frames/reference_collage/frame_${index}.png", collage)
                else addFile("frames/reference_collage/frame_${index}.png", referenceCollageBaseFiles[index])
            }
            return entries
        } catch (error: Exception) {
            entries.forEach { it.bitmap?.let { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() } }
            throw error
        }
    }

    fun loadJson(root: JSONObject, assetDirectory: File? = null, activeFrame: Int = 0) {
        clearPlaybackPreviews()
        cancelSelection()
        frame = activeFrame.coerceAtLeast(0)
        referenceTransformActive = false
        referenceTransformIsNewImage = false
        referenceTransformImageBounds = null
        frames.clear()
        frameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        frameBitmaps.clear()
        frameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        frameBitmapFiles.clear()
        frameBitmapDirectory.listFiles()?.forEach { it.delete() }
        backgroundFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        backgroundFrameBitmaps.clear()
        backgroundFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        backgroundFrameBitmapFiles.clear()
        backgroundFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        thirdFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        thirdFrameBitmaps.clear()
        thirdFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        thirdFrameBitmapFiles.clear()
        thirdFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        thirdVisibleByFrame.clear()
        referenceFrameBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        referenceFrameBitmaps.clear()
        referenceFrameBitmapFiles.values.forEach { if (it.exists()) it.delete() }
        referenceFrameBitmapFiles.clear()
        referenceFrameBitmapDirectory.listFiles()?.forEach { it.delete() }
        referenceCollageBaseBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        referenceCollageBaseBitmaps.clear()
        referenceCollageBaseFiles.values.forEach { if (it.exists()) it.delete() }
        referenceCollageBaseFiles.clear()
        referenceCollageBaseDirectory.listFiles()?.forEach { it.delete() }
        referenceImageVisibleByFrame.clear()
        referenceImageOpacityByFrame.clear()
        referenceImageTransformXByFrame.clear()
        referenceImageTransformYByFrame.clear()
        referenceImageTransformScaleByFrame.clear()
        referenceImageTransformRotationByFrame.clear()
        foregroundVisibleByFrame.clear()
        backgroundVisibleByFrame.clear()
        backgroundPencil = false
        backgroundEraser = false
        eyedropperActive = false
        eyedropperTouchInProgress = false
        inProgressBackground = false
        activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
        notes.clear()
        noteColors.clear()
        importedImages.values.distinct().forEach { if (!it.isRecycled) it.recycle() }
        importedImages.clear()
        pencilSettings.size = root.optDouble("brushSize", 4.0).toFloat().coerceIn(1f, 200f)
        eraserSettings.size = root.optDouble("eraserSize", 20.0).toFloat().coerceIn(1f, 200f)
        pencilSettings.color = root.optInt("brushColor", Color.BLACK)
        pencilSettings.opacity = root.optInt("brushOpacity", 255).coerceIn(0, 255)
        // Versions before 0.9.77 shared pencil/eraser settings with the background tools.
        eraserSettings.color = pencilSettings.color
        eraserSettings.opacity = pencilSettings.opacity
        backgroundPencilSettings.size = pencilSettings.size
        backgroundPencilSettings.color = pencilSettings.color
        backgroundPencilSettings.opacity = pencilSettings.opacity
        backgroundEraserSettings.size = eraserSettings.size
        backgroundEraserSettings.color = pencilSettings.color
        backgroundEraserSettings.opacity = pencilSettings.opacity
        pressureSensitivity = root.optBoolean("pressureSensitivity", true)
        root.optJSONObject("toolSettings")?.let { restoreToolSettings(it) }
        paperColor = root.optInt("paperColor", Color.WHITE)
        framePaperColors.clear()
        val array = root.optJSONArray("frames") ?: JSONArray()
        for (i in 0 until array.length()) {
            val frameObject = array.optJSONObject(i) ?: continue
            val index = frameObject.optInt("index", i)
            if (frameObject.has("paperColor")) framePaperColors[index] = frameObject.optInt("paperColor", paperColor)
            if (frameObject.has("foregroundVisible")) {
                foregroundVisibleByFrame[index] = frameObject.optBoolean("foregroundVisible", true)
            }
            if (frameObject.has("backgroundVisible")) {
                backgroundVisibleByFrame[index] = frameObject.optBoolean("backgroundVisible", true)
            }
            if (frameObject.has("thirdVisible")) thirdVisibleByFrame[index] = frameObject.optBoolean("thirdVisible", true)
            if (frameObject.has("referenceImageVisible")) {
                referenceImageVisibleByFrame[index] = frameObject.optBoolean("referenceImageVisible", true)
            }
            if (frameObject.has("referenceImageOpacity")) {
                referenceImageOpacityByFrame[index] = frameObject.optInt("referenceImageOpacity", 100).coerceIn(0, 100)
            }
            if (frameObject.has("referenceTransformX")) referenceImageTransformXByFrame[index] = frameObject.optDouble("referenceTransformX", 0.0).toFloat()
            if (frameObject.has("referenceTransformY")) referenceImageTransformYByFrame[index] = frameObject.optDouble("referenceTransformY", 0.0).toFloat()
            if (frameObject.has("referenceTransformScale")) referenceImageTransformScaleByFrame[index] = frameObject.optDouble("referenceTransformScale", 1.0).toFloat().coerceIn(0.1f, 8f)
            if (frameObject.has("referenceTransformRotation")) referenceImageTransformRotationByFrame[index] = frameObject.optDouble("referenceTransformRotation", 0.0).toFloat()
            val strokeArray = frameObject.optJSONArray("strokes") ?: JSONArray()
            val loadedStrokes = mutableListOf<Stroke>()
            for (j in 0 until strokeArray.length()) {
                val strokeObject = strokeArray.optJSONObject(j) ?: continue
                val pointArray = strokeObject.optJSONArray("points") ?: JSONArray()
                val points = mutableListOf<PointF>()
                val widths = mutableListOf<Float>()
                for (k in 0 until pointArray.length()) {
                    val point = pointArray.optJSONObject(k) ?: continue
                    points.add(PointF(point.optDouble("x").toFloat(), point.optDouble("y").toFloat()))
                    widths.add(point.optDouble("width", 4.0).toFloat())
                }
                if (points.isNotEmpty()) loadedStrokes.add(
                    Stroke(points, widths, strokeObject.optInt("color", Color.BLACK), strokeObject.optBoolean("erase", false))
                )
            }
            if (loadedStrokes.isNotEmpty()) frames[index] = loadedStrokes
            val bitmapEntry = frameObject.optString("bitmapEntry", "")
            if (bitmapEntry.isNotBlank() && assetDirectory != null) {
                val source = File(assetDirectory, bitmapEntry.substringAfterLast('/'))
                if (!source.isFile || source.length() <= 0L) throw IllegalStateException("Falta la imagen del plano ${index + 1}")
                frameBitmapFiles[index] = source
                frames.remove(index)
            }
            val bitmapData = frameObject.optString("bitmap", "")
            if (bitmapData.isNotBlank()) {
                // Session bitmaps are already PNG files encoded as Base64. Store their
                // bytes directly for inactive frames; only decode the visible frame.
                try {
                    if (index == frame) {
                        val bytes = Base64.decode(bitmapData, Base64.DEFAULT)
                        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?: throw IllegalStateException("PNG inválido en el plano ${index + 1}")
                        // Decoded PNGs are immutable unless explicitly copied.
                        // Keep the active frame mutable because Canvas edits it directly.
                        val normalized = if (decoded.width == 1920 && decoded.height == 1080 &&
                            decoded.config == Bitmap.Config.ARGB_8888 && decoded.isMutable) {
                            decoded
                        } else {
                            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                                Canvas(target).drawBitmap(decoded, null, Rect(0, 0, 1920, 1080),
                                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                if (!decoded.isRecycled) decoded.recycle()
                            }
                        }
                        frameBitmaps[index] = normalized
                        frames.remove(index)
                    } else {
                        val file = frameFile(index)
                        val encodedBytes = bitmapData.toByteArray(Charsets.US_ASCII)
                        java.io.ByteArrayInputStream(encodedBytes).use { encoded ->
                            android.util.Base64InputStream(encoded, Base64.DEFAULT).use { decoded ->
                                FileOutputStream(file).use { output -> decoded.copyTo(output, 64 * 1024) }
                            }
                        }
                        frameBitmapFiles[index] = file
                        frames.remove(index)
                    }
                } catch (e: Exception) {
                    throw IllegalStateException("No se pudo recuperar el plano ${index + 1}: ${e.message}", e)
                }
            } else if (bitmapEntry.isBlank() || assetDirectory == null) {
                // Legacy sessions may still contain separate imported-image payloads
                // and vector strokes. Decode these only when no flattened bitmap exists.
                val imageData = frameObject.optString("importedImage", "")
                if (imageData.isNotBlank()) try {
                    val imageBytes = Base64.decode(imageData, Base64.DEFAULT)
                    val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                    if (bitmap != null) importedImages[index] = bitmap
                } catch (_: Exception) { }
                bakeLegacyFrame(index)
            }
            val backgroundEntry = frameObject.optString("backgroundBitmapEntry", "")
            if (backgroundEntry.isNotBlank() && assetDirectory != null) {
                val safeFileName = File(backgroundEntry).name
                val source = File(File(assetDirectory, "background"), safeFileName)
                if (!source.isFile || source.length() <= 0L) {
                    throw IllegalStateException("Falta el fondo del plano " + (index + 1))
                }
                backgroundFrameBitmapFiles[index] = source
            }
            val backgroundData = frameObject.optString("backgroundBitmap", "")
            if (backgroundData.isNotBlank() && !backgroundFrameBitmapFiles.containsKey(index)) {
                try {
                    val encoded = Base64.decode(backgroundData, Base64.DEFAULT)
                    if (index == frame) {
                        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
                            ?: throw IllegalStateException("PNG de fondo inválido en el plano " + (index + 1))
                        val normalized = if (decoded.width == 1920 && decoded.height == 1080 &&
                            decoded.config == Bitmap.Config.ARGB_8888 && decoded.isMutable) decoded else {
                            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                                Canvas(target).drawBitmap(decoded, null, Rect(0, 0, 1920, 1080),
                                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                if (!decoded.isRecycled) decoded.recycle()
                            }
                        }
                        backgroundFrameBitmaps[index] = normalized
                    } else {
                        val backgroundFile = backgroundFrameFile(index)
                        FileOutputStream(backgroundFile).use { it.write(encoded) }
                    }
                } catch (e: Exception) {
                    throw IllegalStateException("No se pudo recuperar el fondo del plano " + (index + 1) + ": " + e.message, e)
                }
            }
            val thirdEntry = frameObject.optString("thirdLayerBitmapEntry", "")
            if (thirdEntry.isNotBlank() && assetDirectory != null) {
                val source = File(File(assetDirectory, "third_layer"), File(thirdEntry).name)
                if (!source.isFile || source.length() <= 0L) throw IllegalStateException("Falta la tercera capa del plano " + (index + 1))
                thirdFrameBitmapFiles[index] = source
            }
            val thirdData = frameObject.optString("thirdLayerBitmap", "")
            if (thirdData.isNotBlank() && !thirdFrameBitmapFiles.containsKey(index)) {
                val bytes = Base64.decode(thirdData, Base64.DEFAULT)
                if (index == frame) thirdFrameBitmaps[index] = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.copy(Bitmap.Config.ARGB_8888, true) ?: throw IllegalStateException("PNG de la tercera capa inválido")
                else FileOutputStream(thirdFrameFile(index)).use { it.write(bytes) }
            }
            val collageBaseEntry = frameObject.optString("referenceCollageBaseEntry", "")
            if (collageBaseEntry.isNotBlank() && assetDirectory != null) {
                val source = File(File(assetDirectory, "reference_collage"), File(collageBaseEntry).name)
                if (!source.isFile || source.length() <= 0L) throw IllegalStateException("Falta el collage de imágenes del plano " + (index + 1))
                referenceCollageBaseFiles[index] = source
            }
            val collageBaseData = frameObject.optString("referenceCollageBase", "")
            if (collageBaseData.isNotBlank() && !referenceCollageBaseFiles.containsKey(index)) {
                val bytes = Base64.decode(collageBaseData, Base64.DEFAULT)
                if (index == frame) referenceCollageBaseBitmaps[index] = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.copy(Bitmap.Config.ARGB_8888, true)
                    ?: throw IllegalStateException("PNG del collage inválido")
                else FileOutputStream(collageBaseFile(index)).use { it.write(bytes) }
            }
            val referenceEntry = frameObject.optString("referenceImageEntry", "")
            if (referenceEntry.isNotBlank() && assetDirectory != null) {
                val safeFileName = File(referenceEntry).name
                val source = File(File(assetDirectory, "reference"), safeFileName)
                if (!source.isFile || source.length() <= 0L) {
                    throw IllegalStateException("Falta la imagen de referencia del plano " + (index + 1))
                }
                referenceFrameBitmapFiles[index] = source
            }
            val referenceData = frameObject.optString("referenceImage", "")
            if (referenceData.isNotBlank() && !referenceFrameBitmapFiles.containsKey(index)) {
                try {
                    val encoded = Base64.decode(referenceData, Base64.DEFAULT)
                    if (index == frame) {
                        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
                            ?: throw IllegalStateException("PNG de referencia inválido en el plano " + (index + 1))
                        val normalized = if (decoded.width == 1920 && decoded.height == 1080 &&
                            decoded.config == Bitmap.Config.ARGB_8888) {
                            decoded
                        } else {
                            Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { target ->
                                Canvas(target).drawBitmap(decoded, null, Rect(0, 0, 1920, 1080),
                                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                if (!decoded.isRecycled) decoded.recycle()
                            }
                        }
                        referenceFrameBitmaps[index] = normalized
                    } else {
                        val referenceFile = referenceImageFile(index)
                        FileOutputStream(referenceFile).use { it.write(encoded) }
                    }
                } catch (e: Exception) {
                    throw IllegalStateException("No se pudo recuperar la imagen de referencia del plano " +
                        (index + 1) + ": " + e.message, e)
                }
            }

            val noteArray = frameObject.optJSONArray("notes") ?: JSONArray()
            if (noteArray.length() > 0) {
                notes[index] = mutableListOf(noteArray.optString(0))
                noteColors[index] = frameObject.optInt("noteColor", Color.DKGRAY)
            }
        }
        bitmapFor(frame)
        invalidate()
    }

    fun drawFrameToCanvas(index: Int, canvas: Canvas) {
        bakeLegacyFrame(index)
        canvas.drawRect(0f, 0f, 1920f, 1080f, Paint().apply { color = canvasPaperColor(index); style = Paint.Style.FILL })
        drawReferenceImageLayer(canvas, index)
        thirdBitmapFor(index, false)?.takeIf { isThirdVisible(index) }?.let { canvas.drawBitmap(it, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)) }
        backgroundBitmapFor(index, false)?.takeIf { isBackgroundVisible(index) }?.let { canvas.drawBitmap(it, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)) }
        val frameBitmap = bitmapFor(index)
        canvas.drawBitmap(frameBitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        if (index != frame) {
            spillThirdFrameBitmap(index)
            spillReferenceImage(index)
            spillCollageBase(index)
            spillThirdFrameBitmap(index)
            spillBackgroundFrameBitmap(index)
            spillFrameBitmap(index)
            bitmapFor(frame)
        }
        drawNote(canvas, index)
    }

    fun exportCurrent(output: OutputStream) {
        exportFrame(frame, output)
    }

    fun exportFrame(index: Int, output: OutputStream) {
        val bitmap = renderFrame(index)
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw IllegalStateException("Android no pudo codificar el PNG del plano ${index + 1}")
            }
            output.flush()
        } finally {
            bitmap.recycle()
        }
    }

    private fun renderFrame(index: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(canvasPaperColor(index))
        bakeLegacyFrame(index)
        drawReferenceImageLayer(canvas, index)
        thirdBitmapFor(index, false)?.takeIf { isThirdVisible(index) }?.let { canvas.drawBitmap(it, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)) }
        backgroundBitmapFor(index, createIfMissing = false)?.takeIf { isBackgroundVisible(index) }?.let {
            canvas.drawBitmap(it, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val frameBitmap = bitmapFor(index)
        canvas.drawBitmap(frameBitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        if (index != frame) {
            spillReferenceImage(index)
            spillCollageBase(index)
            spillBackgroundFrameBitmap(index)
            spillFrameBitmap(index)
            bitmapFor(frame)
        }
        drawNote(canvas, index)
        return bitmap
    }
}