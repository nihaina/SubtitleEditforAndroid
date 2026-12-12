package com.subtitleedit.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    @Test fun separatesNoticeAndNumberedChangesWithoutRenumbering() {
        assertEquals(
            listOf(
                ReleaseNote("请先恢复默认"),
                ReleaseNote("新增模型", "1."),
                ReleaseNote("支持热词", "2."),
                ReleaseNote("修复备份", "10、")
            ),
            parseReleaseNotes("请先恢复默认\r\n\r\n1. 新增模型\r\n2.支持热词\r\n10、修复备份\r\n")
        )
    }

    @Test fun keepsIndentedDetailsWithTheRightItemAndPreservesTrailingText() {
        assertEquals(
            listOf(
                ReleaseNote("音视频处理\n支持分离\n支持合并", "1."),
                ReleaseNote("新增播放列表", "2."),
                ReleaseNote("建议先备份")
            ),
            parseReleaseNotes("1. 音视频处理\n   支持分离\n   支持合并\n2. 新增播放列表\n\n建议先备份")
        )
    }

    @Test fun plainTextAndVersionNumbersRemainReadable() {
        assertEquals(
            listOf(ReleaseNote("1.2.9 版本说明"), ReleaseNote("修复备份")),
            parseReleaseNotes("1.2.9 版本说明\n修复备份")
        )
        assertEquals(emptyList<ReleaseNote>(), parseReleaseNotes(" \r\n "))
    }
}
