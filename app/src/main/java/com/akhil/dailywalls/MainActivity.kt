package com.akhil.dailywalls

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.work.WorkManager

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var batteryBtn: Button
    private lateinit var tasteText: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }
    }

    private fun label(t: String, size: Float = 14f, bold: Boolean = false, top: Int = 16) = TextView(this).apply {
        text = t
        textSize = size
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(top), 0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Scheduler.ensure(this)
        val sp = Prefs.sp(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(56), dp(20), dp(48))
        }
        root.addView(label("Daily Walls", 26f, bold = true, top = 0))
        status = label("", 14f, top = 6)
        root.addView(status)

        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(380))
                .apply { topMargin = dp(14) }
        }
        root.addView(preview)

        root.addView(button("Skip to next (without disliking)") {
            sp.edit().putBoolean("busy", true).apply()
            WallWidget.refresh(this)
            Scheduler.runNow(this, "next")
            refresh()
        })
        root.addView(button("Save current wallpaper to Gallery") {
            Toast.makeText(this, if (Gallery.save(this)) "Saved to Gallery" else "Nothing to save yet", Toast.LENGTH_SHORT).show()
        })
        batteryBtn = button("Allow running in background (needed for midnight change)") {
            @Suppress("BatteryLife")
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }
        root.addView(batteryBtn)

        root.addView(label("Mood", 17f, bold = true, top = 24))
        root.addView(label("Used for the next wallpapers. Change it any time.", 13f, top = 4))
        val group = RadioGroup(this)
        Taste.Mood.values().forEachIndexed { i, m ->
            group.addView(RadioButton(this).apply {
                id = 1000 + i
                text = m.label
                isChecked = Taste.mood(this@MainActivity) == m
            })
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            Taste.Mood.values().getOrNull(checkedId - 1000)?.let { Taste.setMood(this, it) }
        }
        root.addView(group)

        root.addView(label("What it has learned", 17f, bold = true, top = 24))
        root.addView(label("Heart on the widget = like. Next = don't like it, so similar ones get skipped.", 13f, top = 4))
        tasteText = label("", 14f, top = 8)
        root.addView(tasteText)
        root.addView(button("Forget everything it learned") {
            Taste.reset(this)
            refresh()
            Toast.makeText(this, "Taste reset", Toast.LENGTH_SHORT).show()
        })

        root.addView(label("Safety", 17f, bold = true, top = 24))
        root.addView(label(
            "Downloads only from Pinterest's image servers over HTTPS. Each file is checked to be a real image, " +
                "size-limited, then re-drawn into a fresh clean JPEG before use. Nothing downloaded is ever opened, " +
                "run or installed.",
            13f, top = 4
        ))

        root.addView(label("Add the widget", 17f, bold = true, top = 24))
        root.addView(label(
            "1. Long-press your Spotify widget → Create stack.\n" +
                "2. Add \"Daily Walls\" (the pill) and \"Daily Walls · blank\".\n" +
                "3. Swipe the stack: Spotify → wallpaper pill → blank (hidden).",
            14f, top = 6
        ))

        root.addView(label("Themes", 17f, bold = true, top = 24))
        root.addView(label("One per line:  Name | Pinterest search words. Order = daily rotation.", 13f, top = 4))
        val themesEdit = EditText(this).apply {
            setText(sp.getString("themes", Themes.DEFAULT))
            textSize = 13f
            minLines = 8
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        root.addView(themesEdit)
        root.addView(button("Save themes") {
            sp.edit().putString("themes", themesEdit.text.toString()).apply()
            Toast.makeText(this, "Themes saved", Toast.LENGTH_SHORT).show()
        })
        root.addView(button("Reset themes to default") {
            sp.edit().remove("themes").apply()
            themesEdit.setText(Themes.DEFAULT)
        })

        setContentView(ScrollView(this).apply { addView(root) })

        if (sp.getString("lastDate", null) == null) {
            sp.edit().putBoolean("busy", true).apply()
            Scheduler.runNow(this, "auto")
        }
        val wm = WorkManager.getInstance(this)
        wm.getWorkInfosForUniqueWorkLiveData("next").observe(this) { refresh() }
        wm.getWorkInfosForUniqueWorkLiveData("auto").observe(this) { refresh() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val sp = Prefs.sp(this)
        val theme = sp.getString("curTheme", null)
        status.text = when {
            sp.getBoolean("busy", false) -> "Getting a wallpaper from Pinterest…"
            theme == null -> "No wallpaper yet. Check your internet and tap Next."
            else -> "Today: $theme · Day ${sp.getInt("day", 1)}\n${sp.getString("curSize", "")} · Ultra HD · changes after 12:00 AM"
        }
        val f = Engine.currentFile(this)
        if (f.exists()) {
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 4 })
                ?.let { preview.setImageBitmap(it) }
        }
        tasteText.text = Taste.summary(this)
        val pm = getSystemService(PowerManager::class.java)
        batteryBtn.visibility =
            if (pm.isIgnoringBatteryOptimizations(packageName)) android.view.View.GONE else android.view.View.VISIBLE
    }
}
