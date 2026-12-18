package com.homecam.local

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import kotlin.math.roundToInt

/** Android owns navigation and launch observations. The player owns its media surface. */
internal class PhoneHome(
    context: Context,
    player: View,
    onTrial: () -> Unit,
    onDestination: (String) -> Unit
) : LinearLayout(context) {
    private val title = TextView(context)
    private val sub = TextView(context)
    private val top = LinearLayout(context)
    private val tabs = PhoneNavigation(context, onDestination)
    private var current = "home"
    private var cameraCount = -1

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.app_background))
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(16), dp(8), dp(12), dp(8))
        title.textSize = 25f
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        title.setTextColor(context.getColor(R.color.app_text))
        sub.textSize = 13f
        sub.setTextColor(context.getColor(R.color.app_muted))
        val group = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title)
            addView(sub)
        }
        top.addView(group, LayoutParams(0, -2, 1f))
        top.addView(Button(context).apply {
            text = "Launch test"
            textSize = 14f
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(context.getColor(R.color.app_accent))
            setPadding(dp(16), 0, dp(16), 0)
            background = capsule(context.getColor(R.color.app_panel), dp(24))
            setOnClickListener { onTrial() }
        })
        addView(top, LayoutParams(-1, -2))
        addView(player, LayoutParams(-1, 0, 1f))
        addView(tabs, LayoutParams(-1, -2))
        display("home")
    }

    fun immersive(enabled: Boolean) {
        top.visibility = if (enabled) GONE else VISIBLE
        tabs.visibility = top.visibility
    }

    fun cameras(count: Int) {
        cameraCount = count
        display(current)
    }

    fun display(screen: String) {
        current = screen
        tabs.select(screen)
        title.text = when (screen) {
            "settings" -> "Me"
            "timeline" -> "Recordings"
            else -> "My home"
        }
        sub.text = when (screen) {
            "settings" -> "Cameras and preferences"
            "timeline" -> "On the cameras and this phone"
            else -> when (cameraCount) {
                -1 -> "Starting local viewer…"
                0 -> "Add your first camera"
                1 -> "1 saved camera"
                else -> "$cameraCount saved cameras"
            }
        }
    }
}

private fun View.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
private fun capsule(color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius.toFloat()
}

internal class PhoneNavigation(context: Context, onDestination: (String) -> Unit) : LinearLayout(context) {
    private val items = linkedMapOf("home" to "Home", "timeline" to "Recordings", "settings" to "Me")
    private var active: String? = null

    init {
        orientation = HORIZONTAL
        setBackgroundColor(context.getColor(R.color.app_panel))
        setPadding(dp(4), dp(4), dp(4), dp(4))
        for ((key, label) in items) {
            val tab = TextView(context).apply {
                text = label
                textSize = 12f
                minHeight = dp(56)
                gravity = Gravity.CENTER
                compoundDrawablePadding = dp(3)
                setPadding(0, dp(5), 0, dp(5))
                isFocusable = true
                setOnClickListener { onDestination(key) }
            }
            addView(tab, LayoutParams(0, -2, 1f))
        }
    }

    fun select(destination: String) {
        if (destination == active || destination !in items) return
        active = destination
        items.keys.forEachIndexed { index, key ->
            val tab = getChildAt(index) as TextView
            tab.isSelected = destination == key
            val tint = context.getColor(if (tab.isSelected) R.color.app_accent else R.color.app_muted)
            tab.setTextColor(tint)
            tab.setTypeface(Typeface.DEFAULT, if (tab.isSelected) Typeface.BOLD else Typeface.NORMAL)
            tab.setCompoundDrawablesWithIntrinsicBounds(null, phoneNavIcon(context, key, tint), null, null)
        }
    }
}

/** The primary result is intentionally independent of the rolling diagnostic logs. */
internal fun launchSheet(
    context: Context, trial: LaunchTrial, showReport: () -> Unit
): AlertDialog {
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(6))
    }
    fun label(value: String, size: Float, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(context.getColor(if (bold) R.color.app_text else R.color.app_muted))
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }
    content.addView(label(trial.headline(), 21f, true))
    val times = LinearLayout(context)
    for ((caption, value) in listOf("First preview" to trial.firstMs(), "All previews" to trial.allMs())) {
        val group = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = capsule(context.getColor(R.color.app_soft), dp(14))
            addView(label(caption, 12f))
            addView(label(LaunchTrial.time(value), 18f, true))
        }
        times.addView(group, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = content.dp(4) })
    }
    content.addView(times)
    content.addView(label(trial.report().lines().drop(2).dropLast(2).joinToString("\n"), 14f))
    content.addView(label("Times start when this screen was created. A dash means no measurement. The default network alone cannot prove an offline connection.", 13f))
    content.addView(label("Try an offline launch", 16f, true))
    content.addView(label("Keep both cameras connected to the hotspot. With other internet access off, reopen the app after a safe force-stop. Keep Home visible until both previews move or 30 seconds pass. Keep app data and restore connectivity afterwards.", 14f))
    val surface = ScrollView(context).apply {
        setBackgroundColor(context.getColor(R.color.app_panel))
        addView(content)
    }
    return AlertDialog.Builder(context)
        .setTitle("Launch test")
        .setView(surface)
        .setPositiveButton("Done", null)
        .setNegativeButton("Copy", null)
        .setNeutralButton("Details") { _, _ -> showReport() }
        .create().apply {
            setOnShowListener {
                getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("MiCam launch", trial.report()))
                    Toast.makeText(context, "Launch result copied", Toast.LENGTH_SHORT).show()
                }
            }
        }
}

private fun phoneNavIcon(context:Context,target:String,color:Int):android.graphics.drawable.Drawable{
    val size=(23*context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    val bitmap=android.graphics.Bitmap.createBitmap(size,size,android.graphics.Bitmap.Config.ARGB_8888)
    bitmap.density=context.resources.displayMetrics.densityDpi
    val canvas=android.graphics.Canvas(bitmap)
    canvas.scale(size/24f,size/24f)
    val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{this.color=color;style=android.graphics.Paint.Style.STROKE;strokeWidth=1.8f;strokeCap=android.graphics.Paint.Cap.ROUND;strokeJoin=android.graphics.Paint.Join.ROUND}
    val path=android.graphics.Path()
    when(target){
        "home"->{path.moveTo(3f,10f);path.lineTo(12f,3f);path.lineTo(21f,10f);path.lineTo(21f,21f);path.lineTo(15f,21f);path.lineTo(15f,14f);path.lineTo(9f,14f);path.lineTo(9f,21f);path.lineTo(3f,21f);path.close();canvas.drawPath(path,paint)}
        "timeline"->{canvas.drawRoundRect(3f,5f,21f,21f,3f,3f,paint);canvas.drawLine(7f,3f,7f,8f,paint);canvas.drawLine(17f,3f,17f,8f,paint);canvas.drawLine(3f,10f,21f,10f,paint);for(y in listOf(14f,18f))for(x in listOf(7f,13f))canvas.drawLine(x,y,x+3f,y,paint)}
        else->{canvas.drawCircle(12f,7f,4f,paint);canvas.drawArc(4f,13f,20f,27f,180f,180f,false,paint)}
    }
    return android.graphics.drawable.BitmapDrawable(context.resources,bitmap).apply{setBounds(0,0,size,size)}
}
