package com.lookup.app

/** "Tap" build: includes the tap-any-word accessibility service. */
object TapMode {
    const val AVAILABLE = true
    fun isOn(): Boolean = TapLookupService.instance != null || TapWordService.instance != null
}
