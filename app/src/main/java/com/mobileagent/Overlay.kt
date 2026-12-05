package com.mobileagent

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Floating UI drawn on top of other apps (via the accessibility service, so no extra permission):
 *  - a status pill with a STOP button, always available
 *  - a confirm / hand-off dialog used for money and other irreversible steps
 */
class Overlay(private val ctx: Context, private val onStop: () -> Unit) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var pill: View? = null
    private var pillText: TextView? = null
    private var dialog: View? = null

    private fun dp(n: Int) = (n * ctx.resources.displayMetrics.density).toInt()

    private fun params(gravity: Int, width: Int = WindowManager.LayoutParams.WRAP_CONTENT) =
        WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // KEEP_SCREEN_ON: the screen stays awake for as long as the agent's overlay is showing.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            y = dp(48)
        }

    fun status(text: String) {
        main.post {
            if (pill == null) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(8), dp(8), dp(8))
                    setBackgroundColor(0xE6202020.toInt())
                }
                val label = TextView(ctx).apply {
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 14f
                    maxLines = 2
                }
                val stop = Button(ctx).apply {
                    this.text = "STOP"
                    setOnClickListener { onStop() }
                }
                row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(stop)
                wm.addView(row, params(Gravity.TOP or Gravity.CENTER_HORIZONTAL, (ctx.resources.displayMetrics.widthPixels * 0.92).toInt()))
                pill = row
                pillText = label
            }
            pillText?.text = text
        }
    }

    fun hide() {
        main.post {
            removeSafely(pill); pill = null; pillText = null
            removeSafely(dialog); dialog = null
        }
    }

    /** Hides only the status pill after [delayMs] (used for short notices like "Didn't catch that"). */
    fun hideStatusLater(delayMs: Long = 2500) {
        main.postDelayed({ removeSafely(pill); pill = null; pillText = null }, delayMs)
    }


    /** Shows [message] with a positive and optional negative button. Returns true if positive was pressed. */
    suspend fun ask(message: String, positive: String, negative: String?): Boolean =
        suspendCancellableCoroutine { cont ->
            main.post {
                removeSafely(dialog)
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(20), dp(20), dp(16))
                    setBackgroundColor(0xF2101010.toInt())
                }
                card.addView(TextView(ctx).apply {
                    text = message
                    textSize = 18f
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(0, 0, 0, dp(16))
                })
                val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                fun finish(result: Boolean) {
                    removeSafely(dialog); dialog = null
                    if (cont.isActive) cont.resume(result)
                }
                if (negative != null) {
                    buttons.addView(Button(ctx).apply {
                        text = negative
                        setOnClickListener { finish(false) }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
                buttons.addView(Button(ctx).apply {
                    text = positive
                    setOnClickListener { finish(true) }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(buttons)

                wm.addView(card, params(Gravity.CENTER, (ctx.resources.displayMetrics.widthPixels * 0.92).toInt()).apply { y = 0 })
                dialog = card
            }
            cont.invokeOnCancellation { main.post { removeSafely(dialog); dialog = null } }
        }

    private fun removeSafely(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (_: Exception) {}
    }
}
