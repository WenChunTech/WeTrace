package com.wetrace.app.data.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** 联系人（含公众号/服务号/群聊/系统账号）的检索分类。 */
enum class ContactCategory(val label: String) {
    USER("用户"),
    GROUP("群聊"),
    OFFICIAL("公众号"),
    SERVICE("服务号"),
    OTHER("其他");

    /** 公众号与服务号在会话列表里折叠为二级入口（与微信一致）。 */
    val isFoldable: Boolean get() = this == OFFICIAL || this == SERVICE

    val folderTitle: String
        get() = when (this) {
            OFFICIAL -> "公众号"
            SERVICE -> "服务号"
            else -> label
        }

    companion object {
        val folderCategories: List<ContactCategory> = listOf(OFFICIAL, SERVICE)
    }
}

/**
 * 依据微信 rcontact / bizinfo 元数据对联系人归类。
 * 纯函数，便于在 JVM 单测覆盖各种边界。
 */
object ContactClassifier {
    private val SYSTEM_USERNAMES = setOf(
        "filehelper", "qqmail", "notifymessage", "officialaccounts", "fmessage",
        "medianote", "newsapp", "floatbottle", "shakeapp", "lbsapp", "masssendapp",
        "feedsapp", "voipapp", "voicevoipapp", "voiceinputapp", "linkedinplugin",
        "qqfriend", "facebookapp", "qmessage", "downloaderapp", "opencustomerservicemsg",
        "appbrand_notify_message", "appbrandcustomerservicemsg",
    )

    fun classify(
        username: String,
        contactType: Int = 0,
        verifyFlag: Int = 0,
        bizType: Int? = null,
    ): ContactCategory {
        val name = username.trim()
        return when {
            name.isEmpty() -> ContactCategory.OTHER
            name.endsWith("@chatroom") -> ContactCategory.GROUP
            name.startsWith("gh_") && name.endsWith("@app") -> ContactCategory.OTHER
            name.endsWith("@openim") || name.endsWith("@kefu.openim") ||
                name.endsWith("@qqim") || name.endsWith("@fakeuser") -> ContactCategory.OTHER
            name.startsWith("fake_") -> ContactCategory.OTHER
            // bizinfo.type：0 = 订阅号/公众号，1 = 服务号；微信团队等系统服务号也在此列。
            bizType == 1 -> ContactCategory.SERVICE
            name.startsWith("gh_") || (verifyFlag and 8) != 0 -> ContactCategory.OFFICIAL
            name in SYSTEM_USERNAMES -> ContactCategory.OTHER
            contactType == 33 || contactType == 24 || contactType == 2081 -> ContactCategory.OTHER
            else -> ContactCategory.USER
        }
    }
}

/** 会话与搜索共用的消息类型分组。 */
enum class MessageCategory(
    val label: String,
    val sqlTypes: List<Int> = emptyList(),
    val exclude: Boolean = false,
) {
    ALL("全部"),
    TEXT("文本", listOf(1)),
    IMAGE("图片", listOf(3)),
    VOICE("语音", listOf(34)),
    VIDEO("视频", listOf(43)),
    FILE("文件/链接", listOf(49)),
    OTHER("其他", listOf(1, 3, 34, 43, 49), exclude = true);

    fun matches(type: Int): Boolean = when {
        this == ALL -> true
        exclude -> type !in sqlTypes
        else -> type in sqlTypes
    }
}

/**
 * 导出与搜索使用的时间范围：预设范围（全部/近一周/近一个月/近三个月/近半年/今年）或自定义起止日期。
 * 预设范围为滚动窗口（按自然周/月向前推算，如“近一个月”= 一个月前同一时刻至今）；
 * 自定义范围按本地日期计算，包含开始日期 0 点至结束日期次日 0 点（左闭右开）。
 */
data class DateRange(
    val key: String,
    val label: String,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
) {
    val isAll: Boolean get() = key == KEY_ALL
    val isCustom: Boolean get() = key == KEY_CUSTOM

    fun startMillis(now: Long = System.currentTimeMillis()): Long? {
        val zone = ZoneId.systemDefault()
        return when (key) {
            KEY_ALL -> null
            KEY_LAST_WEEK -> now.minusPeriod(zone) { it.minusWeeks(1) }
            KEY_LAST_MONTH -> now.minusPeriod(zone) { it.minusMonths(1) }
            KEY_LAST_3_MONTHS -> now.minusPeriod(zone) { it.minusMonths(3) }
            KEY_LAST_6_MONTHS -> now.minusPeriod(zone) { it.minusMonths(6) }
            KEY_THIS_YEAR -> Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                .with(TemporalAdjusters.firstDayOfYear())
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
            KEY_CUSTOM -> startDate?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
            else -> null
        }
    }

    /** 自定义范围的结束边界（不含）：结束日期次日 0 点；预设范围不设上界。 */
    fun endMillisExclusive(): Long? {
        if (key != KEY_CUSTOM) return null
        val end = endDate ?: return null
        return end.plusDays(1)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    }

    private fun Long.minusPeriod(zone: ZoneId, op: (java.time.ZonedDateTime) -> java.time.ZonedDateTime): Long =
        op(Instant.ofEpochMilli(this).atZone(zone)).toInstant().toEpochMilli()

    companion object {
        const val KEY_ALL = "ALL"
        const val KEY_LAST_WEEK = "LAST_WEEK"
        const val KEY_LAST_MONTH = "LAST_MONTH"
        const val KEY_LAST_3_MONTHS = "LAST_3_MONTHS"
        const val KEY_LAST_6_MONTHS = "LAST_6_MONTHS"
        const val KEY_THIS_YEAR = "THIS_YEAR"
        const val KEY_CUSTOM = "CUSTOM"

        /** 旧版本保存的 key，恢复时映射到新的预设。 */
        private const val LEGACY_KEY_LAST_7_DAYS = "LAST_7_DAYS"
        private const val LEGACY_KEY_LAST_30_DAYS = "LAST_30_DAYS"

        val ALL = DateRange(KEY_ALL, "全部时间")
        val LAST_WEEK = DateRange(KEY_LAST_WEEK, "近一周")
        val LAST_MONTH = DateRange(KEY_LAST_MONTH, "近一个月")
        val LAST_3_MONTHS = DateRange(KEY_LAST_3_MONTHS, "近三个月")
        val LAST_6_MONTHS = DateRange(KEY_LAST_6_MONTHS, "近半年")
        val THIS_YEAR = DateRange(KEY_THIS_YEAR, "今年")

        /** 快捷筛选与下拉菜单中展示的预设范围（不含自定义）。 */
        val PRESETS: List<DateRange> = listOf(ALL, LAST_WEEK, LAST_MONTH, LAST_3_MONTHS, LAST_6_MONTHS, THIS_YEAR)

        fun custom(start: LocalDate, end: LocalDate): DateRange {
            val from = if (start <= end) start else end
            val to = if (start <= end) end else start
            return DateRange(KEY_CUSTOM, customLabel(from, to), from, to)
        }

        fun customLabel(start: LocalDate, end: LocalDate): String = when {
            start == end -> "${start.year}年${start.monthValue}月${start.dayOfMonth}日"
            start.year == end.year ->
                "${start.year}年${start.monthValue}月${start.dayOfMonth}日 – ${end.monthValue}月${end.dayOfMonth}日"
            else ->
                "${start.year}年${start.monthValue}月${start.dayOfMonth}日 – " +
                    "${end.year}年${end.monthValue}月${end.dayOfMonth}日"
        }

        /** 从保存的 key / ISO 日期恢复范围，异常值回退为全部时间。 */
        fun fromKey(key: String?, start: String?, end: String?): DateRange = when (key) {
            KEY_LAST_WEEK, LEGACY_KEY_LAST_7_DAYS -> LAST_WEEK
            KEY_LAST_MONTH, LEGACY_KEY_LAST_30_DAYS -> LAST_MONTH
            KEY_LAST_3_MONTHS -> LAST_3_MONTHS
            KEY_LAST_6_MONTHS -> LAST_6_MONTHS
            KEY_THIS_YEAR -> THIS_YEAR
            KEY_CUSTOM -> {
                val from = runCatching { start?.takeIf { it.isNotBlank() }?.let(LocalDate::parse) }.getOrNull()
                val to = runCatching { end?.takeIf { it.isNotBlank() }?.let(LocalDate::parse) }.getOrNull()
                if (from != null && to != null) custom(from, to) else ALL
            }
            else -> ALL
        }
    }
}

/** 解析后消息的展示类别，同时决定导出时的类型文案。 */
enum class MessageKind(val label: String) {
    TEXT("文本"),
    IMAGE("图片"),
    VOICE("语音"),
    VIDEO("视频"),
    STICKER("表情"),
    FILE("文件"),
    LINK("链接"),
    APP("应用消息"),
    SYSTEM("系统消息"),
    OTHER("其他"),
}

enum class ExportFormat(
    val label: String,
    val description: String,
    val extension: String,
    val mimeType: String,
) {
    HTML(
        label = "HTML 网页",
        description = "单文件网页归档，保留聊天气泡与头像；开启媒体服务器时非文本媒体改用远程地址加载",
        extension = "html",
        mimeType = "text/html",
    ),
    SVG(
        label = "SVG 矢量图",
        description = "可缩放的矢量长图，支持切换会话与搜索；开启媒体服务器时头像、表情与图片改用远程地址",
        extension = "svg",
        mimeType = "image/svg+xml",
    ),
    PNG(
        label = "长图图片",
        description = "聊天记录长图（PNG），包含头像、气泡、图片、表情、视频封面、语音与文件/链接卡片；内容过长时自动分页为多张，不设页数上限",
        extension = "png",
        mimeType = "image/png",
    ),
    EXCEL(
        label = "Excel 工作簿",
        description = ".xlsx 单个文件含聊天记录与会话概览；图片、表情、视频封面内嵌缩略图，语音/视频可附远程播放链接；内容不设上限，超长自动续行或续分工作表",
        extension = "xlsx",
        mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    ),
    CSV(
        label = "CSV 表格",
        description = "单个带 BOM 的 UTF-8 文本文件，可用 Excel、WPS、Numbers 打开",
        extension = "csv",
        mimeType = "text/csv",
    ),
}

/** 导出或搜索的条件；talkers 为 null 表示全部会话。 */
data class ExportQuery(
    val talkers: List<String>? = null,
    val keyword: String? = null,
    val category: MessageCategory = MessageCategory.ALL,
    val dateRange: DateRange = DateRange.ALL,
    val fileStem: String = "聊天记录",
)

data class MessageFilter(
    val talkers: List<String>? = null,
    val keyword: String? = null,
    val category: MessageCategory = MessageCategory.ALL,
    val dateRange: DateRange = DateRange.ALL,
    /** 仅用于导出预览：限制每个会话读取的消息条数，正式导出保持 null。 */
    val limit: Int? = null,
)

data class ArchiveInfo(
    val sourcePath: String,
    val sourceLabel: String,
    val importedAt: Long,
    val messageCount: Int,
    val conversationCount: Int,
    val firstMessageAt: Long?,
    val lastMessageAt: Long?,
    val snapshotBytes: Long,
    val archiveBytes: Long,
    val uin: String?,
    val keySource: String,
    val snapshotSha256: String,
    val isDemo: Boolean = false,
    val accountDir: String = "",
) {
    /** 旧版归档没有单独保存 accountDir，可由源数据库路径（.../MicroMsg/<hash>/EnMicroMsg.db）推导。 */
    val resolvedAccountDir: String
        get() = accountDir.ifBlank {
            if (sourcePath.contains('/')) sourcePath.substringBeforeLast('/') else ""
        }
}

/** 图片消息的本地媒体线索；原图与缩略图均按 hash 定位。 */
data class ImageContent(
    val hash: String? = null,
    val md5: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val fileSize: Long = 0L,
)

data class VoiceContent(
    val fileName: String = "",
    val durationMs: Int = 0,
) {
    val durationSeconds: Int get() = ((durationMs + 500) / 1000).coerceAtLeast(1)
}

data class VideoContent(
    val fileName: String = "",
    val durationSeconds: Int = 0,
    val thumbName: String? = null,
)

data class StickerContent(
    val md5: String = "",
    val description: String = "",
    val width: Int = 0,
    val height: Int = 0,
    /** 微信 CDN 上的表情地址（来自 appmsg type=8 的 emojiinfo）；本机 emoji 目录缺失时用于按需下载。 */
    val remoteUrls: List<String> = emptyList(),
)

data class QuoteContent(
    val senderName: String = "",
    val snippet: String = "",
    val type: Int = 0,
)

/** type=49 应用消息的结构化内容（链接、文件、小程序、引用、转账、接龙等）。 */
data class AppContent(
    val appType: Int = 0,
    val title: String = "",
    val description: String = "",
    val url: String = "",
    val source: String = "",
    val sourceUser: String = "",
    val fileExt: String = "",
    val totalLen: Long = 0L,
    val thumbHash: String? = null,
    val quote: QuoteContent? = null,
    val label: String = "应用消息",
) {
    val isMiniProgram: Boolean get() = appType == 33 || appType == 36
    val isLink: Boolean get() = appType == 5
    val isFile: Boolean get() = appType == 6
    val isQuote: Boolean get() = appType == 57
    val isChatHistory: Boolean get() = appType == 19
    val isTransfer: Boolean get() = appType == 2000 || appType == 2001
    val isSolitaire: Boolean get() = appType == 53
    val isChannel: Boolean get() = appType == 51 || appType == 62 || appType == 63
}

data class ArchiveStats(
    val messageCount: Int,
    val conversationCount: Int,
    val firstMessageAt: Long?,
    val lastMessageAt: Long?,
)

data class ConversationSummary(
    val talker: String,
    val displayName: String,
    val messageCount: Int,
    val lastTimestamp: Long,
    val lastPreview: String,
    val lastType: Int,
    val lastIsSend: Boolean,
    val isGroup: Boolean,
    val unreadCount: Int = 0,
    val category: ContactCategory = ContactCategory.USER,
)

/** 公众号 / 服务号在会话列表中的折叠入口。 */
data class ConversationFolder(
    val category: ContactCategory,
    val accountCount: Int,
    val unreadCount: Int,
    val lastTimestamp: Long,
    val lastPreview: String,
)

/** 联系人搜索结果（用户 / 群聊 / 公众号 / 服务号 / 其他）。 */
data class ContactSearchItem(
    val username: String,
    val displayName: String,
    val nickname: String = "",
    val remark: String = "",
    val alias: String = "",
    val category: ContactCategory = ContactCategory.USER,
    val messageCount: Int = 0,
    val unreadCount: Int = 0,
    val lastTimestamp: Long? = null,
) {
    val hasConversation: Boolean get() = messageCount > 0
}

data class ContactSearchPage(
    val total: Int,
    val items: List<ContactSearchItem>,
    val hasMore: Boolean,
    val counts: Map<ContactCategory, Int> = emptyMap(),
)

data class ChatMessage(
    val id: Long,
    val talker: String,
    val type: Int,
    val isSend: Boolean,
    val timestamp: Long,
    val senderId: String?,
    val senderName: String,
    val rawContent: String,
    val text: String,
    val kind: MessageKind,
    val image: ImageContent? = null,
    val voice: VoiceContent? = null,
    val video: VideoContent? = null,
    val sticker: StickerContent? = null,
    val app: AppContent? = null,
)

data class SearchHit(
    val conversationName: String,
    val talker: String,
    val isGroup: Boolean,
    val message: ChatMessage,
)

data class SearchPage(
    val total: Int,
    val items: List<SearchHit>,
    val hasMore: Boolean,
)

data class ExportConversation(
    val talker: String,
    val displayName: String,
    val isGroup: Boolean,
    val messageCount: Int,
    val lastTimestamp: Long,
    val lastPreview: String = "",
)

/** 导出记录中的一个文件（PNG 长图分页时会有多个）。 */
data class ExportFileRef(
    val fileName: String,
    val uri: String,
)

data class ExportRecord(
    val id: String,
    val fileName: String,
    val format: ExportFormat,
    val uri: String,
    val createdAt: Long,
    val sizeBytes: Long,
    val messageCount: Int,
    val conversationCount: Int,
    val scopeLabel: String,
    /** PNG 长图分页导出的总页数（其他格式恒为 1）。 */
    val pageCount: Int = 1,
    /** 分页导出时第 2 页及之后的文件；首个文件仍保存在 fileName / uri。 */
    val extraFiles: List<ExportFileRef> = emptyList(),
    /** 媒体服务器上传摘要（未启用媒体服务器时为空）。 */
    val remoteSummary: String = "",
) {
    val fileCount: Int get() = 1 + extraFiles.size

    /** 全部导出文件（首个文件在前）。 */
    val allFiles: List<ExportFileRef>
        get() = listOf(ExportFileRef(fileName, uri)) + extraFiles
}

enum class ImportStage(val label: String) {
    LOCATE("定位微信数据"),
    CREDENTIALS("读取账号与密钥材料"),
    SNAPSHOT("创建只读快照"),
    DECRYPT("校验口令并解密"),
    VERIFY("校验明文库完整性"),
    INDEX("建立本地搜索索引"),
    DONE("归档就绪"),
}

sealed interface ImportState {
    data object Idle : ImportState
    data class Running(
        val stage: ImportStage,
        val fraction: Float?,
        val detail: String,
    ) : ImportState
    data class Success(val info: ArchiveInfo) : ImportState
    data class Failed(
        val message: String,
        val hint: String,
        val needsManualPassword: Boolean = false,
        val needsRoot: Boolean = false,
    ) : ImportState
}
