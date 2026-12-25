package com.wetrace.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.wetrace.app.WeTraceApplication
import com.wetrace.app.ui.archive.ArchiveViewModel
import com.wetrace.app.ui.brands.BrandListViewModel
import com.wetrace.app.ui.chat.ChatDetailViewModel
import com.wetrace.app.ui.export.ExportViewModel
import com.wetrace.app.ui.home.ConversationsViewModel
import com.wetrace.app.ui.search.SearchViewModel

/** 所有 ViewModel 的构造入口；依赖来自 Application 级 AppContainer。 */
object AppViewModelFactory : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        val application = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as? WeTraceApplication
            ?: throw IllegalStateException("Application 未初始化为 WeTraceApplication")
        val container = application.container
        return when {
            modelClass.isAssignableFrom(ArchiveViewModel::class.java) ->
                ArchiveViewModel(container.repository, container.demoProvider, container.preferences) as T
            modelClass.isAssignableFrom(ExportViewModel::class.java) ->
                ExportViewModel(container.exportManager, container.preferences, application.applicationContext) as T
            modelClass.isAssignableFrom(ConversationsViewModel::class.java) ->
                ConversationsViewModel(container.repository, container.mediaRepository) as T
            modelClass.isAssignableFrom(SearchViewModel::class.java) ->
                SearchViewModel(container.repository, container.mediaRepository) as T
            modelClass.isAssignableFrom(BrandListViewModel::class.java) ->
                BrandListViewModel(
                    container.repository,
                    container.mediaRepository,
                    extras.createSavedStateHandle(),
                ) as T
            modelClass.isAssignableFrom(ChatDetailViewModel::class.java) ->
                ChatDetailViewModel(
                    container.repository,
                    container.mediaRepository,
                    extras.createSavedStateHandle(),
                ) as T
            else -> throw IllegalArgumentException("未知的 ViewModel 类型：${modelClass.name}")
        }
    }
}
