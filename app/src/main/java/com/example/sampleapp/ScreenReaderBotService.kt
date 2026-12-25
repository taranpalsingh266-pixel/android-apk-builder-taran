package com.example.sampleapp

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class ScreenReaderBotService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private lateinit var cropView: View
    private lateinit var cropParams: WindowManager.LayoutParams

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    private val handler = Handler(Looper.getMainLooper())
    private val channelId = "screen_reader_bot_channel"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        createNotificationChannel()
        setupCropOverlay()
        setupFloatingOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                1,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(1, notification)
        }

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null) {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)

            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    super.onStop()
                    stopSelf()
                }
            }, handler)

            setupVirtualDisplay()
        }

        return START_NOT_STICKY
    }

    @SuppressLint("WrongConstant")
    private fun setupVirtualDisplay() {
        imageReader = ImageReader.newInstance(
            screenWidth,
            screenHeight,
            PixelFormat.RGBA_8888,
            2
        )

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenReaderDisplay",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun setupCropOverlay() {
        cropView = LayoutInflater.from(this).inflate(R.layout.layout_crop_box, null)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val density = resources.displayMetrics.density
        val boxWidth = (300 * density).toInt()
        val boxHeight = (120 * density).toInt()

        cropParams = WindowManager.LayoutParams(
            boxWidth,
            boxHeight,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 400
        }

        windowManager.addView(cropView, cropParams)

        val resizeHandle = cropView.findViewById<View>(R.id.btnResizeHandle)
        val minSizePx = (80 * resources.displayMetrics.density).toInt()

        resizeHandle.setOnTouchListener(object : View.OnTouchListener {
            private var startWidth = 0
            private var startHeight = 0
            private var startTouchX = 0f
            private var startTouchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startWidth = cropView.width
                        startHeight = cropView.height
                        startTouchX = event.rawX
                        startTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - startTouchX).toInt()
                        val dy = (event.rawY - startTouchY).toInt()
                        cropParams.width = (startWidth + dx).coerceAtLeast(minSizePx)
                        cropParams.height = (startHeight + dy).coerceAtLeast(minSizePx)
                        windowManager.updateViewLayout(cropView, cropParams)
                        return true
                    }
                }
                return false
            }
        })

        cropView.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = cropParams.x
                        initialY = cropParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        cropParams.x = initialX + (event.rawX - initialTouchX).toInt()
                        cropParams.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(cropView, cropParams)
                        return true
                    }
                }
                return false
            }
        })
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun setupFloatingOverlay() {
        floatingView = LayoutInflater.from(this).inflate(R.layout.layout_floating_bot, null)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 50
            y = 200
        }

        windowManager.addView(floatingView, params)

        floatingView.findViewById<Button>(R.id.btnClose).setOnClickListener {
            stopSelf()
        }

        floatingView.findViewById<Button>(R.id.btnReadScreen).setOnClickListener {
            captureAndReadScreen()
        }

        floatingView.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(floatingView, params)
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun captureAndReadScreen() {
        val reader = imageReader ?: run {
            Toast.makeText(this, "Screen capture not ready", Toast.LENGTH_SHORT).show()
            return
        }

        val location = IntArray(2)
        cropView.getLocationOnScreen(location)
        val left = location[0].coerceIn(0, screenWidth - 1)
        val top = location[1].coerceIn(0, screenHeight - 1)
        val width = cropView.width.coerceAtMost(screenWidth - left)
        val height = cropView.height.coerceAtMost(screenHeight - top)

        floatingView.visibility = View.INVISIBLE
        cropView.visibility = View.INVISIBLE

        // Drain any old frames sitting in the buffer before waiting for the fresh screen
        var staleImage = reader.acquireLatestImage()
        while (staleImage != null) {
            staleImage.close()
            staleImage = reader.acquireLatestImage()
        }

        // Wait 350ms so Android draws the fresh screen without the green box or floating bar
        handler.postDelayed({
            val image = reader.acquireLatestImage()
            if (image != null) {
                try {
                    val planes = image.planes
                    val buffer = planes[0].buffer
                    val pixelStride = planes[0].pixelStride
                    val rowStride = planes[0].rowStride
                    val rowPadding = rowStride - pixelStride * screenWidth

                    val fullBitmap = Bitmap.createBitmap(
                        screenWidth + rowPadding / pixelStride,
                        screenHeight,
                        Bitmap.Config.ARGB_8888
                    )
                    fullBitmap.copyPixelsFromBuffer(buffer)

                    val targetBitmap = Bitmap.createBitmap(fullBitmap, left, top, width, height)
                    fullBitmap.recycle()

                    readTextFromBitmap(targetBitmap)
                } finally {
                    image.close()
                }
            } else {
                Toast.makeText(this, "No new frame yet, tap Read Text again", Toast.LENGTH_SHORT).show()
            }

            floatingView.visibility = View.VISIBLE
            cropView.visibility = View.VISIBLE
        }, 350)
    }

    private fun preprocessForOcr(src: Bitmap): Bitmap {
        // 3x upscale helps ML Kit distinguish curved/handwritten strokes and small characters
        val scaled = Bitmap.createScaledBitmap(
            src,
            src.width * 3,
            src.height * 3,
            true
        )

        // Grayscale with moderate contrast (1.3f) so thin letter strokes aren't broken
        val result = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
        }

        val grayMatrix = ColorMatrix().apply { setSaturation(0f) }
        val contrast = 1.3f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        grayMatrix.postConcat(
            ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        paint.colorFilter = ColorMatrixColorFilter(grayMatrix)
        canvas.drawBitmap(scaled, 0f, 0f, paint)
        scaled.recycle()

        return result
    }

    private fun readTextFromBitmap(bitmap: Bitmap) {
        val processedBitmap = preprocessForOcr(bitmap)
        bitmap.recycle()

        val inputImage = InputImage.fromBitmap(processedBitmap, 0)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

        recognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                val cleanText = visionText.textBlocks
                    .joinToString(" ") { block -> block.text }
                    .replace("\n", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()

                if (cleanText.isNotBlank()) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Screen Text", cleanText))
                    Toast.makeText(this, "Copied:\n$cleanText", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "No text found in box", Toast.LENGTH_SHORT).show()
                }
                processedBitmap.recycle()
            }
            .addOnFailureListener { e ->
                Toast.makeText(this, "OCR failed: ${e.message}", Toast.LENGTH_SHORT).show()
                processedBitmap.recycle()
            }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Screen Reader Bot",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Screen Reader Bot Running")
            .setContentText("Drag the green box over text and tap 'Read Text'.")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        if (::floatingView.isInitialized) windowManager.removeView(floatingView)
        if (::cropView.isInitialized) windowManager.removeView(cropView)
    }
}
