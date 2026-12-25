package com.wetrace.app.data.media

/** 内置表情图片的来源目录。 */
enum class EmojiSource {
    /** `files/public/emoji/newemoji` 下的 PNG：微信新版小黄脸，静态图片。 */
    NEWEMOJI,
    /** `files/public/emoji/emoji_anim` 下的 wxam：经典表情（按 `/::)` 等代码映射）的 WXGF 动画。 */
    ANIM,
    /** `files/public/emoji/qqemoji` 下的 wxam：经典表情按顺序编号的 WXGF 动画。 */
    QQ,
}

data class EmojiRef(val source: EmojiSource, val fileName: String) {
    val key: String get() = "${source.name}:$fileName"
}

/** 一段聊天文本拆分后的片段：普通文本或内置表情。 */
sealed interface EmojiSegment {
    data class Text(val text: String) : EmojiSegment
    data class Emoji(val token: String, val ref: EmojiRef) : EmojiSegment
}

/**
 * 微信内置表情映射表：把消息文本中的 `[裂开]`、`[微笑]`、`/::)` 等标记映射到本机微信目录里的表情资源。
 * 纯数据对象，便于单元测试。
 */
class EmojiCatalog(val tokens: Map<String, EmojiRef>) {
    private val byFirstChar: Map<Char, List<String>> = tokens.keys
        .groupBy { it.first() }
        .mapValues { (_, keys) -> keys.sortedByDescending { it.length } }

    val isEmpty: Boolean get() = tokens.isEmpty()

    /** 把文本拆成普通文本与表情片段；无法识别的 `[xxx]` 原样保留在文本中。 */
    fun split(text: String): List<EmojiSegment> {
        if (text.isEmpty() || tokens.isEmpty()) return listOf(EmojiSegment.Text(text))
        val result = ArrayList<EmojiSegment>()
        val buffer = StringBuilder()
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            val keys = byFirstChar[ch]
            var matched: String? = null
            if (keys != null) {
                for (key in keys) {
                    if (text.regionMatches(index, key, 0, key.length)) {
                        matched = key
                        break
                    }
                }
            }
            if (matched != null) {
                if (buffer.isNotEmpty()) {
                    result += EmojiSegment.Text(buffer.toString())
                    buffer.setLength(0)
                }
                result += EmojiSegment.Emoji(matched, tokens.getValue(matched))
                index += matched.length
            } else {
                buffer.append(ch)
                index++
            }
        }
        if (buffer.isNotEmpty()) result += EmojiSegment.Text(buffer.toString())
        return result
    }
}

object BuiltinEmojiCatalog {
    private val CDATA = Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL)
    private val EMOJI_BLOCK = Regex("<emoji>(.*?)</emoji>", RegexOption.DOT_MATCHES_ALL)
    private val ITEM_BLOCK = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)

    /**
     * 合并三套映射（优先级从低到高）：
     * 1. 经典表情中文名 `[微笑]` → `qqemoji/<index>.wxam`；
     * 2. `panel/emoji-anim.xml` 的代码/键 → `emoji_anim/<name>.wxam`（`/::)` → `Smile.wxam`）；
     * 3. `newemoji/newemoji-config.xml` 的中文/英文名 → `newemoji/<fileName>.png`（新版表情优先）。
     */
    fun build(newEmojiXml: String?, animXml: String?): EmojiCatalog {
        val tokens = LinkedHashMap<String, EmojiRef>()
        ClassicEmoji.NAMES.forEachIndexed { index, names ->
            names.forEach { name -> tokens["[$name]"] = EmojiRef(EmojiSource.QQ, "$index.wxam") }
        }
        parseAnimConfig(animXml).forEach { (key, fileName) ->
            tokens[key] = EmojiRef(EmojiSource.ANIM, fileName)
        }
        parseNewEmojiConfig(newEmojiXml).forEach { (token, fileName) ->
            tokens[token] = EmojiRef(EmojiSource.NEWEMOJI, fileName)
        }
        return EmojiCatalog(tokens)
    }

    /** 解析 `newemoji-config.xml`：`key` / `cn-value` / `qq-value` / `tw-value` / `en-value` 均映射到同一张 PNG。 */
    fun parseNewEmojiConfig(xml: String?): Map<String, String> {
        if (xml.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (block in EMOJI_BLOCK.findAll(xml)) {
            val body = block.groupValues[1]
            val fileName = tagValue(body, "fileName")
            if (fileName.isBlank()) continue
            for (tag in listOf("key", "cn-value", "qq-value", "tw-value", "th-value", "en-value")) {
                val value = tagValue(body, tag)
                if (value.startsWith("[") && value.endsWith("]") && value.length in 3..24) {
                    result[value] = fileName
                }
            }
        }
        return result
    }

    /** 解析 `panel/emoji-anim.xml`：`<key>`（经典代码 `/::)` 或新版键 `[Packet]`）→ `<animFile>`。 */
    fun parseAnimConfig(xml: String?): Map<String, String> {
        if (xml.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (item in ITEM_BLOCK.findAll(xml)) {
            val body = item.groupValues[1]
            val key = tagValue(body, "key")
            val animFile = tagValue(body, "animFile")
            if (key.isBlank() || animFile.isBlank()) continue
            if (key.startsWith("[") || key.startsWith("/:")) {
                result[key] = animFile
            }
        }
        return result
    }

    private fun tagValue(block: String, tag: String): String {
        val match = Regex("<$tag>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(block) ?: return ""
        val raw = match.groupValues[1]
        return CDATA.find(raw)?.groupValues?.get(1)?.trim() ?: raw.trim()
    }
}

/** 微信经典表情中文名，顺序与 `qqemoji/0.wxam` … `qqemoji/104.wxam` 一一对应。 */
object ClassicEmoji {
    val NAMES: List<List<String>> = listOf(
        listOf("微笑"), listOf("撇嘴"), listOf("色"), listOf("发呆"), listOf("得意"),
        listOf("流泪"), listOf("害羞"), listOf("闭嘴"), listOf("睡"), listOf("大哭"),
        listOf("尴尬"), listOf("发怒"), listOf("调皮"), listOf("呲牙"), listOf("惊讶"),
        listOf("难过"), listOf("酷"), listOf("冷汗"), listOf("抓狂"), listOf("吐"),
        listOf("偷笑"), listOf("可爱", "愉快"), listOf("白眼"), listOf("傲慢"), listOf("饥饿"),
        listOf("困"), listOf("惊恐"), listOf("流汗"), listOf("憨笑"), listOf("悠闲"),
        listOf("奋斗"), listOf("咒骂"), listOf("疑问"), listOf("嘘"), listOf("晕"),
        listOf("疯了"), listOf("衰"), listOf("骷髅"), listOf("敲打"), listOf("再见"),
        listOf("擦汗"), listOf("抠鼻"), listOf("鼓掌"), listOf("糗大了"), listOf("坏笑"),
        listOf("左哼哼"), listOf("右哼哼"), listOf("哈欠"), listOf("鄙视"), listOf("委屈"),
        listOf("快哭了"), listOf("阴险"), listOf("亲亲"), listOf("吓"), listOf("可怜"),
        listOf("菜刀"), listOf("西瓜"), listOf("啤酒"), listOf("篮球"), listOf("乒乓"),
        listOf("咖啡"), listOf("饭"), listOf("猪头"), listOf("玫瑰"), listOf("凋谢"),
        listOf("嘴唇"), listOf("爱心"), listOf("心碎"), listOf("蛋糕"), listOf("闪电"),
        listOf("炸弹"), listOf("刀"), listOf("足球"), listOf("瓢虫"), listOf("便便"),
        listOf("月亮"), listOf("太阳"), listOf("礼物"), listOf("拥抱"), listOf("强"),
        listOf("弱"), listOf("握手"), listOf("胜利"), listOf("抱拳"), listOf("勾引"),
        listOf("拳头"), listOf("差劲"), listOf("爱你"), listOf("NO"), listOf("OK"),
        listOf("爱情"), listOf("飞吻"), listOf("跳跳"), listOf("发抖"), listOf("怄火"),
        listOf("转圈"), listOf("磕头"), listOf("回头"), listOf("跳绳"), listOf("投降"),
        listOf("激动"), listOf("乱舞"), listOf("献吻"), listOf("左太极"), listOf("右太极"),
    )
}
