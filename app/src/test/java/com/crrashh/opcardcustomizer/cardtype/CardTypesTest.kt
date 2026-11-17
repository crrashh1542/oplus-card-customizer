package com.crrashh.opcardcustomizer.cardtype

import org.junit.Assert.assertEquals
import org.junit.Test

/** 卡片类型映射的单元测试 */
class CardTypesTest {

    @Test
    fun `钱包 CARD_TYPE 能映射到模块类型`() {
        // 实测：工商银行=1、天府通等交通卡=5、学校一卡通=6、微信乘车码=33
        assertEquals(CardTypes.BANK, CardTypes.fromWalletType("1"))
        assertEquals(CardTypes.TRANSIT, CardTypes.fromWalletType("5"))
        assertEquals(CardTypes.DOOR, CardTypes.fromWalletType("6"))
        assertEquals(CardTypes.QR, CardTypes.fromWalletType("33"))
    }

    @Test
    fun `未知或缺失的 CARD_TYPE 归为其他`() {
        assertEquals(CardTypes.OTHER, CardTypes.fromWalletType(null))
        assertEquals(CardTypes.OTHER, CardTypes.fromWalletType(""))
        assertEquals(CardTypes.OTHER, CardTypes.fromWalletType("999"))
        // 4 是「添加卡」占位条目
        assertEquals(CardTypes.OTHER, CardTypes.fromWalletType("4"))
    }

    @Test
    fun `没有 CARD_TYPE 时按 appCode 与 AID 兜底`() {
        assertEquals(CardTypes.DOOR, CardTypes.fromSignals("oppodoor2", null))
        assertEquals(CardTypes.TRANSIT, CardTypes.fromSignals("kw_chongqing_mot", null))
        assertEquals(CardTypes.TRANSIT, CardTypes.fromSignals("tft_chengdu", null))
        assertEquals(CardTypes.TRANSIT, CardTypes.fromSignals(null, "A00000063201010510009156000014A1"))
        assertEquals(CardTypes.TRANSIT, CardTypes.fromSignals(null, "D156000015CCECB8AECDA8BFA8"))
        assertEquals(CardTypes.OTHER, CardTypes.fromSignals("-1", null))
        assertEquals(CardTypes.OTHER, CardTypes.fromSignals(null, null))
    }

    @Test
    fun `分组顺序固定`() {
        assertEquals(
            listOf(
                CardTypes.TRANSIT,
                CardTypes.DOOR,
                CardTypes.BANK,
                CardTypes.QR,
                CardTypes.OTHER,
            ),
            CardTypes.ORDER,
        )
    }
}
