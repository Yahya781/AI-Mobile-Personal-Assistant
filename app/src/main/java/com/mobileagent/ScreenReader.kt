package com.mobileagent

import android.view.accessibility.AccessibilityNodeInfo

/** A numbered, text-only view of the current screen that Claude can reason about. */
class Snapshot(
    val packageName: String,
    val text: String,
    val nodes: List<AccessibilityNodeInfo>
)

object ScreenReader {
    private const val MAX_NODES = 120
    private const val MAX_LABEL = 80

    fun read(root: AccessibilityNodeInfo?): Snapshot {
        if (root == null) return Snapshot("", "(no active window)", emptyList())

        val nodes = ArrayList<AccessibilityNodeInfo>()
        val sb = StringBuilder()

        fun walk(n: AccessibilityNodeInfo) {
            if (nodes.size >= MAX_NODES || !n.isVisibleToUser) return

            val label = labelOf(n)
            val interesting = label.isNotEmpty() || n.isClickable || n.isEditable || n.isScrollable
            if (interesting) {
                val idx = nodes.size
                nodes.add(n)
                val cls = n.className?.toString()?.substringAfterLast('.') ?: "View"
                val flags = buildList {
                    if (n.isClickable) add("clickable")
                    if (n.isEditable) add("editable")
                    if (n.isScrollable) add("scrollable")
                    if (n.isChecked) add("checked")
                }.joinToString(",")
                val idHint = n.viewIdResourceName?.substringAfterLast('/')?.takeIf { label.isEmpty() }
                sb.append('[').append(idx).append("] ").append(cls)
                if (label.isNotEmpty()) sb.append(" \"").append(label).append('"')
                if (idHint != null) sb.append(" id=").append(idHint)
                if (flags.isNotEmpty()) sb.append(" (").append(flags).append(')')
                sb.append('\n')
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it) }
        }
        walk(root)

        return Snapshot(root.packageName?.toString() ?: "", sb.toString().ifBlank { "(empty screen)" }, nodes)
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        // Never expose password / PIN fields to the model.
        if (n.isPassword) return "[hidden - password/PIN field, user must fill]"
        // Empty strings (not just nulls) must fall through to the next source.
        val raw = n.text?.toString()?.takeIf { it.isNotBlank() }
            ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: n.hintText?.toString()?.takeIf { it.isNotBlank() }
            ?: ""
        return raw.replace('\n', ' ').trim().take(MAX_LABEL)
    }
}
