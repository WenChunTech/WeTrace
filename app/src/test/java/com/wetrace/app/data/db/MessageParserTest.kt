package com.wetrace.app.data.db

import com.wetrace.app.data.model.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageParserTest {
    @Test
    fun parsesPlainTextAndBlankMessage() {
        assertEquals("你好", MessageParser.parse(1, "  你好 \n").text)
        assertEquals(MessageKind.TEXT, MessageParser.parse(1, " ").kind)
        assertEquals("[空消息]", MessageParser.parse(1, " ").text)
    }

    @Test
    fun splitsGroupSenderOnlyForIncomingGroupMessages() {
        val (sender, body) = MessageParser.splitGroupSender(
            "48291627351@chatroom",
            false,
            1,
            "wxid_linyue:\n大家好",
        )
        assertEquals("wxid_linyue", sender)
        assertEquals("大家好", body)

        val (selfSender, selfBody) = MessageParser.splitGroupSender(
            "48291627351@chatroom",
            true,
            1,
            "wxid_linyue:\n自己发的",
        )
        assertEquals(null, selfSender)
        assertEquals("wxid_linyue:\n自己发的", selfBody)

        val (systemSender, _) = MessageParser.splitGroupSender(
            "48291627351@chatroom",
            false,
            10000,
            "wxid_a:\n系统提示",
        )
        assertEquals(null, systemSender)
    }

    @Test
    fun parsesMediaMessages() {
        assertEquals("[图片]", MessageParser.parse(3, "<msg/>").text)
        assertEquals("[语音 8″]", MessageParser.parse(34, "<msg><voicelength>8</voicelength></msg>").text)
        assertEquals("[语音 16″]", MessageParser.parse(34, "<msg><voicelength>15600</voicelength></msg>").text)
        assertEquals("[视频 2:05]", MessageParser.parse(43, "<msg><videomsg playlength=\"125\"/></msg>").text)
        assertEquals(MessageKind.VIDEO, MessageParser.parse(43, "<msg/>").kind)
        assertEquals("[表情] 加油", MessageParser.parse(47, "<msg><emoji desc=\"加油\"/></msg>").text)
        assertEquals("[位置] 杭州西湖", MessageParser.parse(48, "<msg><location label=\"杭州西湖\"/></msg>").text)
        assertEquals("[名片] 周毅", MessageParser.parse(42, "<msg><msg nickname=\"周毅\"/></msg>").text)
        assertEquals(MessageKind.OTHER, MessageParser.parse(50, "<msg/>").kind)
    }

    @Test
    fun parsesAppMessages() {
        val link = MessageParser.parse(
            49,
            "<msg><appmsg><title>SQLCipher 文档</title><des>官方说明</des><type>5</type></appmsg></msg>",
        )
        assertEquals(MessageKind.LINK, link.kind)
        assertEquals("[链接] SQLCipher 文档\n官方说明", link.text)

        val file = MessageParser.parse(
            49,
            "<msg><appmsg><title>方案.pdf</title><type>6</type><totallen>2048</totallen></appmsg></msg>",
        )
        assertEquals(MessageKind.FILE, file.kind)
        assertEquals("[文件] 方案.pdf (2.0 KB)", file.text)

        val quote = MessageParser.parse(49, "<msg><appmsg><title>引用内容</title><type>57</type></appmsg></msg>")
        assertEquals("[引用] 引用内容", quote.text)

        val redPacket = MessageParser.parse(49, "<msg><appmsg><title>恭喜发财</title><type>2001</type></appmsg></msg>")
        assertEquals("[红包] 恭喜发财", redPacket.text)

        val cdata = MessageParser.parse(
            49,
            "<msg><appmsg><title><![CDATA[1 < 2 & 3 > 2]]></title><type>5</type></appmsg></msg>",
        )
        assertEquals("[链接] 1 < 2 & 3 > 2", cdata.text)
    }

    @Test
    fun normalisesHighBitTypeFlagsFromNewerWeChat() {
        assertEquals(49, MessageParser.normalizeType(0x11000031))
        assertEquals(10000, MessageParser.normalizeType(0x10002710))
        val link = MessageParser.parse(
            0x11000031,
            "<msg><appmsg><title>扣费通知</title><type>5</type></appmsg></msg>",
        )
        assertEquals(MessageKind.LINK, link.kind)
        assertEquals("[链接] 扣费通知", link.text)
        val call = MessageParser.parse(64, "春天的花发起了语音通话")
        assertEquals(MessageKind.SYSTEM, call.kind)
        assertEquals("春天的花发起了语音通话", call.text)
    }

    @Test
    fun parsesSystemAndRevokeMessages() {
        assertEquals("林悦修改群名", MessageParser.parse(10000, "林悦修改群名").text)
        assertEquals(
            "系统通知",
            MessageParser.parse(10000, "<sysmsg><content><![CDATA[系统通知]]></content></sysmsg>").text,
        )
        val revoke = MessageParser.parse(
            10002,
            "<sysmsg type=\"revokemsg\"><revokemsg><replacemsg>\"林悦\" 撤回了一条消息</replacemsg></revokemsg></sysmsg>",
        )
        assertEquals(MessageKind.SYSTEM, revoke.kind)
        assertEquals("\"林悦\" 撤回了一条消息", revoke.text)
    }

    @Test
    fun splitsAllRealGroupSenderPrefixes() {
        val voice = MessageParser.splitGroupSender(
            "1949377630@chatroom",
            false,
            34,
            "wxid_d205g1puvdl922: <msg><voicemsg voicelength=\"8444\" length=\"14061\"/></msg>",
        )
        assertEquals("wxid_d205g1puvdl922", voice.first)
        assertEquals("<msg><voicemsg voicelength=\"8444\" length=\"14061\"/></msg>", voice.second)

        val video = MessageParser.splitGroupSender("1949377630@chatroom", false, 43, "wxid_d205g1puvdl922:0:0\n")
        assertEquals("wxid_d205g1puvdl922", video.first)
        assertEquals("0:0\n", video.second)

        val sticker = MessageParser.splitGroupSender(
            "1949377630@chatroom",
            false,
            47,
            "wxid_x6b67nla7vp322:0:1:88e2dc627a5f354994ba90c4881d5605:<msg><emoji md5=\"88e2dc627a5f354994ba90c4881d5605\" desc=\"加油\"/></msg>:0",
        )
        assertEquals("wxid_x6b67nla7vp322", sticker.first)
        assertTrue(sticker.second.startsWith("0:1:88e2dc627a5f354994ba90c4881d5605:"))

        val openim = MessageParser.splitGroupSender(
            "50078422916@chatroom",
            false,
            3,
            "25984985545584385@openim:\n<?xml version=\"1.0\"?><msg><img/></msg>",
        )
        assertEquals("25984985545584385@openim", openim.first)
        assertTrue(openim.second.startsWith("<?xml"))
    }

    @Test
    fun extractsMediaMetadataFromRealMessages() {
        val image = MessageParser.parse(
            3,
            "<msg><img aeskey=\"x\" cdnthumbwidth=\"96\" cdnthumbheight=\"210\" length=\"65508\" md5=\"92ed7a5cb23a63aed7a726e3de1481dc\"/></msg>",
            "THUMBNAIL_DIRPATH://th_0edd7958e1cbb6945a8f17d1a6a54d6b",
        )
        assertEquals("0edd7958e1cbb6945a8f17d1a6a54d6b", image.image?.hash)
        assertEquals(96, image.image?.width)
        assertEquals(210, image.image?.height)
        assertEquals("92ed7a5cb23a63aed7a726e3de1481dc", image.image?.md5)

        val voice = MessageParser.parse(
            34,
            "<msg><voicemsg endflag=\"1\" voiceformat=\"4\" voicelength=\"8444\" length=\"14061\"/></msg>",
            "amr_401812122226a2f1292c6a2106",
        )
        assertEquals("[语音 8″]", voice.text)
        assertEquals("amr_401812122226a2f1292c6a2106", voice.voice?.fileName)
        assertEquals(8444, voice.voice?.durationMs)

        val legacyVoice = MessageParser.parse(34, "wxid_linyue:15600:1\n", "261010012322a46c99d7762105")
        assertEquals("[语音 16″]", legacyVoice.text)
        assertEquals(15600, legacyVoice.voice?.durationMs)

        val video = MessageParser.parse(43, "0:0\n", "2612221721396601")
        assertEquals("2612221721396601", video.video?.fileName)
        assertEquals("[视频]", video.text)

        val sticker = MessageParser.parse(
            47,
            "0:1:88e2dc627a5f354994ba90c4881d5605:<msg><emoji md5 = \"88e2dc627a5f354994ba90c4881d5605\" desc=\"加油\" width=\"150\" height=\"150\"/></msg>:0",
        )
        assertEquals("88e2dc627a5f354994ba90c4881d5605", sticker.sticker?.md5)
        assertEquals("加油", sticker.sticker?.description)
        assertEquals(150, sticker.sticker?.width)
    }

    @Test
    fun parsesQuoteAndMiniProgramCards() {
        val quote = MessageParser.parse(
            49,
            "<msg><appmsg><title>这个方案太棒了</title><type>57</type><refermsg><type>1</type>"
                + "<displayname>林悦｜产品</displayname><content>大家早，我把时序图画好了</content></refermsg></appmsg></msg>",
        )
        assertEquals(MessageKind.APP, quote.kind)
        assertEquals("引用", quote.app?.label)
        assertEquals("林悦｜产品", quote.app?.quote?.senderName)
        assertEquals("大家早，我把时序图画好了", quote.app?.quote?.snippet)
        assertEquals("这个方案太棒了", quote.app?.title)
        assertEquals("[引用] 这个方案太棒了\n> 林悦｜产品: 大家早，我把时序图画好了", quote.text)

        val mini = MessageParser.parse(
            49,
            "<msg><appmsg><title>微迹小程序内测邀请</title><des>点击体验</des><type>33</type>"
                + "<sourceusername>gh_demo@app</sourceusername><sourcedisplayname>微迹助手</sourcedisplayname></appmsg></msg>",
            "THUMBNAIL_DIRPATH://th_f60718293a4b5c6d7e8f90a1b2c3d4e5",
        )
        assertEquals(true, mini.app?.isMiniProgram)
        assertEquals("微迹助手", mini.app?.source)
        assertEquals("f60718293a4b5c6d7e8f90a1b2c3d4e5", mini.app?.thumbHash)
    }

    @Test
    fun parsesRealStickerAndQuoteSamples() {
        // 真机样本：群聊表情，前缀为 `wxid:0:0:<md5>:wxid*#*`，XML 中 desc 为空。
        val stickerRaw = "wxid_pg85lpdliphv22:0:0:bccf9f9ed9b3fbb15178467bc9d43442:wxid_pg85lpdliphv22*#*\n" +
            "<msg><emoji fromusername = \"wxid_pg85lpdliphv22\" tousername = \"22980120951@chatroom\" type=\"2\" " +
            "md5=\"bccf9f9ed9b3fbb15178467bc9d43442\" androidmd5=\"bccf9f9ed9b3fbb15178467bc9d43442\" " +
            "width= \"93\" height= \"163\" desc= \"\" ></emoji> <gameext type=\"0\" content=\"0\" ></gameext></msg>:0"
        val (stickerSender, stickerBody) = MessageParser.splitGroupSender("22980120951@chatroom", false, 47, stickerRaw)
        assertEquals("wxid_pg85lpdliphv22", stickerSender)
        val sticker = MessageParser.parse(47, stickerBody, "bccf9f9ed9b3fbb15178467bc9d43442")
        assertEquals(MessageKind.STICKER, sticker.kind)
        assertEquals("bccf9f9ed9b3fbb15178467bc9d43442", sticker.sticker?.md5)
        assertEquals(93, sticker.sticker?.width)
        assertEquals(163, sticker.sticker?.height)
        assertEquals("[表情]", sticker.text)

        // 真机样本：文本引用，appmsg 自带自闭合 <content />，refermsg 的 content 带换行。
        val quoteRaw = "nautiluswl:\n<?xml version=\"1.0\"?>\n<msg><appmsg appid=\"\" sdkver=\"0\">" +
            "<title>[强][强]</title><des /><action>view</action><type>57</type><content />" +
            "<canvasPageItem><canvasPageXml><![CDATA[]]></canvasPageXml></canvasPageItem>" +
            "<refermsg><type>1</type><displayname>Honda</displayname><content>\n回绕声太强了</content></refermsg>" +
            "</appmsg></msg>"
        val (quoteSender, quoteBody) = MessageParser.splitGroupSender("24138328709@chatroom", false, 49, quoteRaw)
        assertEquals("nautiluswl", quoteSender)
        val quote = MessageParser.parse(49, quoteBody, null)
        assertEquals("引用", quote.app?.label)
        assertEquals("[强][强]", quote.app?.title)
        assertEquals("Honda", quote.app?.quote?.senderName)
        assertEquals("回绕声太强了", quote.app?.quote?.snippet)
        assertEquals("[引用] [强][强]\n> Honda: 回绕声太强了", quote.text)

        // 真机样本：引用文件消息，refermsg.content 为转义后的 appmsg XML。
        val quotedFile = "&lt;msg&gt;&lt;appmsg&gt;&lt;title&gt;如何向公司报备.docx&lt;/title&gt;" +
            "&lt;des&gt;如何向公司报备.docx&lt;/des&gt;&lt;type&gt;6&lt;/type&gt;&lt;/appmsg&gt;&lt;/msg&gt;"
        val quoteFileRaw = "pumaomao:\n<?xml version=\"1.0\"?>\n<msg><appmsg><title>这个是如何向鼎桥报备的流程</title>" +
            "<des /><type>57</type><content /><refermsg><type>49</type><displayname>蒲洪勇</displayname>" +
            "<content>$quotedFile</content></refermsg></appmsg></msg>"
        val (_, quoteFileBody) = MessageParser.splitGroupSender("22980120951@chatroom", false, 49, quoteFileRaw)
        val quoteFile = MessageParser.parse(49, quoteFileBody, null)
        assertEquals("蒲洪勇", quoteFile.app?.quote?.senderName)
        assertEquals("[文件] 如何向公司报备.docx", quoteFile.app?.quote?.snippet)
        assertEquals("这个是如何向鼎桥报备的流程", quoteFile.app?.title)
    }

    @Test
    fun ignoresSelfClosingTagsWhenExtracting() {
        assertEquals("", MessageParser.extractTag("<appmsg><des /></appmsg>", "des"))
        assertEquals("正文", MessageParser.extractTag("<appmsg><des /><refermsg><content>正文</content></refermsg></appmsg>", "content"))
    }

    @Test
    fun decodesXmlEntities() {
        assertEquals("A & B < C", MessageParser.unescapeXml("A &amp; B &lt; C"))
        assertEquals("中文", MessageParser.unescapeXml("&#x4E2D;&#25991;"))
    }

    @Test
    fun parsesAppMessageStickerAsStickerWithRemoteUrls() {
        // 真机样本：appmsg type=8 的商店表情（title 为空，资源在 emoticonmd5，远程地址在 emojiinfo）。
        val raw = "<msg><appmsg appid=\"\" sdkver=\"0\"><title /><type>8</type><appattach>" +
            "<totallen>2421376</totallen><emoticonmd5>7e3b830105d9da0eef82ce8a7843c739</emoticonmd5>" +
            "<fileext>pic</fileext><cdnthumbwidth>300</cdnthumbwidth><cdnthumbheight>253</cdnthumbheight>" +
            "<emojiinfo>CiA3ZTNiODMwMTA1ZDlkYTBlZWY4MmNlOGE3ODQzYzczORLEAmh0dHA6Ly92d2VpeGluZi50Yy5xcS5jb20vMTEwLzIwNDAyL3N0b2Rvd25sb2FkP209N2UzYjgzMDEwNWQ5ZGEwZWVmODJjZThhNzg0M2M3MzkmZmlsZWtleT0zMDQ0MDIwMTAxMDQzMDMwMmUwMjAxNmUwNDAyNTM1YTA0MjAzNzY1MzM2MjM4MzMzMDMxMzAzNTY0Mzk2NDYxMzA2NTY1NjYzODMyNjM2NTM4NjEzNzM4MzQzMzYzMzczMzM5MDIwMzI0ZjI4MDA0MGQwMDAwMDAwNDYyNzQ2NjczMDAwMDAwMDEzMiZoeT1TWiZzdG9yZWlkPTI2NjIwZTg3YTAwMGUzZGI4MzgxNDc5ODYwMDAwMDA2ZTAxMDA0ZmIyNTM1YTI2YzY0YmMxZTc5YzFiMzlmJmVmPTEmYml6aWQ9MTAyMirEAmh0dHA6Ly92d2VpeGluZi50Yy5xcS5jb20vMTEwLzIwNDAyL3N0b2Rvd25sb2FkP209YjZiYjRjMWI1Njg4NzMwOGEyYmM2OGEwMDBkNDc0OWImZmlsZWtleT0zMDQ0MDIwMTAxMDQzMDMwMmUwMjAxNmUwNDAyNTM1YTA0MjA2MjM2NjI2MjM0NjMzMTYyMzUzNjM4MzgzNzMzMzAzODYxMzI2MjYzMzYzODYxMzAzMDMwNjQzNDM3MzQzOTYyMDIwMzI0ZjI5MDA0MGQwMDAwMDAwNDYyNzQ2NjczMDAwMDAwMDEzMiZoeT1TWiZzdG9yZWlkPTI2NjIwZTg3YjAwMDEzNWZjMzgxNDc5ODYwMDAwMDA2ZTAyMDA0ZmIyNTM1YTI2YzY0YmMxZTc5YzFiM2Q5JmVmPTImYml6aWQ9MTAyMjIgOTZiZTY4YmMwNmI5NGJlODlhMGU2NDljM2M5ZDZmNWE6AFoAYgBqAIIBAA==</emojiinfo></appattach></appmsg></msg>"
        val parsed = MessageParser.parse(1048625, raw)
        assertEquals(MessageKind.STICKER, parsed.kind)
        assertEquals("7e3b830105d9da0eef82ce8a7843c739", parsed.sticker?.md5)
        assertEquals(300, parsed.sticker?.width)
        assertEquals(253, parsed.sticker?.height)
        assertEquals("[表情]", parsed.text)
        val urls = parsed.sticker?.remoteUrls.orEmpty()
        assertTrue(urls.isNotEmpty())
        assertTrue(urls.first().contains("m=7e3b830105d9da0eef82ce8a7843c739"))
    }
}
