package com.wetrace.app.di

import android.content.Context
import com.wetrace.app.data.db.SqlCipherDecryptor
import com.wetrace.app.data.export.ExportManager
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.prefs.ArchivePreferences
import com.wetrace.app.data.repository.ArchiveRepository
import com.wetrace.app.data.source.ContextAndroidIdProvider
import com.wetrace.app.data.source.DemoDataProvider
import com.wetrace.app.data.source.RootShell
import com.wetrace.app.data.source.WeChatDataSource
import com.wetrace.app.demo.DemoProvider

/** 手动依赖容器：应用级单例，生命周期与 Application 一致。 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val preferences = ArchivePreferences(appContext)
    val rootShell = RootShell()
    val dataSource = WeChatDataSource(rootShell, ContextAndroidIdProvider(appContext))
    val decryptor = SqlCipherDecryptor()
    val demoProvider: DemoDataProvider = DemoProvider(appContext)
    val mediaRepository = MediaRepository(appContext, rootShell)
    val repository = ArchiveRepository(appContext, preferences, dataSource, demoProvider, decryptor, mediaRepository)
    val exportManager = ExportManager(appContext, repository, preferences, mediaRepository)
}
