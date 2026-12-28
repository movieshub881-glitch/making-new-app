package com.custom.novahelper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

class NovaScreenService : AccessibilityService() {

  private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

  override fun onServiceConnected() {
    super.onServiceConnected()
    activeService = this
    _isConnected.value = true
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

  override fun onInterrupt() = Unit

  override fun onUnbind(intent: Intent?): Boolean {
    clearReference()
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    clearReference()
    super.onDestroy()
  }

  private fun clearReference() {
    if (activeService === this) {
      activeService = null
      _isConnected.value = false
    }
  }

  fun dumpScreenJson(maxNodes: Int = 90): String {
    val root = resolveTargetRoot()
    val (width, height) = screenMetrics()
    val elements = JSONArray()

    if (root != null) {
      collectReadableNodes(root, elements, maxNodes)
    }

    return JSONObject().apply {
      put("package", root?.packageName?.toString() ?: "unknown")
      put("screenWidth", width)
      put("screenHeight", height)
      put("elementCount", elements.length())
      put("elements", elements)
    }.toString()
  }

  suspend fun click(x: Int, y: Int): Boolean {
    val (width, height) = screenMetrics()
    val clampedX = x.coerceIn(1, (width - 1).coerceAtLeast(1)).toFloat()
    val clampedY = y.coerceIn(1, (height - 1).coerceAtLeast(1)).toFloat()

    val stroke = GestureDescription.StrokeDescription(
      Path().apply { moveTo(clampedX, clampedY) },
      0L,
      60L,
    )
    return performGesture(GestureDescription.Builder().addStroke(stroke).build())
  }

  suspend fun clickByText(query: String): Boolean {
    val target = query.trim()
    if (target.isEmpty()) return false
    val root = resolveTargetRoot() ?: return false

    val node = findFirstNode(root) { item ->
      item.isVisibleToUser && (
        item.text?.toString()?.trim()?.equals(target, ignoreCase = true) == true ||
          item.contentDescription?.toString()?.trim()?.equals(target, ignoreCase = true) == true
        )
    } ?: findFirstNode(root) { item ->
      item.isVisibleToUser && (
        item.text?.toString()?.contains(target, ignoreCase = true) == true ||
          item.contentDescription?.toString()?.contains(target, ignoreCase = true) == true
        )
    } ?: return false

    var ancestor: AccessibilityNodeInfo? = node
    var depth = 0
    while (ancestor != null && depth < 6) {
      if (ancestor.isClickable && ancestor.isEnabled) {
        if (ancestor.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
      }
      ancestor = ancestor.parent
      depth++
    }

    val rect = Rect()
    node.getBoundsInScreen(rect)
    return if (rect.width() > 0 && rect.height() > 0) {
      click(rect.centerX(), rect.centerY())
    } else {
      false
    }
  }

  suspend fun scroll(direction: String): Boolean {
    val dir = direction.trim().lowercase()
    val (w, h) = screenMetrics()

    val (x1, y1, x2, y2) = when (dir) {
      "up", "backward" -> floatArrayOf(w * 0.5f, h * 0.25f, w * 0.5f, h * 0.75f)
      "left" -> floatArrayOf(w * 0.2f, h * 0.5f, w * 0.8f, h * 0.5f)
      "right" -> floatArrayOf(w * 0.8f, h * 0.5f, w * 0.2f, h * 0.5f)
      else -> floatArrayOf(w * 0.5f, h * 0.75f, w * 0.5f, h * 0.25f)
    }

    val path = Path().apply {
      moveTo(x1, y1)
      lineTo(x2, y2)
    }
    val stroke = GestureDescription.StrokeDescription(path, 0L, 320L)
    if (performGesture(GestureDescription.Builder().addStroke(stroke).build())) {
      return true
    }

    val root = resolveTargetRoot() ?: return false
    val scrollable = findFirstNode(root) { it.isVisibleToUser && it.isScrollable } ?: return false
    val action = if (dir == "up" || dir == "left" || dir == "backward") {
      AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    } else {
      AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
    }
    return scrollable.performAction(action)
  }

  fun inputText(text: String): Boolean {
    val root = resolveTargetRoot() ?: return false
    val editable = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
      ?.takeIf { it.isVisibleToUser && it.isEditable }
      ?: findFirstNode(root) { it.isVisibleToUser && it.isEditable && it.isFocused }
      ?: findFirstNode(root) { it.isVisibleToUser && it.isEditable && it.isEnabled }
      ?: return false

    if (!editable.isFocused) {
      editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
      editable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    val args = Bundle().apply {
      putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
    }
    return editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
  }

  fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

  fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

  private fun collectReadableNodes(
    node: AccessibilityNodeInfo,
    output: JSONArray,
    maxNodes: Int,
  ) {
    if (output.length() >= maxNodes || !node.isVisibleToUser) return

    val text = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
    val desc = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
    val viewId = node.viewIdResourceName?.substringAfter(":id/")?.takeIf { it.isNotEmpty() }

    val rect = Rect()
    node.getBoundsInScreen(rect)
    val hasBounds = rect.width() > 0 && rect.height() > 0

    val isMeaningful = text != null || desc != null || node.isClickable || node.isEditable || node.isScrollable
    if (isMeaningful && hasBounds) {
      output.put(
        JSONObject().apply {
          put("type", node.className?.toString()?.substringAfterLast('.') ?: "View")
          if (text != null) put("text", text)
          if (desc != null) put("desc", desc)
          if (viewId != null) put("id", viewId)
          put("bounds", "[${rect.left},${rect.top},${rect.right},${rect.bottom}]")
          put("cx", rect.centerX())
          put("cy", rect.centerY())
          if (node.isClickable) put("clickable", true)
          if (node.isEditable) put("editable", true)
          if (node.isScrollable) put("scrollable", true)
        }
      )
    }

    for (i in 0 until node.childCount) {
      if (output.length() >= maxNodes) break
      node.getChild(i)?.let { child ->
        collectReadableNodes(child, output, maxNodes)
      }
    }
  }

  private fun resolveTargetRoot(): AccessibilityNodeInfo? {
    val active = rootInActiveWindow
    if (active != null && active.packageName?.toString() != packageName) {
      return active
    }
    val appWindow = windows
      .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
      .sortedByDescending { it.isActive || it.isFocused }
      .firstOrNull { it.root != null && it.root?.packageName?.toString() != packageName }
    return appWindow?.root ?: active
  }

  private fun findFirstNode(
    root: AccessibilityNodeInfo,
    predicate: (AccessibilityNodeInfo) -> Boolean,
  ): AccessibilityNodeInfo? {
    if (predicate(root)) return root
    for (i in 0 until root.childCount) {
      val child = root.getChild(i) ?: continue
      val found = findFirstNode(child, predicate)
      if (found != null) return found
    }
    return null
  }

  private fun screenMetrics(): Pair<Int, Int> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
      bounds.width() to bounds.height()
    } else {
      val dm = DisplayMetrics()
      @Suppress("DEPRECATION")
      (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
      dm.widthPixels to dm.heightPixels
    }
  }

  private suspend fun performGesture(gesture: GestureDescription): Boolean {
    return suspendCancellableCoroutine { cont ->
      val callback = object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
          if (cont.isActive) cont.resume(true)
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
          if (cont.isActive) cont.resume(false)
        }
      }
      val started = dispatchGesture(gesture, callback, mainHandler)
      if (!started && cont.isActive) cont.resume(false)
    }
  }

  companion object {
    @Volatile
    private var activeService: NovaScreenService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    fun current(): NovaScreenService? = activeService
  }
}
