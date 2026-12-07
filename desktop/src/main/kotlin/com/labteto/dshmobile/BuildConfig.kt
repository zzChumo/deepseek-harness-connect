package com.labteto.dshmobile

/**
 * The fields the sources read from the Android build config. The version is the one the port was
 * cut from (the Android app's `dshVersionName` fallback in app/build.gradle.kts).
 */
object BuildConfig {
    const val VERSION_NAME: String = "0.25.1-Pre_Release-1"
    const val DEBUG: Boolean = true
    const val APPLICATION_ID: String = "com.labteto.dshmobile"
}
