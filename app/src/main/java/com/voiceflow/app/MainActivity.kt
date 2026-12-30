package com.voiceflow.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusBadge: TextView
    private lateinit var micPermBtn: Button
    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var promptInput: EditText
    private lateinit var bubbleSwitch: Switch
    private var keyVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(GeminiClient.PREFS_NAME, MODE_PRIVATE)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F111A"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(36))
        }

        // Handle Android 15 edge-to-edge status/navigation bar insets
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val topInset: Int
            val bottomInset: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                topInset = bars.top
                bottomInset = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottomInset = insets.systemWindowInsetBottom
            }
            view.setPadding(0, topInset, 0, bottomInset)
            insets
        }

        // Header Row
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }

        val title = TextView(this).apply {
            text = "VoiceFlow"
            textSize = 26f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        statusBadge = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }

        headerRow.addView(title)
        headerRow.addView(statusBadge)
        root.addView(headerRow)

        // Card 1: Setup & Permissions
        val setupCard = makeCard().apply {
            addView(makeSectionTitle("1. Setup"))

            micPermBtn = makeButton("Grant Microphone Permission", "#2B2F4A").apply {
                setOnClickListener { requestNeededPermissions() }
            }
            addView(micPermBtn, marginBottom(10))

            val accBtn = makeButton("Open Accessibility Settings", "#6C5CE7").apply {
                setOnClickListener {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            addView(accBtn, marginBottom(8))

            addView(TextView(this@MainActivity).apply {
                text = "Android 13+: If VoiceFlow is greyed out in Accessibility, go to Settings > Apps > VoiceFlow > ⋮ (top right) > Allow restricted settings."
                textSize = 12f
                setTextColor(Color.parseColor("#9CA3AF"))
            }, marginBottom(14))

            val toggleRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            toggleRow.addView(TextView(this@MainActivity).apply {
                text = "Show Floating Mic Bubble"
                textSize = 15f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            bubbleSwitch = Switch(this@MainActivity).apply {
                isChecked = prefs.getBoolean(GeminiClient.KEY_BUBBLE_VISIBLE, true)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(GeminiClient.KEY_BUBBLE_VISIBLE, checked).apply()
                    VoiceAccessibilityService.refreshBubbleVisibility()
                }
            }
            toggleRow.addView(bubbleSwitch)
            addView(toggleRow)
        }
        root.addView(setupCard, marginBottom(16))

        // Card 2: Gemini Configuration
        val apiCard = makeCard().apply {
            addView(makeSectionTitle("2. Gemini API"))

            addView(makeLabel("API Key (from aistudio.google.com)"))
            val keyRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            apiKeyInput = makeInput("AIza...").apply {
                setText(prefs.getString(GeminiClient.KEY_API, ""))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val toggleVisBtn = makeButton("Show", "#2B2F4A").apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener {
                    keyVisible = !keyVisible
                    apiKeyInput.inputType = if (keyVisible) {
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    } else {
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    }
                    apiKeyInput.setSelection(apiKeyInput.text.length)
                    text = if (keyVisible) "Hide" else "Show"
                }
            }
            keyRow.addView(apiKeyInput)
            keyRow.addView(toggleVisBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) })
            addView(keyRow, marginBottom(12))

            addView(makeLabel("Model"))
            modelInput = makeInput(GeminiClient.DEFAULT_MODEL).apply {
                setText(prefs.getString(GeminiClient.KEY_MODEL, GeminiClient.DEFAULT_MODEL))
            }
            addView(modelInput, marginBottom(12))

            addView(makeLabel("Cleanup Instructions"))
            promptInput = makeInput("Cleanup prompt...").apply {
                setText(prefs.getString(GeminiClient.KEY_PROMPT, GeminiClient.DEFAULT_PROMPT))
                minLines = 4
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            addView(promptInput, marginBottom(14))

            val saveBtn = makeButton("Save Settings", "#10B981").apply {
                setOnClickListener {
                    prefs.edit()
                        .putString(GeminiClient.KEY_API, apiKeyInput.text.toString().trim())
                        .putString(
                            GeminiClient.KEY_MODEL,
                            modelInput.text.toString().trim().ifEmpty { GeminiClient.DEFAULT_MODEL }
                        )
                        .putString(
                            GeminiClient.KEY_PROMPT,
                            promptInput.text.toString().trim().ifEmpty { GeminiClient.DEFAULT_PROMPT }
                        )
                        .apply()
                    Toast.makeText(this@MainActivity, "Settings saved", Toast.LENGTH_SHORT).show()
                }
            }
            addView(saveBtn)
        }
        root.addView(apiCard, marginBottom(16))

        // Card 3: Quick Test Area
        val testCard = makeCard().apply {
            addView(makeSectionTitle("3. Test Dictation"))
            addView(makeInput("Tap here, then tap the floating mic bubble to speak...").apply {
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            })
        }
        root.addView(testCard)

        scroll.addView(root)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val active = VoiceAccessibilityService.instance != null
        statusBadge.text = if (active) "SERVICE ON" else "SERVICE OFF"
        statusBadge.setTextColor(Color.WHITE)
        statusBadge.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.parseColor(if (active) "#10B981" else "#F59E0B"))
        }

        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        micPermBtn.text = if (hasMic) "Microphone Permission Granted ✓" else "Grant Microphone Permission"
        micPermBtn.background = roundedRect(if (hasMic) "#1E3A2F" else "#2B2F4A", 12)
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        requestPermissions(perms.toTypedArray(), 1001)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun roundedRect(hexColor: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(hexColor))
        }
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect("#1A1D2E", 16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
    }

    private fun makeSectionTitle(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(12))
        }
    }

    private fun makeLabel(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 0, 0, dp(4))
        }
    }

    private fun makeInput(hintText: String): EditText {
        return EditText(this).apply {
            hint = hintText
            setHintTextColor(Color.parseColor("#6B7280"))
            setTextColor(Color.WHITE)
            textSize = 14f
            background = roundedRect("#0F111A", 10)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
    }

    private fun makeButton(label: String, hexColor: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedRect(hexColor, 12)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
    }

    private fun marginBottom(dpVal: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(dpVal)
        }
    }
}
