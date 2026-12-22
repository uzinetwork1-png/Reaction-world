package com.rexavenue.reactionworld

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.Manifest
import java.io.File

/** Shared state between the service and the screen. One process, so a plain object is enough. */
object RecorderBus {
    @Volatile var recording = false
    var onState: (() -> Unit)? = null
    var onSaved: ((Uri?) -> Unit)? = null
}

class ScreenRecordService : Service() {
    companion object {
        const val STOP = "rw.stop"
        const val MAX_SECONDS = 180L
        private const val CHANNEL = "rw_rec"
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var file: File? = null
    private var stopped = true
    private val autoStop = Runnable { finishRecording() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            finishRecording()
            return START_NOT_STICKY
        }
        if (!stopped) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra("data")
        val wantMic = intent?.getBooleanExtra("mic", false) ?: false
        val micOk = wantMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        startAsForeground(micOk)
        try {
            beginRecording(code, data, micOk)
        } catch (e: Exception) {
            cleanup()
            RecorderBus.recording = false
            main.post { RecorderBus.onState?.invoke(); RecorderBus.onSaved?.invoke(null) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground(mic: Boolean) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ScreenRecordService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Reaction World is recording")
            .setContentText("Tap Stop when you are done")
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(1, n, type)
    }

    private fun beginRecording(code: Int, data: Intent, mic: Boolean) {
        val dm = resources.displayMetrics
        val scale = minOf(1f, 720f / dm.widthPixels)
        val w = (dm.widthPixels * scale).toInt() and 1.inv()
        val h = (dm.heightPixels * scale).toInt() and 1.inv()
        val out = File(cacheDir, "rec_${System.currentTimeMillis()}.mp4")
        file = out

        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        if (mic) r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setOutputFile(out.absolutePath)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (mic) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(44_100)
        }
        r.setVideoSize(w, h)
        r.setVideoFrameRate(30)
        r.setVideoEncodingBitRate(1_500_000)
        r.prepare()
        recorder = r

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = mpm.getMediaProjection(code, data)
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { finishRecording() } }
        }, main)
        projection = p
        display = p.createVirtualDisplay(
            "rw", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
        r.start()
        stopped = false
        RecorderBus.recording = true
        main.post { RecorderBus.onState?.invoke() }
        main.postDelayed(autoStop, MAX_SECONDS * 1000)
    }

    private fun finishRecording() {
        if (stopped) return
        stopped = true
        main.removeCallbacks(autoStop)
        var ok = true
        try { recorder?.stop() } catch (e: Exception) { ok = false }
        cleanup()
        RecorderBus.recording = false
        main.post { RecorderBus.onState?.invoke() }
        val src = file
        Thread {
            val uri = if (ok && src != null && src.length() > 0) save(src) else null
            src?.delete()
            main.post {
                RecorderBus.onSaved?.invoke(uri)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
    }

    private fun cleanup() {
        try { display?.release() } catch (e: Exception) {}
        try { recorder?.release() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        display = null; recorder = null; projection = null
    }

    private fun save(src: File): Uri? {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "reaction_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ReactionWorld")
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } }
            uri
        } catch (e: Exception) { null }
    }

    override fun onDestroy() {
        main.removeCallbacks(autoStop)
        cleanup()
        super.onDestroy()
    }
}
