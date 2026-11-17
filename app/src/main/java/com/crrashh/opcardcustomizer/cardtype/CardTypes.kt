package com.crrashh.opcardcustomizer.cardtype

/**
 * 卡片类型。
 *
 * 来源是钱包自己的数据库字段 `NFC_CARD.CARD_TYPE`（在数据层 hook 的模型对象上可以用
 * `getCardType()` 直接读到）。模块内部统一用下面的字符串 key，UI 再翻译成中文标签。
 *
 * 数值含义是在钱包 5.52.0 上实测得到的：
 *
 * | CARD_TYPE | 实测卡片 | 类型 |
 * |---|---|---|
 * | 1  | 工商银行储蓄卡 | 银行卡 |
 * | 4  | 「添加卡」占位条目 | 跳过 |
 * | 5  | 天府通 / 京津冀互联互通卡 / 重庆畅通卡 / 优行卡 | 交通卡 |
 * | 6  | 学校一卡通 | 门禁卡 |
 * | 33 | 微信乘车码 | 乘车码 |
 */
object CardTypes {

    const val TRANSIT = "transit"
    const val DOOR = "door"
    const val BANK = "bank"
    const val QR = "qr"
    const val OTHER = "other"

    /** 列表分组顺序 */
    val ORDER: List<String> = listOf(TRANSIT, DOOR, BANK, QR, OTHER)

    /** 钱包 `CARD_TYPE` 数值 -> 模块内部类型 key */
    fun fromWalletType(raw: String?): String = when (raw?.trim()) {
        "1" -> BANK
        "5" -> TRANSIT
        "6" -> DOOR
        "33" -> QR
        else -> OTHER
    }

    /**
     * 没有 `CARD_TYPE` 时的兜底判断（不同卡种的模型类不一定都有这个字段）。
     *
     * @param appCode 钱包里的卡 appCode，例如 `tft_chengdu` / `kw_chongqing_mot` / `oppodoor2`
     * @param aid     卡片 AID，交通卡一般是 `A000000632…`（交通联合）或 `D156…`（交通部）
     */
    fun fromSignals(appCode: String?, aid: String?): String {
        val code = appCode.orEmpty().lowercase()
        val aidUpper = aid.orEmpty().uppercase()
        if (code.startsWith("oppodoor") || code.contains("door")) return DOOR
        if (aidUpper.startsWith("A000000632") || aidUpper.startsWith("D156")) return TRANSIT
        if (code.startsWith("kw_") || code.startsWith("tft_") || code.contains("_bus")) return TRANSIT
        return OTHER
    }

    fun isValid(key: String?): Boolean = key != null && key in ORDER
}
