package com.yrmuq.anji.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.yrmuq.anji.R
import com.yrmuq.anji.core.plugin.DeepSeekConfig
import com.yrmuq.anji.core.plugin.ServerNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class LocalNetworkAccess(private val activity: AppCompatActivity) {
    companion object {
        private const val EXPLAINED = "local_access_explained"
        private const val REQUESTED = "local_access_requested"

        fun granted(context: Context) = Build.VERSION.SDK_INT < 37 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

        fun explained(context: Context) =
            context.getSharedPreferences("network", Context.MODE_PRIVATE).getBoolean(EXPLAINED, false)
    }

    private val prefs by lazy { activity.getSharedPreferences("network", Context.MODE_PRIVATE) }
    private var render: () -> Unit = {}
    private var lookup: Job? = null
    private val request = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { render() }

    fun refresh(config: DeepSeekConfig) {
        lookup?.cancel()
        if (Build.VERSION.SDK_INT < 37) return
        render()
        if (granted(activity) || !config.enabled || !config.hasConnectionDetails || explained(activity)) return
        lookup = activity.lifecycleScope.launch {
            val local = withContext(Dispatchers.IO) { ServerNetwork.needsPermission(config.serverUrl) }
            if (local && !granted(activity) && !explained(activity) &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) explain()
        }
    }

    private fun explain() {
        if (Build.VERSION.SDK_INT < 37 || granted(activity)) return
        prefs.edit().putBoolean(EXPLAINED, true).apply()
        AlertDialog.Builder(activity)
            .setTitle(R.string.local_title)
            .setMessage(R.string.local_explanation)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.local_request) { _, _ ->
                prefs.edit().putBoolean(REQUESTED, true).apply()
                request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }.show()
    }

    fun controls(palette: AnjiUiPalette): View {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (Build.VERSION.SDK_INT < 37) return box.apply { visibility = View.GONE }
        val status = TextView(activity).apply {
            setTextColor(palette.text)
            val pad = (resources.displayMetrics.density * 10).toInt()
            setPadding(0, pad, 0, pad)
        }
        box.addView(status)
        val allow = AnjiUiComponents.makePillButton(activity, palette,
            activity.getString(R.string.local_request), PillButtonVariant.SECONDARY, ::explain)
        val open = AnjiUiComponents.makePillButton(activity, palette,
            activity.getString(R.string.local_settings), PillButtonVariant.SECONDARY) {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.packageName, null)))
        }
        box.addView(allow)
        box.addView(open)
        render = {
            val access = ServerNetwork.access(granted(activity), prefs.getBoolean(REQUESTED, false),
                activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK))
            status.setText(if (access == ServerNetwork.Access.GRANTED) R.string.local_allowed else R.string.local_unavailable)
            allow.visibility = if (access == ServerNetwork.Access.REQUEST) View.VISIBLE else View.GONE
            open.visibility = if (access == ServerNetwork.Access.OPEN_SETTINGS) View.VISIBLE else View.GONE
        }
        render()
        return box
    }
}
