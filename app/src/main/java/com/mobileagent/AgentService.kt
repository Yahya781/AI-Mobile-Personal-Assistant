package com.mobileagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The agent's "hands and eyes". Once the user enables it in Accessibility settings it can read
 * any app's screen and tap / type / scroll. Also owns the running agent job.
 */
class AgentService : AccessibilityService() {

    companion object {
        @Volatile var instance: AgentService? = null
        private const val TAG = "AgentService"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null
    private var last: Snapshot? = null

    lateinit var overlay: Overlay
    lateinit var speaker: Speaker
    lateinit var conversation: Conversation
    private val main = Handler(Looper.getMainLooper())

    val isRunning get() = job?.isActive == true

    override fun onServiceConnected() {
        instance = this
        overlay = Overlay(this) { stop() }
        speaker = Speaker(this)
        conversation = Conversation(this)
    }

    // ---- voice (called after the wake word "Friday") ----------------------------------------

    /**
     * Opens a voice conversation (see [Conversation]). [onDone] is called once the session ends and
     * the mic is free again. Must run on the main thread.
     */
    fun listenForCommand(onDone: () -> Unit) = conversation.begin(onDone)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        scope.cancel()
        if (::overlay.isInitialized) overlay.hide()
        if (::conversation.isInitialized) conversation.release()
        if (::speaker.isInitialized) speaker.shutdown()
        super.onDestroy()
    }

    // ---- task lifecycle ------------------------------------------------------------------

    /**
     * Runs one task / question. [history] is the conversation so far (for follow-ups).
     * [onFinished] gets the agent's final message on the main thread (also after stop or failure).
     */
    fun startTask(goal: String, history: String = "", onFinished: ((String) -> Unit)? = null) {
        job?.cancel()
        while (conversation.inbox.tryReceive().isSuccess) { /* words meant for the previous task */ }
        job = scope.launch {
            val me = coroutineContext.job
            var result = ""
            try {
                overlay.status("Working on it…")
                result = Agent(this@AgentService, overlay, speaker, conversation.inbox, voice = conversation.active)
                    .run(goal, history)
            } catch (e: CancellationException) {
                result = "(stopped)"
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "agent failed", e)
                result = "Something went wrong. ${e.message}"
                speaker.speak(result)
            } finally {
                if (job === me) {
                    if (conversation.active) overlay.status("Listening…") else overlay.hide()
                }
                onFinished?.let { cb -> main.post { cb(result) } }
            }
        }
    }

    /** Stops the running task but keeps the conversation open (voice "stop"). */
    fun stopTask(spoken: String = "Stopped") {
        job?.cancel()
        speaker.speak(spoken)
    }

    /** STOP button: stops the task and ends the conversation. */
    fun stop() {
        job?.cancel()
        main.post { conversation.end() }
        overlay.hide()
        speaker.speak("Stopped")
    }

    // ---- eyes ----------------------------------------------------------------------------

    suspend fun snapshot(): Snapshot {
        var root = rootInActiveWindow
        var tries = 0
        while (root == null && tries++ < 5) { delay(300); root = rootInActiveWindow }
        return ScreenReader.read(root).also { last = it }
    }

    // ---- hands ---------------------------------------------------------------------------

    fun openApp(name: String): String {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(launcher, 0)
            .firstOrNull { it.loadLabel(pm).toString().contains(name, ignoreCase = true) }
            ?: return "error: no installed app matching '$name'"
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return "error: cannot launch '$name'"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(intent)
        return "opened ${match.loadLabel(pm)}"
    }

    /** The node that will actually receive a click: the nearest clickable ancestor (or the node itself). */
    private fun clickTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var t: AccessibilityNodeInfo? = node
        while (t != null && !t.isClickable) t = t.parent
        return t
    }

    /**
     * Text of the element that a tap would really hit (clickable parent + its children) plus the element
     * itself. Used to decide whether a tap is a final action like Pay / Send / Book.
     */
    fun describeTapTarget(index: Int): String {
        val node = last?.nodes?.getOrNull(index) ?: return ""
        val sb = StringBuilder()
        fun collect(n: AccessibilityNodeInfo, depth: Int) {
            if (n.isPassword) return
            n.text?.let { sb.append(it).append(' ') }
            n.contentDescription?.let { sb.append(it).append(' ') }
            n.hintText?.let { sb.append(it).append(' ') }
            if (depth < 4) for (i in 0 until n.childCount) n.getChild(i)?.let { collect(it, depth + 1) }
        }
        val target = clickTarget(node)
        if (target != null && target != node) collect(target, 0)
        collect(node, 0)
        return sb.toString().replace(Regex("\\s+"), " ").trim().take(300)
    }

    suspend fun tap(index: Int): String {
        val node = last?.nodes?.getOrNull(index) ?: return "error: no element [$index] on the last screen"
        val target = clickTarget(node)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "tapped [$index]"
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return "error: element [$index] is not on screen; scroll first"
        val dm = resources.displayMetrics
        return gestureTap(r.centerX().coerceIn(0, dm.widthPixels - 1), r.centerY().coerceIn(0, dm.heightPixels - 1))
    }

    fun typeText(index: Int, text: String, submit: Boolean): String {
        val node = last?.nodes?.getOrNull(index) ?: return "error: no element [$index] on the last screen"
        if (node.isPassword) return "error: that is a password/PIN field. Use handoff_to_user."
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "error: could not type into [$index]"
        if (submit) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return "typed into [$index], but Enter is not supported on this Android version; tap the search/send button instead"
            }
            val entered = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            return if (entered) "typed into [$index] and pressed Enter"
            else "typed into [$index], but Enter did not work; tap the search/send button instead"
        }
        return "typed into [$index]"
    }

    fun scroll(direction: String): String {
        val node = last?.nodes?.firstOrNull { it.isScrollable } ?: return "error: nothing scrollable on screen"
        val action = if (direction.equals("up", true)) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        return if (node.performAction(action)) "scrolled $direction" else "error: cannot scroll further"
    }

    fun global(action: Int): String = if (performGlobalAction(action)) "ok" else "error: action failed"

    private suspend fun gestureTap(x: Int, y: Int): String = suspendCancellableCoroutine { c ->
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50)).build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (c.isActive) c.resume("tapped at ($x,$y)") }
            override fun onCancelled(g: GestureDescription?) { if (c.isActive) c.resume("error: tap cancelled") }
        }, null)
        if (!ok && c.isActive) c.resume("error: tap rejected")
    }
}
