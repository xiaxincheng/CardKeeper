package com.juxi.cardkeeper.parse

/**
 * 持卡人姓名还原：中信等银行在邮件里把姓名打码成“夏*成”，
 * 用库里已知的持卡人名单（其他账单里出现的完整姓名）把它对回去。
 */
object HolderNames {

    fun isMasked(name: String): Boolean = name.any { it == '*' || it == '＊' }

    /**
     * @param masked 打码姓名，如 “夏*成”
     * @param known 已知完整姓名
     * @return 唯一匹配的完整姓名；没有或匹配到多个时原样返回
     */
    fun unmask(masked: String, known: Collection<String>): String {
        if (!isMasked(masked)) return masked
        val hits = known.filter { k ->
            k.length == masked.length && k.indices.all { i ->
                val c = masked[i]
                c == '*' || c == '＊' || c == k[i]
            }
        }
        return if (hits.size == 1) hits[0] else masked
    }
}
