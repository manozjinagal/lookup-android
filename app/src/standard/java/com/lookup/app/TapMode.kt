package com.lookup.app

/**
 * Standard build: no accessibility service. Play Protect blocks sideloaded apps that
 * declare one on many phones, so the main APK leaves it out.
 */
object TapMode {
    const val AVAILABLE = false
    fun isOn(): Boolean = false
}
