package com.juxi.cardkeeper

import com.juxi.cardkeeper.mail.MailFetcher
import com.juxi.cardkeeper.parse.BillParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Properties
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility

/**
 * 端到端解析测试：直接用真实邮箱导出的 .eml 样本（本地「邮件样本/」目录，不随仓库分发），
 * 走 App 完全相同的解析路径（MailFetcher.extractText + BillParser.parseEmail）。
 * 样本缺失时这些用例自动跳过，见 README「真实账单样本」。
 */
class RealMailParseTest {

    // 依次尝试环境变量 CK_SAMPLE_DIR、模块同级、工程根下的「邮件样本」目录
    private val dir: File = listOf(
        System.getenv("CK_SAMPLE_DIR"),
        "../邮件样本",
        "邮件样本"
    ).filterNotNull().map(::File).firstOrNull { it.isDirectory } ?: File("../邮件样本")
    private val base0 = LocalDate.of(2026, 8, 1)

    // 2026-12 从两个邮箱新拉的一批（子目录），文件名前缀 10~19
    private val dec = "新_2026-12/"

    // 持卡人姓名属个人隐私，公开仓库只校验「2-6 位中文、允许银行打码的星号」格式
    private fun assertChineseName(holder: String?) {
        assertTrue(
            "持卡人应为2-6位中文（可含*），实际: $holder",
            holder != null && holder.matches(Regex("[\\u4e00-\\u9fa5·*＊]{2,6}"))
        )
    }

    private fun extractBody(name: String): String {
        val msg = MimeMessage(Session.getDefaultInstance(Properties()), FileInputStream(File(dir, name)))
        return MailFetcher.extractText(msg)
    }

    private fun parseFile(name: String): BillParser.Parsed {
        val msg = MimeMessage(Session.getDefaultInstance(Properties()), FileInputStream(File(dir, name)))
        val subject = try {
            MimeUtility.decodeText(msg.subject ?: "")
        } catch (_: Exception) {
            msg.subject ?: ""
        }
        val from = msg.from?.firstOrNull()
        val body = MailFetcher.extractText(msg)
        val sent = Instant.ofEpochMilli(msg.sentDate?.time ?: System.currentTimeMillis())
            .atZone(ZoneId.systemDefault()).toLocalDate()
        return BillParser.parseEmail(
            subject,
            (from as? InternetAddress)?.personal,
            from?.toString(),
            body,
            sent
        )
    }

    private fun has(name: String) = File(dir, name).isFile

    @Test
    fun `北京银行真实账单`() {
        assumeTrue(has("00_北京银行_信用卡2026年08月电子账单.eml"))
        val p = parseFile("00_北京银行_信用卡2026年08月电子账单.eml")
        assertEquals("北京银行", p.bank)
        assertChineseName(p.holder)
        assertEquals(LocalDate.of(2026, 9, 6), p.dueDate)
        assertEquals(3403.70, p.amountFull!!, 0.001)
        assertEquals(170.19, p.amountMin!!, 0.001)
        assertEquals(12000.0, p.creditLimit!!, 0.001)
        // 北京版式没有掩码卡号：尾号只出现在每笔交易金额后面，靠交易行兜底
        assertEquals("4979", p.tail)
    }

    @Test
    fun `光大真实账单_HTML隐藏文字版可解析`() {
        assumeTrue(has("01_光大信用卡电子账单.eml"))
        val p = parseFile("01_光大信用卡电子账单.eml")
        assertEquals("光大银行", p.bank)
        assertChineseName(p.holder)
        assertEquals("1282", p.tail)
        assertEquals(LocalDate.of(2026, 9, 10), p.dueDate)
        assertEquals(LocalDate.of(2026, 8, 22), p.billDate)
        // 本期应还款 0.00（无欠款月）
        assertEquals(0.0, p.amountFull!!, 0.001)
        assertEquals(0.0, p.amountMin!!, 0.001)
        assertEquals(8000.0, p.creditLimit!!, 0.001)
    }

    @Test
    fun `光大第二张卡_同银行同账期双卡`() {
        assumeTrue(has("02_光大信用卡电子账单.eml"))
        val p = parseFile("02_光大信用卡电子账单.eml")
        assertEquals("光大银行", p.bank)
        assertChineseName(p.holder)
        assertEquals("6080", p.tail)
        assertEquals(LocalDate.of(2026, 9, 10), p.dueDate)
        assertEquals(LocalDate.of(2026, 8, 22), p.billDate)
        assertEquals(0.0, p.amountFull!!, 0.001)
        assertEquals(82000.0, p.creditLimit!!, 0.001)
    }

    @Test
    fun `同银行两张卡的账单互不混淆`() {
        assumeTrue(has("01_光大信用卡电子账单.eml") && has("02_光大信用卡电子账单.eml"))
        val a = parseFile("01_光大信用卡电子账单.eml")
        val b = parseFile("02_光大信用卡电子账单.eml")
        // 同银行、同账期，靠尾号和持卡人区分成两张独立卡片
        assertEquals(a.dueDate, b.dueDate)
        assertNotEquals(a.tail, b.tail)
        assertNotEquals(a.holder, b.holder)
        assertNotEquals(a.creditLimit, b.creditLimit)
    }

    @Test
    fun `交通银行真实账单`() {
        assumeTrue(has("03_交通银行白金信用卡2026年09月电子账单.eml"))
        val p = parseFile("03_交通银行白金信用卡2026年09月电子账单.eml")
        assertEquals("交通银行", p.bank)
        assertChineseName(p.holder)
        assertEquals("0756", p.tail)
        assertEquals(LocalDate.of(2026, 9, 28), p.dueDate)
        assertEquals(3018.60, p.amountFull!!, 0.001)
        assertEquals(2486.60, p.amountMin!!, 0.001)
        assertEquals(150000.0, p.creditLimit!!, 0.001)
        assertEquals(LocalDate.of(2026, 9, 3), p.billDate)
    }

    @Test
    fun `交行分表版式_还款表里的正数金额要补负号`() {
        assumeTrue(has("03_交通银行白金信用卡2026年09月电子账单.eml"))
        val p = parseFile("03_交通银行白金信用卡2026年09月电子账单.eml")
        val txs = BillParser.parseTransactions(extractBody("03_交通银行白金信用卡2026年09月电子账单.eml"), p.billDate ?: base0)
        // “还款、退货、费用返还明细”表：银行印的是 3000.00，方向靠表头
        val repay = txs.first { it.memo.contains("信用卡还款") }
        assertEquals(-3000.00, repay.amount, 0.001)
        assertTrue(txs.first { it.memo.contains("财政预贴息") }.amount < 0)
        // “消费、取现、其他费用明细”表：保持正数
        assertTrue(txs.first { it.memo.contains("分期扣款") }.amount > 0)
        assertTrue(txs.first { it.memo.contains("分期利息") }.amount > 0)
        assertEquals(5, txs.size)
    }

    @Test
    fun `广发真实账单_列式表格与无欠款月`() {
        assumeTrue(has("04_广发信用卡_2026年09月电子账单.eml"))
        val p = parseFile("04_广发信用卡_2026年09月电子账单.eml")
        assertEquals("广发银行", p.bank)
        assertChineseName(p.holder)
        assertEquals("9002", p.tail)
        assertEquals(LocalDate.of(2026, 9, 26), p.dueDate)
        assertEquals(LocalDate.of(2026, 9, 6), p.billDate)
        assertEquals(20000.0, p.creditLimit!!, 0.001)
        // 本期“无欠款”：金额按 0 处理，而不是“未识别”
        assertEquals(0.0, p.amountFull!!, 0.001)
        assertEquals(0.0, p.amountMin!!, 0.001)
        // 汇总表里“最后还款日 → 人民币 → 存款 15.00”三行不得被当成一笔交易
        val body = extractBody("04_广发信用卡_2026年09月电子账单.eml")
        assertTrue(BillParser.parseTransactions(body, p.billDate ?: base0).isEmpty())
        assertFalse(BillParser.hasTransactionSection(body))
    }

    @Test
    fun `建设银行真实账单_列式表格不串列`() {
        assumeTrue(has("05_中国建设银行信用卡电子账单.eml"))
        val p = parseFile("05_中国建设银行信用卡电子账单.eml")
        assertEquals("建设银行", p.bank)
        assertChineseName(p.holder)
        assertEquals(LocalDate.of(2026, 10, 1), p.dueDate)
        // 上期 360.51 不得被误当成本期
        assertEquals(593.69, p.amountFull!!, 0.001)
        assertEquals(200.00, p.amountMin!!, 0.001)
        assertEquals(23000.0, p.creditLimit!!, 0.001)
        assertEquals(LocalDate.of(2026, 9, 10), p.billDate)
    }

    @Test
    fun `中信真实版式_横杠掩码卡号`() {
        assumeTrue(has("06_中信银行_2026年08月.eml"))
        val p = parseFile("06_中信银行_2026年08月.eml")
        assertEquals("中信银行", p.bank)
        assertEquals(LocalDate.of(2026, 9, 10), p.dueDate)
        assertEquals(LocalDate.of(2026, 8, 22), p.billDate)
        assertEquals(263.47, p.amountFull!!, 0.001)
        assertEquals(13.17, p.amountMin!!, 0.001)
        // 6229-18**-****-5918 → 5918
        assertEquals("5918", p.tail)
    }

    @Test
    fun `华夏真实版式_双币账单取人民币`() {
        assumeTrue(has("07_华夏银行_2026年08月.eml"))
        val p = parseFile("07_华夏银行_2026年08月.eml")
        assertEquals("华夏银行", p.bank)
        assertChineseName(p.holder)
        assertEquals(LocalDate.of(2026, 9, 7), p.dueDate)
        assertEquals(LocalDate.of(2026, 8, 18), p.billDate)
        // ＄0.00 在前，必须取 ￥7,520.61 / ￥5,903.69
        assertEquals(7520.61, p.amountFull!!, 0.001)
        assertEquals(5903.69, p.amountMin!!, 0.001)
        assertEquals(5600.0, p.creditLimit!!, 0.001)
        assertEquals("3531", p.tail)
    }

    @Test
    fun `北京真实账单交易明细`() {
        assumeTrue(has("00_北京银行_信用卡2026年08月电子账单.eml"))
        val p = parseFile("00_北京银行_信用卡2026年08月电子账单.eml")
        val txs = BillParser.parseTransactions(extractBody("00_北京银行_信用卡2026年08月电子账单.eml"), p.billDate ?: base0)
        assertTrue("交易笔数应≥6，实际 ${txs.size}", txs.size >= 6)
        val first = txs.first()
        assertTrue("首笔摘要应含支付宝: ${first.memo}", first.memo.contains("支付宝"))
        assertEquals(2000.00, first.amount, 0.001)
        assertEquals(java.time.LocalDate.of(2026, 7, 18), first.date)
        // 还款是负数金额
        val repay = txs.first { it.memo.contains("自行转入") }
        assertEquals(-1291.90, repay.amount, 0.001)
    }

    @Test
    fun `建行与华夏真实账单交易明细`() {
        assumeTrue(has("05_中国建设银行信用卡电子账单.eml"))
        val ccb = parseFile("05_中国建设银行信用卡电子账单.eml")
        val ccbTxs = BillParser.parseTransactions(extractBody("05_中国建设银行信用卡电子账单.eml"), ccb.billDate ?: base0)
        assertTrue(ccbTxs.isNotEmpty())
        assertEquals("ETC停车扣款", ccbTxs.first().memo)
        assertEquals(2.00, ccbTxs.first().amount, 0.001)
        assertTrue(ccbTxs.any { it.memo.contains("转账还款") && it.amount < 0 })

        assumeTrue(has("07_华夏银行_2026年08月.eml"))
        val hxBill = parseFile("07_华夏银行_2026年08月.eml")
        val hxTxs = BillParser.parseTransactions(extractBody("07_华夏银行_2026年08月.eml"), hxBill.billDate ?: base0)
        assertTrue(hxTxs.isNotEmpty())
        assertEquals("利息", hxTxs.first().memo)
        assertEquals(99.25, hxTxs.first().amount, 0.001)
    }

    @Test
    fun `全部样本解析不崩溃且主体识别正确`() {
        assumeTrue(dir.isDirectory)
        val files = dir.listFiles { f -> f.name.endsWith(".eml") } ?: emptyArray()
        assertTrue(files.isNotEmpty())
        files.forEach { f ->
            val p = parseFile(f.name)
            assertNotNull("银行识别失败: ${f.name} -> ${p.bank}", p.bank)
        }
    }

    // ---------- 2026-12 新样本（真实发件人 + 真实版式） ----------

    @Test
    fun `兴业银行真实账单_字段与明细`() {
        assumeTrue(has(dec + "13_兴业银行_2026年12月.eml"))
        val p = parseFile(dec + "13_兴业银行_2026年12月.eml")
        assertEquals("兴业银行", p.bank)
        assertChineseName(p.holder)
        assertEquals("7104", p.tail)
        assertEquals(LocalDate.of(2027, 1, 2), p.dueDate)
        assertEquals(LocalDate.of(2026, 12, 13), p.billDate)
        assertEquals(7.71, p.amountFull!!, 0.001)
        assertEquals(20000.0, p.creditLimit!!, 0.001)
        val txs = BillParser.parseTransactions(extractBody(dec + "13_兴业银行_2026年12月.eml"), p.billDate!!)
        assertEquals(4, txs.size)
        // 还款三笔为负、年费为正
        assertEquals(3, txs.count { it.amount < 0 })
        assertEquals(100.00, txs.first { it.memo.contains("年费") }.amount, 0.001)
    }

    @Test
    fun `建行十二月账单_消费为正还款为负`() {
        assumeTrue(has(dec + "12_建设银行_2026年12月.eml"))
        val p = parseFile(dec + "12_建设银行_2026年12月.eml")
        val body = extractBody(dec + "12_建设银行_2026年12月.eml")
        assertEquals(2629.42, p.amountFull!!, 0.001)
        assertTrue(BillParser.hasTransactionSection(body))
        val txs = BillParser.parseTransactions(body, p.billDate!!)
        assertEquals(9, txs.size)
        // 正文里“【应还款明细】…金额前带“-”的交易表示还款交易…”是长句，不是分表表头
        assertEquals(8, txs.count { it.amount > 0 })
        val repay = txs.first { it.memo.contains("约定还款") }
        assertEquals(-3043.52, repay.amount, 0.001)
    }

    @Test
    fun `交行十二月账单_分表正负号`() {
        assumeTrue(has(dec + "10_交通银行_2026年12月.eml"))
        val p = parseFile(dec + "10_交通银行_2026年12月.eml")
        val txs = BillParser.parseTransactions(extractBody(dec + "10_交通银行_2026年12月.eml"), p.billDate!!)
        assertEquals(-4200.00, txs.first { it.memo.contains("信用卡还款") }.amount, 0.001)
        assertEquals(240.00, txs.first { it.memo.contains("消费") && it.memo.contains("财付通") }.amount, 0.001)
    }

    @Test
    fun `中信真实邮件_不带交易表_靠账单构成解释`() {
        assumeTrue(has(dec + "14_中信银行_2026年12月.eml"))
        val p = parseFile(dec + "14_中信银行_2026年12月.eml")
        val body = extractBody(dec + "14_中信银行_2026年12月.eml")
        assertEquals("中信银行", p.bank)
        assertEquals("5918", p.tail)
        assertEquals(LocalDate.of(2027, 1, 10), p.dueDate)
        assertEquals(405.09, p.amountFull!!, 0.001)
        assertEquals(20.25, p.amountMin!!, 0.001)
        // 持卡人被打码成“夏*成”
        assertTrue(com.juxi.cardkeeper.parse.HolderNames.isMasked(p.holder!!))
        assertTrue(BillParser.parseTransactions(body, p.billDate!!).isEmpty())
        assertFalse("中信邮件没有交易表", BillParser.hasTransactionSection(body))
        // 账单构成：上期 6734.19 − 已还 6750.00 + 新增 420.90 = 405.09
        val comp = BillParser.parseComposition(body, p.amountFull).associate { it.label to it.amount }
        assertEquals(6734.19, comp["上期应还款额"]!!, 0.001)
        assertEquals(6750.00, comp["上期已还款额"]!!, 0.001)
        assertEquals(420.90, comp["本期新增金额"]!!, 0.001)
        assertEquals(405.09, comp["账户账单金额"]!!, 0.001)
    }

    @Test
    fun `华夏真实邮件_上期未还加利息`() {
        assumeTrue(has(dec + "16_华夏银行_2026年12月.eml"))
        val p = parseFile(dec + "16_华夏银行_2026年12月.eml")
        val body = extractBody(dec + "16_华夏银行_2026年12月.eml")
        assertEquals("华夏银行", p.bank)
        assertEquals("3531", p.tail)
        assertEquals(7926.44, p.amountFull!!, 0.001)
        assertEquals(6609.45, p.amountMin!!, 0.001)
        // 本期只有一笔利息；7926 的大头是上期没还的 7824.34
        val txs = BillParser.parseTransactions(body, p.billDate!!)
        assertEquals(1, txs.size)
        assertEquals(102.10, txs[0].amount, 0.001)
        val comp = BillParser.parseComposition(body, p.amountFull).associate { it.label to it.amount }
        assertEquals(7824.34, comp["上期账单金额"]!!, 0.001)
        assertEquals(0.0, comp["本期已还金额"]!!, 0.001)
        assertEquals(102.10, comp["循环利息"]!!, 0.001)
    }

    @Test
    fun `光大十二月无欠款月_无交易表无构成`() {
        assumeTrue(has(dec + "17_光大_2026年12月_a.eml"))
        val p = parseFile(dec + "17_光大_2026年12月_a.eml")
        val body = extractBody(dec + "17_光大_2026年12月_a.eml")
        assertEquals("光大银行", p.bank)
        assertEquals(0.0, p.amountFull!!, 0.001)
        assertTrue(BillParser.parseTransactions(body, p.billDate!!).isEmpty())
        assertFalse(BillParser.hasTransactionSection(body))
        assertTrue(BillParser.parseComposition(body, p.amountFull).isEmpty())
    }

    @Test
    fun `广发十二月无欠款_不产生假交易`() {
        assumeTrue(has(dec + "11_广发_2026年12月.eml"))
        val p = parseFile(dec + "11_广发_2026年12月.eml")
        val body = extractBody(dec + "11_广发_2026年12月.eml")
        assertEquals("广发银行", p.bank)
        assertEquals(0.0, p.amountFull!!, 0.001)
        assertTrue(p.problems.none { it.contains("应还金额") })
        assertTrue(BillParser.parseTransactions(body, p.billDate!!).isEmpty())
    }

    @Test
    fun `银行营销邮件_不生成账单`() {
        assumeTrue(has(dec + "19_光大营销邮件.eml"))
        val p = parseFile(dec + "19_光大营销邮件.eml")
        assertEquals("光大银行", p.bank)
        assertNull("营销邮件不应有还款日", p.dueDate)
        assertNull(p.amountFull)
    }
}
