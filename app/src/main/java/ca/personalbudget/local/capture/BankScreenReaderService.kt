package ca.personalbudget.local.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class BankScreenReaderService : AccessibilityService() {
    private var control: TextView? = null
    private var manager: WindowManager? = null
    private val supported = setOf("com.scotiabank.banking", "com.td", "com.wealthsimple.trade")

    override fun onServiceConnected() {
        super.onServiceConnected()
        manager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg in supported) showControl() else if (pkg == packageName) removeControl()
    }

    override fun onInterrupt() { removeControl() }

    private fun showControl() {
        if (control != null) return
        val button = TextView(this).apply {
            text = "Read transactions"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(24, 18, 24, 18)
            minHeight = 58
            minWidth = 176
            isClickable = true
            isFocusable = false
            background = GradientDrawable().apply {
                setColor(Color.rgb(13, 75, 78))
                cornerRadius = 48f
                setStroke(2, Color.WHITE)
            }
            elevation = 16f
            setOnClickListener {
                Toast.makeText(this@BankScreenReaderService, "Reading visible transactions…", Toast.LENGTH_SHORT).show()
                capture()
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 18
            y = 110
        }
        runCatching {
            manager?.addView(button, params)
            control = button
        }
    }

    private fun removeControl() {
        control?.let { runCatching { manager?.removeView(it) } }
        control = null
    }

    private fun capture() {
        val root = rootInActiveWindow
        val source = root?.packageName?.toString().orEmpty()
        if (source !in supported) {
            save("Could not access the active banking screen. Keep the transaction list open and retry.", source)
            Toast.makeText(this, "Could not read the active bank screen.", Toast.LENGTH_LONG).show()
            return
        }
        val values = mutableListOf<String>()
        if (collect(root, values, 0)) {
            save("Capture stopped: this screen appears to contain sign-in or password fields. Open the transaction list first.", source)
            Toast.makeText(this, "Sign-in screen detected. Open transactions first.", Toast.LENGTH_LONG).show()
            return
        }
        val result = values.distinct().joinToString("\n").take(20000)
        val output = if (result.isBlank()) "No readable text was exposed. The bank app may restrict accessibility access." else result
        save(output, source)
        Toast.makeText(
            this,
            if (result.isBlank()) "No readable text found on this screen." else "Screen text captured. Return to Personal Wealth to review it.",
            Toast.LENGTH_LONG
        ).show()
        control?.text = "Captured ✓"
        control?.postDelayed({ control?.text = "Read transactions" }, 1600)
    }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int): Boolean {
        if (node == null || depth > 35) return false
        val cls = node.className?.toString().orEmpty()
        val values = listOf(node.text?.toString(), node.contentDescription?.toString()).filterNotNull()
        val combined = values.joinToString(" ").lowercase(Locale.ROOT)
        if (cls.contains("EditText", true) || listOf("password", "passcode", "sign in", "log in", "login", "security code", "one-time code", "verification code").any { combined.contains(it) }) return true
        if (node.isVisibleToUser) values.forEach { value ->
            val clean = value.trim()
            if (clean.isNotEmpty() && clean.length <= 300 && clean !in out) out.add(clean)
        }
        for (i in 0 until node.childCount) if (collect(node.getChild(i), out, depth + 1)) return true
        return false
    }

    private fun save(value: String, source: String) {
        getSharedPreferences("screen_reader", MODE_PRIVATE).edit()
            .putString("last_screen_text", value)
            .putString("last_source_package", source)
            .putLong("last_capture_at", System.currentTimeMillis())
            .apply()
    }
}
