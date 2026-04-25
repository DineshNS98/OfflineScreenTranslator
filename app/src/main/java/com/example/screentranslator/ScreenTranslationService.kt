package com.example.screentranslator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.nl.translate.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class ScreenTranslationService : Service() {

    companion object {
        const val ACTION_START = "com.example.screentranslator.action.START"
        const val ACTION_STOP = "com.example.screentranslator.action.STOP"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_SOURCE_LANGUAGE = "extra_source_language"
        const val EXTRA_TARGET_LANGUAGE = "extra_target_language"

        private const val NOTIFICATION_CHANNEL_ID = "screen_translation_channel"
        private const val NOTIFICATION_ID = 2001

        private const val DEFAULT_SOURCE_LANGUAGE = TranslateLanguage.ENGLISH
        private const val DEFAULT_TARGET_LANGUAGE = TranslateLanguage.SPANISH
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var projectionManager: MediaProjectionManager

    private var mediaProjection: MediaProjection? = null
    private var floatingButtonView: View? = null
    private var translationOverlayView: TranslationOverlayView? = null

    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private lateinit var translator: Translator
    private var currentSourceLanguage: String = DEFAULT_SOURCE_LANGUAGE
    private var currentTargetLanguage: String = DEFAULT_TARGET_LANGUAGE
    private var isReleased = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        configureTranslator(currentSourceLanguage, currentTargetLanguage)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
                val resultData = intent.getParcelableExtraCompat<Intent>(EXTRA_RESULT_DATA)
                val requestedSourceLanguage = intent.getStringExtra(EXTRA_SOURCE_LANGUAGE) ?: DEFAULT_SOURCE_LANGUAGE
                val requestedTargetLanguage = intent.getStringExtra(EXTRA_TARGET_LANGUAGE) ?: DEFAULT_TARGET_LANGUAGE

                configureTranslator(requestedSourceLanguage, requestedTargetLanguage)

                if (resultCode != -1 && resultData != null && mediaProjection == null) {
                    mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)
                    showFloatingButton()
                }
            }

            ACTION_STOP -> stopSelfSafely()
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showFloatingButton() {
        if (floatingButtonView != null) return

        val inflater = LayoutInflater.from(this)
        val buttonRoot = inflater.inflate(R.layout.view_floating_button, null)
        val button = buttonRoot.findViewById<ImageButton>(R.id.floatingTranslateButton)

        button.setOnTouchListener(DraggableTouchListener())
        button.setOnClickListener {
            captureAndTranslateOnce()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 300
        }

        windowManager.addView(buttonRoot, params)
        floatingButtonView = buttonRoot
    }

    private fun captureAndTranslateOnce() {
        val projection = mediaProjection
        if (projection == null) {
            Toast.makeText(this, "Screen capture is not available", Toast.LENGTH_SHORT).show()
            return
        }

        serviceScope.launch {
            try {
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()

                val bitmap = withContext(Dispatchers.Default) {
                    captureSingleFrame(projection)
                } ?: run {
                    Toast.makeText(
                        this@ScreenTranslationService,
                        "Failed to capture screen",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                val recognizedText = textRecognizer.process(InputImage.fromBitmap(bitmap, 0)).await()

                val items = recognizedText.textBlocks.mapNotNull { block ->
                    val box = block.boundingBox ?: return@mapNotNull null
                    TranslatableItem(
                        originalText = block.text,
                        rect = box
                    )
                }

                if (items.isEmpty()) {
                    clearTranslationOverlay()
                    Toast.makeText(
                        this@ScreenTranslationService,
                        "No text detected",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                val translated = items.map { item ->
                    val translatedText = if (currentSourceLanguage == currentTargetLanguage) {
                        item.originalText
                    } else {
                        translator.translate(item.originalText).await()
                    }
                    TranslationOverlayView.TranslationRenderItem(item.rect, translatedText)
                }

                showTranslationOverlay(translated)
            } catch (e: Exception) {
                Toast.makeText(
                    this@ScreenTranslationService,
                    "Translation failed: ${e.localizedMessage ?: "unknown error"}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun captureSingleFrame(projection: MediaProjection): Bitmap? {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        display.getRealMetrics(metrics)

        val imageReader = ImageReader.newInstance(
            metrics.widthPixels,
            metrics.heightPixels,
            PixelFormat.RGBA_8888,
            2
        )

        var virtualDisplay: VirtualDisplay? = null

        return try {
            virtualDisplay = projection.createVirtualDisplay(
                "single-frame-capture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                null
            )

            var image: Image? = null
            var retries = 0
            while (image == null && retries < 20) {
                Thread.sleep(40)
                image = imageReader.acquireLatestImage()
                retries++
            }

            image?.let { img ->
                try {
                    imageToBitmap(img, metrics.widthPixels, metrics.heightPixels)
                } finally {
                    img.close()
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            virtualDisplay?.release()
            imageReader.close()
        }
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width

        val bitmap = Bitmap.createBitmap(
            width + rowPadding / pixelStride,
            height,
            Bitmap.Config.ARGB_8888
        )
        bitmap.copyPixelsFromBuffer(buffer)

        return Bitmap.createBitmap(bitmap, 0, 0, width, height)
    }

    private fun showTranslationOverlay(items: List<TranslationOverlayView.TranslationRenderItem>) {
        clearTranslationOverlay()

        val overlayView = TranslationOverlayView(this).apply {
            setItems(items)
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    clearTranslationOverlay()
                    true
                } else {
                    false
                }
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        windowManager.addView(overlayView, params)
        translationOverlayView = overlayView
    }

    private fun clearTranslationOverlay() {
        translationOverlayView?.let { view ->
            windowManager.removeView(view)
        }
        translationOverlayView = null
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_translate)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    private fun configureTranslator(sourceLanguage: String, targetLanguage: String) {
        val normalizedSource = sourceLanguage.lowercase()
        val normalizedTarget = targetLanguage.lowercase()

        if (::translator.isInitialized &&
            normalizedSource == currentSourceLanguage &&
            normalizedTarget == currentTargetLanguage
        ) {
            return
        }

        if (::translator.isInitialized) {
            translator.close()
        }

        val translatorOptions = TranslatorOptions.Builder()
            .setSourceLanguage(normalizedSource)
            .setTargetLanguage(normalizedTarget)
            .build()
        translator = Translation.getClient(translatorOptions)
        currentSourceLanguage = normalizedSource
        currentTargetLanguage = normalizedTarget

        serviceScope.launch {
            try {
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            } catch (_: Exception) {
                Toast.makeText(
                    this@ScreenTranslationService,
                    "Language model download will retry on tap",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun stopSelfSafely() {
        releaseResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseResources() {
        if (isReleased) return
        isReleased = true

        clearTranslationOverlay()

        floatingButtonView?.let {
            windowManager.removeView(it)
        }
        floatingButtonView = null

        mediaProjection?.stop()
        mediaProjection = null

        textRecognizer.close()
        translator.close()
    }

    override fun onDestroy() {
        releaseResources()
        super.onDestroy()
    }
}

private data class TranslatableItem(
    val originalText: String,
    val rect: android.graphics.Rect
)

private inline fun <reified T> Intent.getParcelableExtraCompat(key: String): T? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(key, T::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(key)
    }
}
