package com.example.dahuaalarmmonitor

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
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
import kotlin.math.abs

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
    private lateinit var rootLayout: ConstraintLayout

    private lateinit var gestureDetector: GestureDetector
    private var touchedCameraIndex = 0

    private var appScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var resetViewJob: Job? = null
    private var isFullScreenSingle = false
    private var currentSingleCameraIndex = 0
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

        rootLayout = findViewById(R.id.rootLayout)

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

        // Zaznavanje dotika (tap) in potega levo/desno (swipe)
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            private val SWIPE_THRESHOLD = 80
            private val SWIPE_VELOCITY_THRESHOLD = 80

            override fun onDown(e: MotionEvent): Boolean {
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isFullScreenSingle) {
                    resetToGridView()
                } else {
                    showSingleCamera(touchedCameraIndex, autoReset = false)
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val diffX = e2.x - e1.x
                val diffY = e2.y - e1.y

                if (abs(diffX) > abs(diffY) &&
                    abs(diffX) > SWIPE_THRESHOLD &&
                    abs(velocityX) > SWIPE_VELOCITY_THRESHOLD
                ) {
                    if (diffX < 0) {
                        // Poteg v levo -> naslednja kamera (0 -> 1 -> 2 -> 3 -> 0)
                        val nextIndex = if (isFullScreenSingle) {
                            (currentSingleCameraIndex + 1) % 4
                        } else {
                            (touchedCameraIndex + 1) % 4
                        }
                        showSingleCamera(nextIndex, autoReset = false)
                    } else {
                        // Poteg v desno -> prejšnja kamera (3 -> 2 -> 1 -> 0 -> 3)
                        val prevIndex = if (isFullScreenSingle) {
                            (currentSingleCameraIndex + 3) % 4
                        } else {
                            (touchedCameraIndex + 3) % 4
                        }
                        showSingleCamera(prevIndex, autoReset = false)
                    }
                    return true
                }
                return false
            }
        })

        val cameras = loadCameraConfigs()
        if (cameras.all { it.ip.isBlank() }) {
            showSettingsDialog()
        } else {
            startAllCameras(cameras)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Če uporabnik pritisne gumb za nastavitve, naj deluje gumb brez motenj gest
        val btnSettings = findViewById<ImageButton>(R.id.btnSettings)
        val btnLocation = IntArray(2)
        btnSettings.getLocationOnScreen(btnLocation)
        val x = ev.rawX.toInt()
        val y = ev.rawY.toInt()
        if (x in btnLocation[0]..(btnLocation[0] + btnSettings.width) &&
            y in btnLocation[1]..(btnLocation[1] + btnSettings.height)
        ) {
            return super.dispatchTouchEvent(ev)
        }

        // Ob začetku dotika zabeležimo, nad katero kamero v mreži 2x2 je prst
        if (ev.action == MotionEvent.ACTION_DOWN && !isFullScreenSingle) {
            val isRight = ev.x > rootLayout.width / 2f
            val isBottom = ev.y > rootLayout.height / 2f
            touchedCameraIndex = when {
                !isBottom && !isRight -> 0 // Zgoraj levo (KAM 1)
                !isBottom && isRight -> 1  // Zgoraj desno (KAM 2)
                isBottom && !isRight -> 2  // Spodaj levo (KAM 3)
                else -> 3                  // Spodaj desno (KAM 4)
            }
        }

        gestureDetector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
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
        currentSingleCameraIndex = cameraIndex

        val set = ConstraintSet()
        set.clone(rootLayout)

        cameraBoxes.forEachIndexed { index, box ->
            val id = box.id
            set.clear(id)
            if (index == cameraIndex) {
                set.connect(id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, 0)
                set.connect(id, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, 0)
                set.connect(id, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
                set.connect(id, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, 0)
                box.elevation = 5f
            } else {
                set.connect(id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, 0)
                set.connect(id, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
                set.constrainWidth(id, 1)
                set.constrainHeight(id, 1)
                box.elevation = 0f
            }
        }
        set.applyTo(rootLayout)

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

        val set = ConstraintSet()
        set.clone(rootLayout)

        val ids = listOf(R.id.box1, R.id.box2, R.id.box3, R.id.box4)
        ids.forEach { id ->
            set.clear(id)
            set.constrainWidth(id, 0)
            set.constrainHeight(id, 0)
            set.setMargin(id, ConstraintSet.START, 2)
            set.setMargin(id, ConstraintSet.END, 2)
            set.setMargin(id, ConstraintSet.TOP, 2)
            set.setMargin(id, ConstraintSet.BOTTOM, 2)
        }

        // KAM 1: Zgoraj levo
        set.connect(R.id.box1, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
        set.connect(R.id.box1, ConstraintSet.BOTTOM, R.id.guidelineH, ConstraintSet.TOP)
        set.connect(R.id.box1, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
        set.connect(R.id.box1, ConstraintSet.END, R.id.guidelineV, ConstraintSet.START)

        // KAM 2: Zgoraj desno
        set.connect(R.id.box2, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
        set.connect(R.id.box2, ConstraintSet.BOTTOM, R.id.guidelineH, ConstraintSet.TOP)
        set.connect(R.id.box2, ConstraintSet.START, R.id.guidelineV, ConstraintSet.END)
        set.connect(R.id.box2, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

        // KAM 3: Spodaj levo
        set.connect(R.id.box3, ConstraintSet.TOP, R.id.guidelineH, ConstraintSet.BOTTOM)
        set.connect(R.id.box3, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        set.connect(R.id.box3, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
        set.connect(R.id.box3, ConstraintSet.END, R.id.guidelineV, ConstraintSet.START)

        // KAM 4: Spodaj desno
        set.connect(R.id.box4, ConstraintSet.TOP, R.id.guidelineH, ConstraintSet.BOTTOM)
        set.connect(R.id.box4, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        set.connect(R.id.box4, ConstraintSet.START, R.id.guidelineV, ConstraintSet.END)
        set.connect(R.id.box4, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)

        cameraBoxes.forEach { it.elevation = 1f }
        set.applyTo(rootLayout)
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
