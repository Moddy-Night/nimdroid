package com.nimdroid.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * All settings stay on the phone. The API key is encrypted with a key from the Android Keystore.
 * The app has android:allowBackup="false", so the key is not copied to a cloud backup.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    var onboardingDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING, value).apply()

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var visionModel: String
        get() = prefs.getString(KEY_VISION_MODEL, DEFAULT_VISION_MODEL)!!.ifBlank { DEFAULT_VISION_MODEL }
        set(value) = prefs.edit().putString(KEY_VISION_MODEL, value.trim()).apply()

    var asrFunctionId: String
        get() = prefs.getString(KEY_ASR_FUNCTION, DEFAULT_ASR_FUNCTION)!!.ifBlank { DEFAULT_ASR_FUNCTION }
        set(value) = prefs.edit().putString(KEY_ASR_FUNCTION, value.trim()).apply()

    /** Cached model name returned by the last successful function lookup. */
    var asrFunctionName: String
        get() = prefs.getString(KEY_ASR_FUNCTION_NAME, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_ASR_FUNCTION_NAME, value.trim()).apply()

    /** Function ids that returned NOT_FOUND; never tried again. */
    var deadAsrFunctionIds: Set<String>
        get() = prefs.getStringSet(KEY_DEAD_ASR, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_DEAD_ASR, value).apply()

    fun markAsrFunctionDead(id: String) {
        if (id.isBlank()) return
        val cur = deadAsrFunctionIds.toMutableSet()
        if (cur.add(id.trim())) deadAsrFunctionIds = cur
    }

    fun isAsrFunctionDead(id: String): Boolean = id.trim() in deadAsrFunctionIds

    var asrHost: String
        get() = prefs.getString(KEY_ASR_HOST, DEFAULT_ASR_HOST)!!.ifBlank { DEFAULT_ASR_HOST }
        set(value) = prefs.edit().putString(KEY_ASR_HOST, value.trim()).apply()

    /** auto, ar, en or fr */
    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "auto") ?: "auto"
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    var minimizeAfterStart: Boolean
        get() = prefs.getBoolean(KEY_MINIMIZE, true)
        set(value) = prefs.edit().putBoolean(KEY_MINIMIZE, value).apply()

    /** Draw the 3D mascot in the overlay. Falls back to the text pill when it is off or unsupported. */
    var character3d: Boolean
        get() = prefs.getBoolean(KEY_CHARACTER_3D, true)
        set(value) = prefs.edit().putBoolean(KEY_CHARACTER_3D, value).apply()

    companion object {
        private const val FILE = "nimdroid_settings"
        private const val KEY_ONBOARDING = "onboarding_done"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_VISION_MODEL = "vision_model"
        private const val KEY_ASR_FUNCTION = "asr_function_id"
        private const val KEY_ASR_FUNCTION_NAME = "asr_function_name"
        private const val KEY_DEAD_ASR = "dead_asr_function_ids"
        private const val KEY_ASR_HOST = "asr_host"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_MINIMIZE = "minimize"
        private const val KEY_CHARACTER_3D = "character_3d"

        const val DEFAULT_VISION_MODEL = "nvidia/nemotron-3_5-super-vl-120b-a12b"
        // Resolved at runtime via NvidiaFunctionLookup; left empty so a stale id is never used.
        const val DEFAULT_ASR_FUNCTION = ""
        const val STALE_ASR_FUNCTION = "b702f636-f60c-4a3d-a6f4-f3568c13bd7d"
        const val DEFAULT_ASR_HOST = "grpc.nvcf.nvidia.com:443"
    }
}
