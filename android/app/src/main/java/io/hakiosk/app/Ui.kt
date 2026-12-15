package io.hakiosk.app

import android.app.Activity
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Tiny helpers for the plain, code-built forms (setup and settings). */
class Form(private val activity: Activity) {
    private val dp = activity.resources.displayMetrics.density
    val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (24 * dp).toInt()
        setPadding(pad, pad, pad, pad)
    }
    val root = ScrollView(activity).apply {
        setBackgroundColor(Color.parseColor("#111418"))
        addView(column)
    }

    fun title(text: String) = add(TextView(activity).apply {
        this.text = text; textSize = 26f; setTextColor(Color.WHITE); setPadding(0, 0, 0, (12 * dp).toInt())
    })

    fun text(text: String, size: Float = 15f, color: Int = Color.parseColor("#C8CDD3")) = add(TextView(activity).apply {
        this.text = text; textSize = size; setTextColor(color); setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
    })

    fun field(label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        text(label, 13f)
        return add(EditText(activity).apply {
            setText(value); inputType = type; setTextColor(Color.WHITE); setSingleLine()
        })
    }

    fun toggle(label: String, value: Boolean) = add(Switch(activity).apply {
        text = label; isChecked = value; setTextColor(Color.WHITE); textSize = 16f
        setPadding(0, (12 * dp).toInt(), 0, (12 * dp).toInt())
    })

    fun button(label: String, onClick: () -> Unit) = add(Button(activity).apply {
        text = label; setOnClickListener { onClick() }
    })

    fun <T : View> add(v: T): T { column.addView(v); return v }
}
