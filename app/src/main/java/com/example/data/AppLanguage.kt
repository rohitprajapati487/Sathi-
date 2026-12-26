package com.example.data

import android.content.Context

enum class AppLanguage(
    val code: String,
    val displayName: String,
    val shortLabel: String,
    val speechLocale: String,
    val ttsLanguage: String,
    val ttsRegion: String,
    val aiInstruction: String
) {
    AUTO(
        code = "auto",
        displayName = "Auto (Same as me)",
        shortLabel = "Auto",
        speechLocale = "en-IN",
        ttsLanguage = "en",
        ttsRegion = "IN",
        aiInstruction = "Match the exact language/style the user uses (Hindi, Hinglish, English, or regional Indian language)."
    ),
    HINGLISH(
        code = "hinglish",
        displayName = "Hinglish",
        shortLabel = "Hinglish",
        speechLocale = "en-IN",
        ttsLanguage = "en",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural, friendly Hinglish (Hindi written in Roman script)."
    ),
    HINDI(
        code = "hi",
        displayName = "हिन्दी (Hindi)",
        shortLabel = "हिन्दी",
        speechLocale = "hi-IN",
        ttsLanguage = "hi",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in clean, natural Hindi (Devanagari script)."
    ),
    ENGLISH(
        code = "en",
        displayName = "English",
        shortLabel = "English",
        speechLocale = "en-IN",
        ttsLanguage = "en",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in clear, natural English."
    ),
    MARATHI(
        code = "mr",
        displayName = "मराठी (Marathi)",
        shortLabel = "मराठी",
        speechLocale = "mr-IN",
        ttsLanguage = "mr",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural Marathi (Devanagari script)."
    ),
    GUJARATI(
        code = "gu",
        displayName = "ગુજરાતી (Gujarati)",
        shortLabel = "ગુજરાતી",
        speechLocale = "gu-IN",
        ttsLanguage = "gu",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural Gujarati."
    ),
    BENGALI(
        code = "bn",
        displayName = "বাংলা (Bengali)",
        shortLabel = "বাংলা",
        speechLocale = "bn-IN",
        ttsLanguage = "bn",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural Bengali."
    ),
    TAMIL(
        code = "ta",
        displayName = "தமிழ் (Tamil)",
        shortLabel = "தமிழ்",
        speechLocale = "ta-IN",
        ttsLanguage = "ta",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural Tamil."
    ),
    TELUGU(
        code = "te",
        displayName = "తెలుగు (Telugu)",
        shortLabel = "తెలుగు",
        speechLocale = "te-IN",
        ttsLanguage = "te",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural Telugu."
    ),
    PUNJABI(
        code = "pa",
        displayName = "ਪੰਜਾਬੀ (Punjabi)",
        shortLabel = "ਪੰਜਾਬੀ",
        speechLocale = "pa-IN",
        ttsLanguage = "pa",
        ttsRegion = "IN",
        aiInstruction = "ALWAYS reply in natural Punjabi (Gurmukhi script)."
    );

    companion object {
        fun fromCode(code: String?): AppLanguage {
            if (code.isNullOrBlank()) return AUTO
            return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: AUTO
        }
    }
}

object LanguageStore {
    private const val PREFS_NAME = "saathi_prefs"
    private const val KEY_LANGUAGE = "app_language_code"

    fun load(context: Context): AppLanguage {
        val code = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE, AppLanguage.AUTO.code)
        return AppLanguage.fromCode(code)
    }

    fun save(context: Context, language: AppLanguage) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE, language.code)
            .apply()
    }
}
