package io.github.novakr12.diascope

import android.app.Activity
import android.app.Dialog
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

private const val WIDEST_PANEL = 520

class BottomPanel(private val activity: Activity, layout: Int) : Dialog(activity, R.style.Theme_Diascope_Panel) {
    val view: View = layoutInflater.inflate(layout, null)

    override fun show() {
        setContentView(view)
        val window = checkNotNull(window)
        val metrics = activity.resources.displayMetrics
        val widest = (WIDEST_PANEL * metrics.density).toInt()
        window.setLayout(minOf(metrics.widthPixels, widest), ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.BOTTOM)
        if (Build.VERSION.SDK_INT >= 30) {
            window.attributes = window.attributes.apply { fitInsetsTypes = 0 }
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            val bars = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.updatePadding(bottom = view.paddingBottom + (bars?.bottom ?: 0))
        }
        super.show()
    }
}
