package com.junkfood.seal.database.backup

import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.database.objects.CookieProfile
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.database.objects.OptionShortcut
import kotlinx.serialization.Serializable

@Serializable
data class PreferencesBackup(
    val booleans: Map<String, Boolean> = emptyMap(),
    val ints: Map<String, Int> = emptyMap(),
    val strings: Map<String, String> = emptyMap(),
    val longs: Map<String, Long> = emptyMap(),
)

@Serializable
data class Backup(
    val templates: List<CommandTemplate>? = null,
    val shortcuts: List<OptionShortcut>? = null,
    val downloadHistory: List<DownloadedVideoInfo>? = null,
    val cookieProfiles: List<CookieProfile>? = null,
    val preferences: PreferencesBackup? = null,
)
