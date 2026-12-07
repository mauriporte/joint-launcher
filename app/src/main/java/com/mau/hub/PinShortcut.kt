package com.mau.hub

import android.app.Activity
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Bundle

/**
 * Another app asks Home to pin a shortcut: a browser's "Add to home screen" / "Install app" (Vivaldi's web apps arrive
 * this way). Accepted at once, no dialog: the shortcut then shows among your apps (Apps.pinned), where Remove unpins it.
 */
class PinShortcut : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 26) runCatching {
            val req = getSystemService(LauncherApps::class.java).getPinItemRequest(intent)
            if (req != null && req.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT && req.isValid && req.accept()) {
                // the phone has no icon grid: a new web app also joins its Home list (Phone.home(), same prefs and key format)
                req.shortcutInfo?.takeIf { BuildConfig.FLAVOR == "phone" }?.let { info ->
                    val prefs = getSharedPreferences("hub", MODE_PRIVATE)
                    val home = prefs.getString("phone_home", "").orEmpty().split('\n').filter { it.isNotEmpty() }
                    prefs.edit().putString("phone_home", (home + "${Apps.PINNED}${info.`package`}/${info.id}").distinct().joinToString("\n")).apply()
                }
                toast("Added “${req.shortcutInfo?.shortLabel ?: "shortcut"}” to your apps")
            }
        }
        finish()
    }
}
