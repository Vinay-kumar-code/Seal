package com.junkfood.seal.util

import androidx.room.Room
import com.junkfood.seal.App.Companion.applicationScope
import com.junkfood.seal.App.Companion.context
import com.junkfood.seal.database.AppDatabase
import com.junkfood.seal.database.backup.Backup
import com.junkfood.seal.database.backup.BackupUtil
import com.junkfood.seal.database.backup.BackupUtil.BackupType
import com.junkfood.seal.database.backup.BackupUtil.decodeToBackup
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.database.objects.CookieProfile
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.database.objects.OptionShortcut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object DatabaseUtil {
    private const val DATABASE_NAME = "app_database"
    private val db = Room.databaseBuilder(context, AppDatabase::class.java, DATABASE_NAME).build()
    private val dao = db.videoInfoDao()

    suspend fun insertInfoSuspend(vararg infoList: DownloadedVideoInfo) {
        infoList.forEach { dao.insertInfoDistinctByPath(it) }
    }

    fun insertInfo(vararg infoList: DownloadedVideoInfo) {
        applicationScope.launch(Dispatchers.IO) { insertInfoSuspend(*infoList) }
    }

    init {
        applicationScope.launch {
            getTemplateFlow().collect {
                if (it.isEmpty()) PreferenceUtil.initializeTemplateSample()
            }
        }
    }

    fun getDownloadHistoryFlow() = dao.getDownloadHistoryFlow()

    suspend fun getDownloadHistoryList() = dao.getDownloadHistory()

    fun getTemplateFlow() = dao.getTemplateFlow()

    fun getCookiesFlow() = dao.getCookieProfileFlow()

    fun getShortcuts() = dao.getOptionShortcuts()

    suspend fun deleteShortcut(shortcut: OptionShortcut) = dao.deleteShortcut(shortcut)

    suspend fun insertShortcut(shortcut: OptionShortcut) = dao.insertShortcut(shortcut)

    suspend fun getCookieById(id: Int) = dao.getCookieById(id)

    suspend fun deleteCookieProfile(profile: CookieProfile) = dao.deleteCookieProfile(profile)

    suspend fun insertCookieProfile(profile: CookieProfile) = dao.insertCookieProfile(profile)

    suspend fun updateCookieProfile(profile: CookieProfile) = dao.updateCookieProfile(profile)

    suspend fun getTemplateList() = dao.getTemplateList()

    suspend fun getShortcutList() = dao.getShortcutList()

    suspend fun getCookieProfileList() = dao.getCookieProfileList()

    suspend fun deleteInfoList(infoList: List<DownloadedVideoInfo>, deleteFile: Boolean = false) {
        dao.deleteInfoList(infoList)
        infoList.forEach { info -> if (deleteFile) FileUtil.deleteFile(info.videoPath) }
    }

    suspend fun getInfoById(id: Int): DownloadedVideoInfo = dao.getInfoById(id)

    suspend fun deleteInfoById(id: Int) = dao.deleteInfoById(id)

    suspend fun insertTemplate(commandTemplate: CommandTemplate) =
        dao.insertTemplate(commandTemplate)

    suspend fun updateTemplate(commandTemplate: CommandTemplate) {
        dao.updateTemplate(commandTemplate)
    }

    suspend fun importBackup(backup: Backup, types: Set<BackupType>): Int {
        var cnt = 0
        val expandedTypes =
            if (BackupType.FullBackup in types) {
                types +
                    setOf(
                        BackupType.DownloadHistory,
                        BackupType.CommandTemplate,
                        BackupType.CommandShortcut,
                        BackupType.CookieProfiles,
                        BackupType.Preferences,
                    )
            } else {
                types
            }
        backup.run {
            if (
                expandedTypes.contains(BackupType.DownloadHistory) &&
                    !downloadHistory.isNullOrEmpty()
            ) {
                val newItems =
                    BackupUtil.filterNewDownloadHistory(
                        existing = getDownloadHistoryList(),
                        incoming = downloadHistory,
                    )
                if (newItems.isNotEmpty()) {
                    dao.insertAll(newItems)
                    cnt += newItems.size
                }
            }
            if (expandedTypes.contains(BackupType.CommandTemplate) && !templates.isNullOrEmpty()) {
                val newTemplates =
                    BackupUtil.filterNewTemplates(
                        existing = getTemplateList(),
                        incoming = templates,
                    )
                if (newTemplates.isNotEmpty()) {
                    dao.importTemplates(newTemplates)
                    cnt += newTemplates.size
                }
            }
            if (expandedTypes.contains(BackupType.CommandShortcut) && !shortcuts.isNullOrEmpty()) {
                val newShortcuts =
                    BackupUtil.filterNewShortcuts(
                        existing = getShortcutList(),
                        incoming = shortcuts,
                    )
                if (newShortcuts.isNotEmpty()) {
                    dao.insertAllShortcuts(newShortcuts)
                    cnt += newShortcuts.size
                }
            }
            if (
                expandedTypes.contains(BackupType.CookieProfiles) && !cookieProfiles.isNullOrEmpty()
            ) {
                val newCookies =
                    BackupUtil.filterNewCookieProfiles(
                        existing = getCookieProfileList(),
                        incoming = cookieProfiles,
                    )
                if (newCookies.isNotEmpty()) {
                    dao.insertCookieProfiles(newCookies)
                    cnt += newCookies.size
                }
            }
            if (expandedTypes.contains(BackupType.Preferences) && preferences != null) {
                cnt += PreferenceUtil.importPreferences(preferences)
            }
        }
        return cnt
    }

    suspend fun importTemplatesFromJson(json: String): Int {
        json
            .decodeToBackup()
            .onSuccess { backup ->
                return importBackup(
                    backup = backup,
                    types = setOf(BackupType.CommandTemplate, BackupType.CommandShortcut),
                )
            }
            .onFailure { it.printStackTrace() }
        return 0
    }

    suspend fun deleteTemplateById(id: Int) = dao.deleteTemplateById(id)

    suspend fun deleteTemplates(templates: List<CommandTemplate>) = dao.deleteTemplates(templates)

    private const val TAG = "DatabaseUtil"
}
