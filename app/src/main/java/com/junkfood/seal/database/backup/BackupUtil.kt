package com.junkfood.seal.database.backup

import android.content.Context
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.database.objects.CookieProfile
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.database.objects.OptionShortcut
import com.junkfood.seal.util.DatabaseUtil
import com.junkfood.seal.util.PreferenceUtil
import java.util.Date
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object BackupUtil {
    private val format = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun filterNewDownloadHistory(
        existing: List<DownloadedVideoInfo>,
        incoming: List<DownloadedVideoInfo>,
    ): List<DownloadedVideoInfo> =
        incoming
            .filterNot { candidate ->
                existing.any { current ->
                    current.videoPath == candidate.videoPath &&
                        current.videoUrl == candidate.videoUrl
                }
            }
            .map { it.copy(id = 0) }

    fun filterNewTemplates(
        existing: List<CommandTemplate>,
        incoming: List<CommandTemplate>,
    ): List<CommandTemplate> =
        incoming
            .filterNot { candidate ->
                existing.any { current ->
                    current.name == candidate.name && current.template == candidate.template
                }
            }
            .map { it.copy(id = 0) }

    fun filterNewShortcuts(
        existing: List<OptionShortcut>,
        incoming: List<OptionShortcut>,
    ): List<OptionShortcut> =
        incoming
            .filterNot { candidate ->
                existing.any { current -> current.option == candidate.option }
            }
            .map { it.copy(id = 0) }

    fun filterNewCookieProfiles(
        existing: List<CookieProfile>,
        incoming: List<CookieProfile>,
    ): List<CookieProfile> =
        incoming
            .filterNot { candidate ->
                existing.any { current ->
                    current.url == candidate.url && current.content == candidate.content
                }
            }
            .map { it.copy(id = 0) }

    suspend fun exportTemplatesToJson() =
        exportTemplatesToJson(
            templates = DatabaseUtil.getTemplateList(),
            shortcuts = DatabaseUtil.getShortcutList(),
        )

    fun exportTemplatesToJson(
        templates: List<CommandTemplate>,
        shortcuts: List<OptionShortcut>,
    ): String {
        return format.encodeToString(Backup(templates = templates, shortcuts = shortcuts))
    }

    suspend fun exportFullBackupToJson(
        downloadHistory: List<DownloadedVideoInfo>? = null,
        includeTemplates: Boolean = true,
        includeCookies: Boolean = false,
        includePreferences: Boolean = true,
    ): String {
        val history = downloadHistory ?: DatabaseUtil.getDownloadHistoryList()
        return format.encodeToString(
            Backup(
                templates = if (includeTemplates) DatabaseUtil.getTemplateList() else null,
                shortcuts = if (includeTemplates) DatabaseUtil.getShortcutList() else null,
                downloadHistory = history,
                cookieProfiles = if (includeCookies) DatabaseUtil.getCookieProfileList() else null,
                preferences = if (includePreferences) PreferenceUtil.exportPreferences() else null,
            )
        )
    }

    fun List<DownloadedVideoInfo>.toJsonString(): String {
        return format.encodeToString(Backup(downloadHistory = this))
    }

    fun List<DownloadedVideoInfo>.toURLListString(): String {
        return this.map { it.videoUrl }.joinToString(separator = "\n") { it }
    }

    fun String.decodeToBackup(): Result<Backup> {
        return format.runCatching { decodeFromString<Backup>(this@decodeToBackup) }
    }

    fun getDownloadHistoryExportFilename(context: Context): String {
        return listOf(
                context.getString(R.string.app_name),
                App.packageInfo.versionName.toString(),
                Date().toString(),
            )
            .joinToString(separator = "-") { it }
    }

    enum class BackupDestination {
        File,
        Clipboard,
    }

    enum class BackupType {
        DownloadHistory,
        URLList,
        CommandTemplate,
        CommandShortcut,
        CookieProfiles,
        Preferences,
        FullBackup,
    }
}
