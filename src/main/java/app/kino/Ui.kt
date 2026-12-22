package app.kino

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.*

fun gradient(radius: Float, vararg colors: Int) = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = radius }

/** Szklany panel z dołu. pick zwraca nową wartość wiersza albo null, żeby zamknąć. */
fun Context.sheet(title: String, labels: List<String>, values: List<String> = emptyList(), header: View? = null, pick: (Int) -> String?) {
  val d = resources.displayMetrics.density
  fun dp(v: Int) = (v * d).toInt()
  fun label(s: String, size: Float) = TextView(this).apply { text = s; textSize = size; setTextColor(Color.WHITE) }
  val dialog = Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
  val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(18), dp(16), dp(18)) }
  list.addView(label(title, 22f).apply { setPadding(dp(6), 0, 0, dp(6)) })
  header?.let { list.addView(it, -1, -2) }
  labels.forEachIndexed { i, s ->
    val value = label(values.getOrNull(i) ?: "", 13f).apply {
      background = gradient(dp(14).toFloat(), 0x887C5CFF.toInt(), 0x8820B8A6.toInt()); setPadding(dp(12), dp(4), dp(12), dp(4))
      visibility = if (values.getOrNull(i) == null) View.GONE else View.VISIBLE
    }
    val row = LinearLayout(this).apply {
      gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(14), dp(14))
      background = gradient(dp(20).toFloat(), 0x22FFFFFF, 0x0CFFFFFF)
      addView(label(s, 15f), LinearLayout.LayoutParams(0, -2, 1f)); addView(value)
      setOnClickListener { val new = pick(i); if (new == null) { dialog.dismiss() } else { value.text = new } }
    }
    list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
  }
  val panel = ScrollView(this).apply {
    background = gradient(dp(30).toFloat(), 0xEB2A2150.toInt(), 0xEB121218.toInt(), 0xF2000000.toInt()).apply { setStroke(dp(1), 0x40FFFFFF) }
    clipToOutline = true; isClickable = true; addView(list)
  }
  dialog.setContentView(FrameLayout(this).apply {
    addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(8), dp(48), dp(8), dp(8)) })
    setOnClickListener { dialog.dismiss() }
  })
  dialog.window?.apply {
    setBackgroundDrawable(ColorDrawable(0)); setLayout(-1, -1); setDimAmount(0.55f)
    setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    if (Build.VERSION.SDK_INT >= 31) { addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND); attributes = attributes.apply { blurBehindRadius = 60 } }
  }
  dialog.show()
  panel.alpha = 0f; panel.translationY = dp(260).toFloat()
  panel.animate().alpha(1f).translationY(0f).setInterpolator(DecelerateInterpolator(2f)).setDuration(340).start()
}
