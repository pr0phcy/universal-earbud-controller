package io.github.ekansh116.uec.diagnostics

import android.os.Build
import io.github.ekansh116.uec.BuildConfig

/**
 * Hardware and OS context included in exported diagnostic reports so every
 * observation stays tied to the exact phone and Android build tested.
 */
data class DeviceEnvironmentInfo(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val appVersion: String,
) {
    companion object {
        private val cachedCurrent: DeviceEnvironmentInfo by lazy {
            DeviceEnvironmentInfo(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                androidRelease = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            )
        }

        fun current(): DeviceEnvironmentInfo = cachedCurrent
    }
}
