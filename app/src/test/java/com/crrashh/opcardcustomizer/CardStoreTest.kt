package com.crrashh.opcardcustomizer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 卡片地址记录过滤规则的单元测试 */
class CardStoreTest {

    @Test
    fun `记录普通图片地址`() {
        assertTrue(
            CardStore.shouldRecord(
                "https://fast-wallet.finzfin.com/file/wallet/20211015/2471d67c-4189-4b0d-86b8-23109b00aaff.png.-q90.webp"
            )
        )
        assertTrue(CardStore.shouldRecord("https://cdn.example.com/card/abc123.jpg"))
    }

    @Test
    fun `过滤图标 logo 头像类地址`() {
        assertFalse(CardStore.shouldRecord("https://cdn.example.com/icon_home.png"))
        assertFalse(CardStore.shouldRecord("https://cdn.example.com/a/b/logo.webp"))
        assertFalse(CardStore.shouldRecord("https://cdn.example.com/avatar_1.png"))
    }

    @Test
    fun `过滤广告位 配置 动图`() {
        // 广告位
        assertFalse(
            CardStore.shouldRecord(
                "https://fast-wallet.finzfin.com/file/advertisement/20261014/1aa5073a.jpg.-o.webp"
            )
        )
        // Lottie / 配置
        assertFalse(CardStore.shouldRecord("https://cdn.example.com/card/abc.json"))
        // 动图不是静态卡面
        assertFalse(CardStore.shouldRecord("https://cdn.example.com/card/abc.gif"))
        // 没有扩展名
        assertFalse(CardStore.shouldRecord("https://cdn.example.com/card/abc"))
    }

    @Test
    fun `钱包真实卡面地址被保留`() {
        // 交通卡卡面（-q90.webp 结尾）
        assertTrue(
            CardStore.shouldRecord(
                "https://fast-wallet.finz.oppomobile.com/file/nfc/20201127/" +
                    "212d34ba-a618-4723-9a30-78912983db8c.png.-q90.webp"
            )
        )
        // svg 卡面
        assertTrue(
            CardStore.shouldRecord(
                "https://fast-wallet.finzfin.com/file/wallet/20261109/c01aff2b-574f-43cf-9ca0.svg"
            )
        )
    }

    @Test
    fun `拒绝非 http 地址`() {
        assertFalse(CardStore.shouldRecord("file:///data/data/com.finshell.wallet/files/images/x.jpg"))
        assertFalse(CardStore.shouldRecord("content://com.x/y"))
        assertFalse(CardStore.shouldRecord(""))
    }
}
