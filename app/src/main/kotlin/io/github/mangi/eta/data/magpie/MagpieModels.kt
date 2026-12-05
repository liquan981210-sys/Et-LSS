package io.github.mangi.eta.data.magpie

/**
 * 喜鹊面板接口返回的数据结构。
 *
 * 余额语义（实测确认，不要按 display 猜）：
 * - amount 是已用，used 是已用百分比，剩余 = limit - amount；
 * - 各家 display 字符串含义不一（有的显示已用/总量，有的显示剩余/总量），
 *   不能直接把 display 当剩余显示；amount 为空时才退回显示 display 原文。
 * - 有些窗口（比如 WorkBuddy 各账号的 Credits、Trae CN 的 Credits、Loomy
 *   的今日积分）根本不带 amount，只有 used 百分比 + limit，这时剩余按
 *   limit * (1 - used/100) 推导；used 为 0 且 limit 为 2000 就是剩余 2000。
 *   used 在所有同时带 amount 的窗口里都已核对过等于 amount/limit*100。
 */
data class MagpieKey(
    val id: String,
    val name: String,
    val masked: String,
    val accounts: List<String> = emptyList(),
    val models: List<String> = emptyList(),
)

data class MagpieQuotaWindow(
    val name: String,
    /** 已用（null 表示上游没给数字）。 */
    val amount: Double? = null,
    /** 总量（null 表示不限量或上游没给）。 */
    val limit: Double? = null,
    /** 已用百分比。 */
    val usedPercent: Double? = null,
    /** 上游原样返回的展示串，含义各家不一，仅作兜底展示。 */
    val display: String? = null,
    val unit: String? = null,
    val resetsAt: String? = null,
) {
    /**
     * 剩余 = 总量 - 已用；amount 缺失时用 used 百分比推导
     * （limit * (1 - used/100)）；都算不出来时为 null。
     */
    val remaining: Double?
        get() = when {
            amount != null && limit != null -> limit - amount
            usedPercent != null && limit != null -> limit * (1 - usedPercent / 100.0)
            else -> null
        }
}

data class MagpieQuotaAccount(
    val provider: String,
    val providerName: String,
    val user: String,
    val plan: String? = null,
    val windows: List<MagpieQuotaWindow> = emptyList(),
    val readAt: String? = null,
)

data class MagpiePanelModel(
    val id: String,
    val name: String,
    val group: Boolean = false,
)
