package com.custom.novahelper

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class NovaOverlayService : Service() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private lateinit var windowManager: WindowManager
  private lateinit var voiceBridge: VoiceBridge
  private lateinit var configStore: ApiConfigStore
  private val apiDispatcher = ApiDispatcher()

  private var bubbleView: TextView? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var activeJob: Job? = null
  private var isListening = false

  override fun onCreate() {
    super.onCreate()
    if (!Settings.canDrawOverlays(this)) {
      stopSelf()
      return
    }

    windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    voiceBridge = VoiceBridge(this)
    configStore = ApiConfigStore(this)

    startForegroundCompat()
    attachFloatingBubble()
    _isRunning.value = true
    updateStatus("Overlay ready")
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopSelf()
      return START_NOT_STICKY
    }
    return START_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    activeJob?.cancel()
    if (::voiceBridge.isInitialized) {
      voiceBridge.release()
    }
    bubbleView?.let { view ->
      runCatching { windowManager.removeView(view) }
    }
    bubbleView = null
    _isRunning.value = false
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun startForegroundCompat() {
    val manager = getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel(
      CHANNEL_ID,
      "NovaHelper Overlay",
      NotificationManager.IMPORTANCE_LOW,
    )
    manager.createNotificationChannel(channel)

    val launchIntent = Intent(this, MainActivity::class.java)
    val openPending = PendingIntent.getActivity(
      this,
      0,
      launchIntent,
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    val stopIntent = Intent(this, NovaOverlayService::class.java).setAction(ACTION_STOP)
    val stopPending = PendingIntent.getService(
      this,
      1,
      stopIntent,
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle("NovaHelper Voice Trigger")
      .setContentText("Tap the floating Nova button to speak a command.")
      .setSmallIcon(android.R.drawable.ic_btn_speak_now)
      .setContentIntent(openPending)
      .addAction(0, "Stop", stopPending)
      .setOngoing(true)
      .build()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      val hasMic = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
      val fgsType = if (hasMic) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
      } else {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
      }
      startForeground(NOTIFICATION_ID, notification, fgsType)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun attachFloatingBubble() {
    val density = resources.displayMetrics.density
    val padH = (16 * density).toInt()
    val padV = (10 * density).toInt()

    val pill = TextView(this).apply {
      text = "Nova"
      setTextColor(Color.WHITE)
      textSize = 14f
      setPadding(padH, padV, padH, padV)
      elevation = 10f * density
      background = pillDrawable("#1E293B")
    }

    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      x = (24 * density).toInt()
      y = (180 * density).toInt()
    }

    val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
    var initialX = 0
    var initialY = 0
    var touchStartX = 0f
    var touchStartY = 0f
    var moved = false

    pill.setOnTouchListener { _, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          initialX = params.x
          initialY = params.y
          touchStartX = event.rawX
          touchStartY = event.rawY
          moved = false
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = (event.rawX - touchStartX).toInt()
          val dy = (event.rawY - touchStartY).toInt()
          if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
            moved = true
            params.x = initialX + dx
            params.y = initialY + dy
            windowManager.updateViewLayout(pill, params)
          }
          true
        }
        MotionEvent.ACTION_UP -> {
          if (!moved) {
            val heldMs = event.eventTime - event.downTime
            if (heldMs >= 650L) {
              stopSelf()
            } else {
              onBubbleTapped()
            }
          }
          true
        }
        else -> false
      }
    }

    bubbleView = pill
    layoutParams = params
    windowManager.addView(pill, params)
  }

  private fun onBubbleTapped() {
    if (activeJob?.isActive == true) {
      activeJob?.cancel()
      activeJob = null
      updateBubble("Nova", "#1E293B")
      updateStatus("Cancelled")
      return
    }

    if (isListening) {
      voiceBridge.stopListening()
      isListening = false
      updateBubble("Nova", "#1E293B")
      return
    }

    val hasMic = ContextCompat.checkSelfPermission(
      this,
      Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasMic) {
      speakIfEnabled("Please grant microphone permission in NovaHelper.")
      updateStatus("Microphone permission needed")
      return
    }

    isListening = true
    updateBubble("Listening…", "#DC2626")
    updateStatus("Listening for command…")

    voiceBridge.startListening(
      onPartial = { partial -> updateStatus("Heard: $partial") },
      onResult = { spoken ->
        isListening = false
        launchAutomationLoop(spoken)
      },
      onError = { err ->
        isListening = false
        updateBubble("Nova", "#1E293B")
        updateStatus(err)
        speakIfEnabled(err)
      },
    )
  }

  private fun launchAutomationLoop(goal: String) {
    activeJob?.cancel()
    activeJob = serviceScope.launch {
      val screenService = NovaScreenService.current()
      if (screenService == null) {
        val msg = "Accessibility service is disabled."
        updateBubble("Nova", "#1E293B")
        updateStatus(msg)
        speakIfEnabled(msg)
        return@launch
      }

      val backend = configStore.getSelectedBackend()
      val apiKey = configStore.getApiKey(backend)
      val model = configStore.getModel(backend)
      if (apiKey.isEmpty()) {
        val msg = "Please set an API key for ${backend.label}."
        updateBubble("Nova", "#1E293B")
        updateStatus(msg)
        speakIfEnabled(msg)
        return@launch
      }

      val history = mutableListOf<String>()
      val maxSteps = 12

      for (step in 1..maxSteps) {
        updateBubble("Step $step…", "#0284C7")
        updateStatus("Step $step: Reading screen for \"$goal\"")

        val screenJson = screenService.dumpScreenJson()
        val decision = try {
          apiDispatcher.requestNextAction(
            backend = backend,
            apiKey = apiKey,
            model = model,
            userGoal = goal,
            screenJson = screenJson,
            history = history,
          )
        } catch (e: Exception) {
          val errMsg = "API error: ${e.message ?: "unknown"}"
          updateBubble("Nova", "#1E293B")
          updateStatus(errMsg)
          speakIfEnabled("Request failed.")
          return@launch
        }

        val actionName = decision.action.trim().lowercase()
        if (actionName == "done") {
          val summary = decision.value ?: "Task completed."
          updateBubble("Nova", "#1E293B")
          updateStatus("Done: $summary")
          speakIfEnabled(summary)
          return@launch
        }

        if (actionName == "fail") {
          val reason = decision.value ?: "Could not complete task."
          updateBubble("Nova", "#1E293B")
          updateStatus("Failed: $reason")
          speakIfEnabled(reason)
          return@launch
        }

        val ok = executeAction(screenService, decision)
        history.add("Step $step: ${decision.action}(${decision.value ?: "${decision.x},${decision.y}"}) -> ${if (ok) "ok" else "failed"}")
        updateStatus("Step $step: ${decision.action} -> ${if (ok) "ok" else "failed"}")
        delay(1100L)
      }

      updateBubble("Nova", "#1E293B")
      updateStatus("Stopped after $maxSteps steps")
      speakIfEnabled("Stopped after maximum steps.")
    }
  }

  private suspend fun executeAction(
    service: NovaScreenService,
    cmd: AgentCommand,
  ): Boolean {
    return when (cmd.action.trim().lowercase()) {
      "click" -> {
        val x = cmd.x ?: return false
        val y = cmd.y ?: return false
        service.click(x, y)
      }
      "clickbytext", "click_by_text" -> service.clickByText(cmd.value.orEmpty())
      "inputtext", "input_text", "typetext", "type_text" -> service.inputText(cmd.value.orEmpty())
      "scroll" -> service.scroll(cmd.value ?: "down")
      "pressback", "press_back" -> service.pressBack()
      "presshome", "press_home" -> service.pressHome()
      else -> false
    }
  }

  private fun speakIfEnabled(text: String) {
    if (configStore.isTtsEnabled()) {
      voiceBridge.speak(text)
    }
  }

  private fun updateBubble(label: String, hexColor: String) {
    bubbleView?.let { view ->
      view.text = label
      view.background = pillDrawable(hexColor)
    }
  }

  private fun updateStatus(message: String) {
    _statusMessage.value = message
  }

  private fun pillDrawable(hexColor: String): GradientDrawable {
    val density = resources.displayMetrics.density
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = 24f * density
      setColor(Color.parseColor(hexColor))
      setStroke((1.5f * density).toInt(), Color.parseColor("#38BDF8"))
    }
  }

  companion object {
    private const val CHANNEL_ID = "nova_overlay_channel"
    private const val NOTIFICATION_ID = 401
    private const val ACTION_STOP = "com.custom.novahelper.STOP_OVERLAY"

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _statusMessage = MutableStateFlow("Idle")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()
  }
}
