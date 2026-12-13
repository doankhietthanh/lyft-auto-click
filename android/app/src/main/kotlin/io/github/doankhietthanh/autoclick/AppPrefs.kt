package io.github.doankhietthanh.autoclick

import android.content.Context
import android.content.SharedPreferences

object AppPrefs {
    private const val FILE = "settings"
    const val KEY_STOP_BEFORE_RESERVE = "stop_before_reserve"

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Test mode is on until the user turns it off explicitly. */
    fun stopBeforeReserve(context: Context): Boolean = prefs(context).getBoolean(KEY_STOP_BEFORE_RESERVE, true)

    fun setStopBeforeReserve(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_STOP_BEFORE_RESERVE, value).apply()
    }
}
