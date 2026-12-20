package io.github.freeform

import android.content.SharedPreferences

const val PACKAGE = "io.github.freeform"
const val SYSTEM_UI = "com.android.systemui"
const val APP_LIST = "$PACKAGE.LAUNCHERS"
const val OPEN = "$PACKAGE.OPEN"
const val GROUP = "windows"

data class Config(
    val enabled: Boolean = true,
    val density: Int = 100,
    val width: Int = 70,
    val height: Int = 112,
    val locked: Boolean = true,
    val edge: Boolean = true,
    val headsUp: Boolean = true,
    val notification: Boolean = true,
    val ongoingNotifications: Boolean = false,
    val openShare: Boolean = false,
    val openLogin: Boolean = false,
    val sidebar: Boolean = true,
    val right: Boolean = true,
    val position: Int = 45,
    val wideRight: Boolean = right,
    val widePosition: Int = position,
    val names: Boolean = true,
    val apps: List<String> = emptyList(),
) {
    fun save(p: SharedPreferences) {
        p.edit()
            .putBoolean("enabled", enabled)
            .putInt("density", density)
            .putInt("width", width)
            .putInt("height", height)
            .putBoolean("locked", locked)
            .putBoolean("freeform_edge_pin_enabled", edge)
            .putBoolean("freeform_heads_up_pull_enabled", headsUp)
            .putBoolean("notification", notification)
            .putBoolean("ongoingNotifications", ongoingNotifications)
            .putBoolean("openShare", openShare)
            .putBoolean("openLogin", openLogin)
            .putBoolean("sidebar", sidebar)
            .putBoolean("right", right)
            .putInt("position", position)
            .putBoolean("wideRight", wideRight)
            .putInt("widePosition", widePosition)
            .putBoolean("names", names)
            .putString("apps", apps.joinToString(","))
            .apply()
    }

    companion object {
        fun load(p: SharedPreferences) =
            Config(
                p.getBoolean("enabled", true),
                p.getInt("density", 100),
                p.getInt("width", 70),
                p.getInt("height", 112),
                p.getBoolean("locked", true),
                p.getBoolean("freeform_edge_pin_enabled", true),
                p.getBoolean("freeform_heads_up_pull_enabled", true),
                p.getBoolean("notification", true),
                p.getBoolean("ongoingNotifications", false),
                p.getBoolean("openShare", false),
                p.getBoolean("openLogin", false),
                p.getBoolean("sidebar", true),
                p.getBoolean("right", true),
                p.getInt("position", 45),
                p.getBoolean("wideRight", p.getBoolean("right", true)),
                p.getInt("widePosition", p.getInt("position", 45)),
                p.getBoolean("names", true),
                p.getString("apps", "")!!.split(',').filter(String::isNotEmpty),
            )
    }
}
