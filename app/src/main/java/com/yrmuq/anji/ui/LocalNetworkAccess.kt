package com.yrmuq.anji.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import com.yrmuq.anji.core.plugin.ServerNetwork

internal class LocalNetworkAccess(private val activity: AppCompatActivity) {
    companion object {
        private const val REQUESTED = "local_access_requested"

        fun granted(context: Context) = Build.VERSION.SDK_INT < 37 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }

    private val prefs by lazy { activity.getSharedPreferences("network", Context.MODE_PRIVATE) }
    private var control: AnjiPillSwitch? = null
    private val request = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    @RequiresApi(37)
    fun makeSwitch(palette: AnjiUiPalette): AnjiPillSwitch =
        AnjiPillSwitch(activity, palette, granted(activity)).also { toggle ->
            control = toggle
            toggle.setOnClickListener {
                val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
                when (ServerNetwork.onToggle(granted(activity), prefs.getBoolean(REQUESTED, false),
                    activity.shouldShowRequestPermissionRationale(permission))) {
                    ServerNetwork.Action.REQUEST -> {
                        prefs.edit().putBoolean(REQUESTED, true).apply()
                        request.launch(permission)
                    }
                    ServerNetwork.Action.OPEN_SETTINGS -> activity.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", activity.packageName, null))
                    )
                }
            }
        }

    fun refresh() {
        val toggle = control ?: return
        val allowed = granted(activity)
        // A later revocation can allow a fresh request, unlike a permanent denial.
        if (allowed && prefs.contains(REQUESTED)) prefs.edit().remove(REQUESTED).apply()
        if (toggle.isChecked != allowed) toggle.setChecked(allowed, animate = true)
    }
}
