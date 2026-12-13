package ai.nuphos.phonecontrol

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Instrumentation restarts the app and disconnects its accessibility service.
// Launch this debug-only fixture from adb to exercise the user's actual service.
class InputFixtureActivity : Activity() {
    private val scope = MainScope()
    private var pasteOnly = false
    private var pasteCount = 0

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // This fixture deliberately exercises platform EditText accessibility and paste actions.
    @android.annotation.SuppressLint("AppCompatCustomView")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val field = object : EditText(this) {
            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT && pasteOnly) return false
                if (action == AccessibilityNodeInfo.ACTION_PASTE) pasteCount++
                return super.performAccessibilityAction(action, arguments)
            }
        }
        field.id = android.R.id.edit
        field.hint = "A01"
        field.showSoftInputOnFocus = false
        if (intent.getBooleanExtra("manual", false)) {
            val list = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(40, 150, 40, 150)
                addView(field)
                addView(android.widget.CheckBox(context).apply {
                    setText(R.string.paste_only)
                    setOnCheckedChangeListener { _, checked -> pasteOnly = checked }
                })
                addView(android.widget.CheckBox(context).apply {
                    setText(R.string.limit_input)
                    setOnCheckedChangeListener { _, checked ->
                        field.filters = if (checked) arrayOf(InputFilter.LengthFilter(2)) else emptyArray()
                    }
                })
                repeat(40) { i ->
                    addView(android.widget.TextView(context).apply {
                        text = getString(R.string.fixture_row, i + 1)
                        setPadding(0, 50, 0, 50)
                    })
                }
            }
            setContentView(android.widget.ScrollView(this).apply { addView(list) })
            return
        }
        if (intent.getBooleanExtra("tools", false)) {
            if (savedInstanceState == null) scope.launch {
                try {
                    verifyPhoneTools()
                    Log.i(TAG, "PASS phone tools")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.e(TAG, "FAIL phone tools", failure)
                } finally {
                    finish()
                }
            } else finish()
            return
        }
        setContentView(field)
        field.requestFocus()
        if (savedInstanceState != null) return
        scope.launch {
            try {
                delay(600)
                val service = checkNotNull(PhoneAccessibilityService.connected) { "Accessibility service not connected" }
                val screen = ScreenActions(service) { service.rootInActiveWindow }
                val expected = "设备 A01，温度 26.5℃"
                for (paste in listOf(false, true)) {
                    pasteOnly = paste
                    field.setText(if (paste) "A01" else "")
                    delay(200)
                    val node = screen.waitFor("android:id/edit")
                    check(node.packageName == packageName && field.hasWindowFocus())
                    screen.replaceText(node, expected)
                    check(field.text.toString() == expected)
                    check(pasteCount == if (paste) 1 else 0)
                    Log.i(TAG, "PASS input pasteOnly=$paste")
                }
                pasteOnly = false
                field.text.clear()
                field.filters = arrayOf(InputFilter.LengthFilter(2))
                delay(200)
                val node = screen.waitFor("android:id/edit")
                check(node.packageName == packageName && field.hasWindowFocus())
                val failure = try {
                    screen.replaceText(node, expected)
                    null
                } catch (e: IllegalStateException) {
                    e
                }
                check(failure != null && field.text.toString() == "设备" && pasteCount == 1)
                Log.i(TAG, "PASS partial input stopped without paste")
                calculator(screen)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(TAG, "FAIL", failure)
            } finally {
                finish()
            }
        }
    }

    private suspend fun ScreenActions.waitFor(id: String, expected: String? = null): AccessibilityNodeInfo {
        repeat(50) {
            val current = root()?.findAccessibilityNodeInfosByViewId(id)?.lastOrNull { it.isVisibleToUser }
            if (current != null && (expected == null || current.text?.toString()?.replace(",", "") == expected)) {
                return current
            }
            delay(100)
        }
        error("Missing visible node $id or expected value $expected")
    }

    private suspend fun calculator(screen: ScreenActions) {
        val calc = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
        val component = checkNotNull(calc.resolveActivity(packageManager))
        check(component.packageName == "com.miui.calculator")
        startActivity(Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val prefix = "com.miui.calculator:id/"
        delay(900)
        val keys = listOf("digit_1", "digit_2", "digit_8", "op_mul", "digit_3", "digit_6", "btn_equal_s")
        for (key in keys) {
            val button = screen.waitFor(prefix + key)
            check(!hasWindowFocus())
            screen.click(button)
            delay(220)
            if (key == "digit_1") screen.waitFor(prefix + "expression", "1")
        }
        screen.waitFor(prefix + "expression", "128×36")
        screen.waitFor(prefix + "result", "= 4608")
        Log.i(TAG, "PASS background calculator 128 × 36 = 4608")
    }

    private companion object { const val TAG = "NuphosProbe" }
}
