package com.example.dahuaalarmmonitor

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.burgstaller.okhttp.AuthenticationCacheInterceptor
import com.burgstaller.okhttp.CachingAuthenticatorDecorator
import com.burgstaller.okhttp.digest.CachingAuthenticator
import com.burgstaller.okhttp.digest.Credentials
import com.burgstaller.okhttp.digest.DigestAuthenticator
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class CameraConfig(
    val ip: String,
    val user: String,
    val pass: String,
    val channel: Int = 1
)

class MainActivity : AppCompatActivity() {

    private val vlcInstances = mutableListOf<LibVLC>()
    private val mediaPlayers = mutableListOf<MediaPlayer>()
    private lateinit var videoLayouts: List<VLCVideoLayout>
    private lateinit var cameraBoxes: List<FrameLayout>
    private lateinit var cameraLabels: List<TextView>
    private lateinit var topRow: LinearLayout
    private lateinit var bottomRow: LinearLayout

    private var appScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var resetViewJob: Job? = null
    private var isFullScreenSingle = false
    private var alarmDisplayDurationMs = 30_000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContentView(R.layout.activity_main)
        hideSystemUI()

        topRow = findViewById(R.id.topRow)
        bottomRow = findViewById(R.id.bottomRow)

        cameraBoxes = listOf(
            findViewById(R.id.box1),
            findViewById(R.id.box2),
            findViewById(R.id.box3),
            findViewById(R.id.box4)
        )

        videoLayouts = listOf(
            findViewById(R.id.cam1),
            findViewById(R.id.cam2),
            findViewById(R.id.cam3),
            findViewById(R.id.cam4)
        )

        cameraLabels = listOf(
            findViewById(R.id.label1),
            findViewById(R.id.label2),
            findViewById(R.id.label3),
            findViewById(R.id.label4)
        )

        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            showSettingsDialog()
        }

        // Ročni dotik na okvir kamere za povečavo/pomanjšavo
        cameraBoxes.forEachIndexed { index, box ->
            box.setOnClickListener {
                if (isFullScreenSingle) {
                    resetToGridView()
                } else {
                    showSingleCamera(index, autoReset = false)
                }
            }
        }

        val cameras = loadCameraConfigs()
        if (cameras.all { it.ip.isBlank() }) {
            showSettingsDialog()
        } else {
            startAllCameras(cameras)
        }
    }

    private fun startAllCameras(cameras: List<CameraConfig>) {
        stopAllCameras()
        resetToGridView()
        appScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

        cameras.forEachIndexed { index, config ->
            if (config.ip.isNotBlank()) {
                cameraLabels[index].text = "KAM ${index + 1} (${config.ip})"
                setupVideoPlayer(index, config)
                startMotionListener(index, config)
            } else {
                cameraLabels[index].text = "KAM ${index + 1} (Ni nastavljena)"
            }
        }
    }

    private fun stopAllCameras() {
        appScope.cancel()
        mediaPlayers.forEach {
            try {
                it.stop()
                it.detachViews()
                it.release()
            } catch (_: Exception) {}
        }
        mediaPlayers.clear()

        vlcInstances.forEach {
            try {
                it.release()
            } catch (_: Exception) {}
        }
        vlcInstances.clear()
    }

    private fun setupVideoPlayer(index: Int, config: CameraConfig) {
        // Ločena LibVLC instanca za vsako kamero prepreči konflikte površin (SurfaceView)
        val vlcOptions = arrayListOf(
            "--network-caching=250",
            "--rtsp-tcp",
            "--no-audio"
        )
        val vlc = LibVLC(this, vlcOptions)
        vlcInstances.add(vlc)

        val player = MediaPlayer(vlc)
        player.attachViews(videoLayouts[index], null, false, false)

        val rtspUrl = "rtsp://${config.user}:${config.pass}@${config.ip}:554/cam/realmonitor?channel=${config.channel}&subtype=1"
        val media = Media(vlc, Uri.parse(rtspUrl)).apply {
            setHWDecoderEnabled(true, false)
        }
        player.media = media
        player.play()
        mediaPlayers.add(player)
    }

    private fun startMotionListener(cameraIndex: Int, config: CameraConfig) {
        val authenticator = DigestAuthenticator(Credentials(config.user, config.pass))
        val authCache = ConcurrentHashMap<String, CachingAuthenticator>()

        val client = OkHttpClient.Builder()
            .authenticator(CachingAuthenticatorDecorator(authenticator, authCache))
            .addInterceptor(AuthenticationCacheInterceptor(authCache))
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()

        val eventUrl = "http://${config.ip}/cgi-bin/eventManager.cgi?action=attach&codes=[VideoMotion]"
        val request = Request.Builder().url(eventUrl).build()

        appScope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            delay(5000)
                            return@use
                        }
                        val source = response.body?.source() ?: return@use
                        while (!source.exhausted() && isActive) {
                            val line = source.readUtf8Line() ?: continue
                            if (line.contains("Code=VideoMotion") && line.contains("action=Start")) {
                                withContext(Dispatchers.Main) {
                                    onMotionDetected(cameraIndex)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    delay(5000)
                }
            }
        }
    }

    private fun showSettingsDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val prefs = getSharedPreferences("DahuaPrefs", Context.MODE_PRIVATE)

        val etDuration = dialogView.findViewById<EditText>(R.id.etAlarmDuration)
        etDuration.setText((prefs.getLong("duration_ms", 30_000L) / 1000).toString())

        val ipFields = listOf(
            dialogView.findViewById<EditText>(R.id.etIp1),
            dialogView.findViewById<EditText>(R.id.etIp2),
            dialogView.findViewById<EditText>(R.id.etIp3),
            dialogView.findViewById<EditText>(R.id.etIp4)
        )
        val userFields = listOf(
            dialogView.findViewById<EditText>(R.id.etUser1),
            dialogView.findViewById<EditText>(R.id.etUser2),
            dialogView.findViewById<EditText>(R.id.etUser3),
            dialogView.findViewById<EditText>(R.id.etUser4)
        )
        val passFields = listOf(
            dialogView.findViewById<EditText>(R.id.etPass1),
            dialogView.findViewById<EditText>(R.id.etPass2),
            dialogView.findViewById<EditText>(R.id.etPass3),
            dialogView.findViewById<EditText>(R.id.etPass4)
        )

        for (i in 0..3) {
            ipFields[i].setText(prefs.getString("ip_$i", ""))
            userFields[i].setText(prefs.getString("user_$i", "admin"))
            passFields[i].setText(prefs.getString("pass_$i", ""))
        }

        AlertDialog.Builder(this)
            .setTitle("Nastavitve Dahua kamer")
            .setView(dialogView)
            .setPositiveButton("Shrani in poveži") { _, _ ->
                val editor = prefs.edit()
                val sec = etDuration.text.toString().toLongOrNull() ?: 30L
                alarmDisplayDurationMs = sec * 1000L
                editor.putLong("duration_ms", alarmDisplayDurationMs)

                for (i in 0..3) {
                    editor.putString("ip_$i", ipFields[i].text.toString().trim())
                    editor.putString("user_$i", userFields[i].text.toString().trim())
                    editor.putString("pass_$i", passFields[i].text.toString().trim())
                }
                editor.apply()

                Toast.makeText(this, "Nastavitve shranjene", Toast.LENGTH_SHORT).show()
                startAllCameras(loadCameraConfigs())
                hideSystemUI()
            }
            .setNegativeButton("Prekliči") { _, _ ->
                hideSystemUI()
            }
            .show()
    }

    private fun loadCameraConfigs(): List<CameraConfig> {
        val prefs = getSharedPreferences("DahuaPrefs", Context.MODE_PRIVATE)
        alarmDisplayDurationMs = prefs.getLong("duration_ms", 30_000L)
        return (0..3).map { i ->
            CameraConfig(
                ip = prefs.getString("ip_$i", "") ?: "",
                user = prefs.getString("user_$i", "admin") ?: "admin",
                pass = prefs.getString("pass_$i", "") ?: ""
            )
        }
    }

    private fun onMotionDetected(cameraIndex: Int) {
        wakeUpScreen()
        showSingleCamera(cameraIndex, autoReset = true)
    }

    private fun showSingleCamera(cameraIndex: Int, autoReset: Boolean) {
        isFullScreenSingle = true

        // Če je kamera 0 ali 1 (zgornja vrstica), skrij spodnjo vrstico; sicer skrij zgornjo
        if (cameraIndex == 0 || cameraIndex == 1) {
            topRow.visibility = View.VISIBLE
            bottomRow.visibility = View.GONE
        } else {
            topRow.visibility = View.GONE
            bottomRow.visibility = View.VISIBLE
        }

        cameraBoxes.forEachIndexed { index, box ->
            box.visibility = if (index == cameraIndex) View.VISIBLE else View.GONE
        }

        resetViewJob?.cancel()
        if (autoReset) {
            resetViewJob = appScope.launch {
                delay(alarmDisplayDurationMs)
                resetToGridView()
            }
        }
    }

    private fun resetToGridView() {
        isFullScreenSingle = false
        topRow.visibility = View.VISIBLE
        bottomRow.visibility = View.VISIBLE
        cameraBoxes.forEach { it.visibility = View.VISIBLE }
    }

    private fun wakeUpScreen() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!powerManager.isInteractive) {
            @Suppress("DEPRECATION")
            val wakeLock = powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "DahuaAlarm::ScreenWakeLock"
            )
            wakeLock.acquire(alarmDisplayDurationMs)
        }
    }

    private fun hideSystemUI() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAllCameras()
    }
}
