package com.wetrace.app.data.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ContactClassifierTest {
    @Test
    fun classifiesChatroomsAsGroups() {
        assertEquals(
            ContactCategory.GROUP,
            ContactClassifier.classify("48291627351@chatroom", contactType = 2, verifyFlag = 0, bizType = 0),
        )
    }

    @Test
    fun classifiesOfficialAccountsByGhPrefixOrVerifyFlag() {
        assertEquals(
            ContactCategory.OFFICIAL,
            ContactClassifier.classify("gh_9f2c1a7b3d", contactType = 0, verifyFlag = 8, bizType = 0),
        )
        assertEquals(
            ContactCategory.OFFICIAL,
            ContactClassifier.classify("gh_unknown", contactType = 0, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.OFFICIAL,
            ContactClassifier.classify("aifaner383402", contactType = 0, verifyFlag = 24, bizType = 0),
        )
    }

    @Test
    fun classifiesServiceAccountsByBizType() {
        assertEquals(
            ContactCategory.SERVICE,
            ContactClassifier.classify("gh_demo_service01", contactType = 0, verifyFlag = 24, bizType = 1),
        )
        assertEquals(
            ContactCategory.SERVICE,
            ContactClassifier.classify("weixin", contactType = 3, verifyFlag = 56, bizType = 1),
        )
        assertEquals(
            ContactCategory.SERVICE,
            ContactClassifier.classify("mcdonalds888", contactType = 0, verifyFlag = 24, bizType = 1),
        )
    }

    @Test
    fun classifiesUsersIncludingLegacyCustomIdsAndBizInfoFriends() {
        assertEquals(
            ContactCategory.USER,
            ContactClassifier.classify("wxid_linyue", contactType = 3, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.USER,
            ContactClassifier.classify("zqt165370616", contactType = 0, verifyFlag = 0, bizType = 0),
        )
        assertEquals(
            ContactCategory.USER,
            ContactClassifier.classify("wxid_lotoimkhlsri22", contactType = 4, verifyFlag = 0, bizType = null),
        )
    }

    @Test
    fun classifiesSystemMiniProgramAndOpenImAsOther() {
        assertEquals(
            ContactCategory.OTHER,
            ContactClassifier.classify("filehelper", contactType = 1, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.OTHER,
            ContactClassifier.classify("notifymessage", contactType = 33, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.OTHER,
            ContactClassifier.classify("gh_37f9e9083ecd@app", contactType = 0, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.OTHER,
            ContactClassifier.classify("25984991482692734@kefu.openim", contactType = 0, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.OTHER,
            ContactClassifier.classify("25984985402931098@openim", contactType = 65537, verifyFlag = 0, bizType = null),
        )
        assertEquals(
            ContactCategory.OTHER,
            ContactClassifier.classify("fake_1646812160010", contactType = 0, verifyFlag = 0, bizType = null),
        )
    }

    @Test
    fun folderTitlesMatchWeChat() {
        assertEquals("公众号", ContactCategory.OFFICIAL.folderTitle)
        assertEquals("服务号", ContactCategory.SERVICE.folderTitle)
        assertEquals(listOf(ContactCategory.OFFICIAL, ContactCategory.SERVICE), ContactCategory.folderCategories)
    }
}
