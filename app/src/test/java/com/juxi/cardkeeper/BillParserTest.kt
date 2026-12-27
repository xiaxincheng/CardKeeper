package com.juxi.cardkeeper

import com.juxi.cardkeeper.mail.MailFetcher
import com.juxi.cardkeeper.parse.BillParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BillParserTest {

    private val base = LocalDate.of(2025, 12, 28)

    @Test
    fun `招商银行完整账单`() {
        val body = """
            【招商银行】您尾号1234的信用卡12月账单已出，请查收电子账单。
            本期应还金额：人民币8,000.00元
            最低还款额：800.00元
            到期还款日：2026年01月10日
        """.trimIndent()
        val p = BillParser.parseEmail("您12月账单已出", "招商银行", "ccmail@cmbchina.com", body, base)
        assertEquals("招商银行", p.bank)
        assertEquals("1234", p.tail)
        assertEquals(8000.0, p.amountFull!!, 0.001)
        assertEquals(800.0, p.amountMin!!, 0.001)
        assertEquals(LocalDate.of(2026, 1, 10), p.dueDate)
    }

    @Test
    fun `上期金额不干扰本期金额`() {
        val body = """
            上期账单金额：1,000.00元
            本期账单金额：2,000.00元
            最低还款额：200.00元
            到期还款日：2026-01-20
        """.trimIndent()
        val p = BillParser.parseEmail("【中国工商银行】信用卡电子账单", "工商银行", "noreply@icbc.com.cn", body, base)
        assertEquals("工商银行", p.bank)
        assertEquals(2000.0, p.amountFull!!, 0.001)
        assertEquals(200.0, p.amountMin!!, 0.001)
        assertEquals(LocalDate.of(2026, 1, 20), p.dueDate)
    }

    @Test
    fun `无年份日期跨年推断`() {
        val body = "尊敬的客户：您尾号8888的卡片本期应还款额12,345.67元，最低还款额1,234.56元，到期还款日：01月15日，请按时还款。"
        val p = BillParser.parseEmail("账单提醒", "中信银行信用卡中心", "bill@citicbank.com", body, base)
        assertEquals("中信银行", p.bank)
        assertEquals("8888", p.tail)
        assertEquals(12345.67, p.amountFull!!, 0.001)
        assertEquals(1234.56, p.amountMin!!, 0.001)
        assertEquals(LocalDate.of(2026, 1, 15), p.dueDate)
    }

    @Test
    fun `最低应还款额不被误判为全额`() {
        val body = "最低应还款额：500.00元。本期应还金额3,000.00元。"
        val p = BillParser.parseEmail(null, null, null, body, base)
        assertEquals(3000.0, p.amountFull!!, 0.001)
        assertEquals(500.0, p.amountMin!!, 0.001)
    }

    @Test
    fun `短信招商银行格式`() {
        val sms = "【招商银行】您尾号1234的信用卡12月账单已出，应还金额人民币8000元，还款日1月10日，请按时还款。"
        val p = BillParser.parseSmsBody(sms, base)!!
        assertEquals("招商银行", p.bank)
        assertEquals("1234", p.tail)
        assertEquals(8000.0, p.amountFull!!, 0.001)
        assertNull(p.amountMin)
        assertEquals(LocalDate.of(2026, 1, 10), p.dueDate)
    }

    @Test
    fun `短信请于日前还清格式`() {
        val sms = "【浦发银行】提醒：您尾号6666的信用卡人民币账户当期账单应还总额￥2,400.00元，请于01月08日前还清，以免影响信用。"
        val p = BillParser.parseSmsBody(sms, LocalDate.of(2025, 12, 30))!!
        assertEquals("浦发银行", p.bank)
        assertEquals("6666", p.tail)
        assertEquals(2400.0, p.amountFull!!, 0.001)
        assertEquals(LocalDate.of(2026, 1, 8), p.dueDate)
    }

    @Test
    fun `HTML正文先剥离标签再解析`() {
        val html = "<html><body><p>本期账单金额：1,234.56元</p><p>最低还款额：123.45元</p><p>到期还款日：2026年02月08日</p></body></html>"
        val text = MailFetcher.stripHtml(html)
        val p = BillParser.parseEmail("电子账单", "广发银行", "ccsvc@gdb.com.cn", text, base)
        assertEquals(1234.56, p.amountFull!!, 0.001)
        assertEquals(123.45, p.amountMin!!, 0.001)
        assertEquals(LocalDate.of(2026, 2, 8), p.dueDate)
    }

    @Test
    fun `仅日期的账单日结合还款日推算账期`() {
        val body = "您尾号2222的信用卡本期账单金额1,000.00元，账单日：每月17日，到期还款日：2026年1月6日"
        val p = BillParser.parseEmail(null, "交通银行", "creditcard@bankcomm.com", body, base)
        assertEquals("交通银行", p.bank)
        assertEquals(LocalDate.of(2026, 1, 6), p.dueDate)
        assertEquals(LocalDate.of(2025, 12, 17), p.billDate)
    }

    @Test
    fun `中信金额紧跟还款日无标签`() {
        val body = "中信银行信用卡电子账单 已出，详见如下摘要：\n到期还款日：2026年01月17日 RMB12,345.67 RMB1,234.56 RMB66,000.00\n尾号8888 交易日 交易摘要 人民币金额"
        val p = BillParser.parseEmail(null, "中信银行", "bill@citicbank.com", body, base)
        assertEquals(LocalDate.of(2026, 1, 17), p.dueDate)
        assertEquals(12345.67, p.amountFull!!, 0.001)
        assertEquals("8888", p.tail)
    }

    @Test
    fun `识别持卡人姓名`() {
        val body = "尊敬的张伟先生：\n您尾号1234的信用卡本期应还金额：1,000.00元，到期还款日：2026-02-10"
        val p = BillParser.parseEmail(null, null, null, body, base)
        assertEquals("张伟", p.holder)
        assertEquals(LocalDate.of(2026, 2, 10), p.dueDate)

        val noName = "尊敬的客户您好！您尾号5678的信用卡本期应还金额：500.00元，到期还款日：2026-02-15"
        assertNull(BillParser.parseEmail(null, null, null, noName, base).holder)
    }

    @Test
    fun `识别信用额度`() {
        val body = "尊敬的平安银行信用卡客户：\n本期还款日2026-02-08信用额度¥50,000.00\n本期应还金额：8,000.00元 最低还款额：800.00元"
        val p = BillParser.parseEmail(null, "平安银行", "creditcard@pingan.com.cn", body, base)
        assertEquals(50000.0, p.creditLimit!!, 0.001)
        assertEquals(LocalDate.of(2026, 2, 8), p.dueDate)
        assertEquals(8000.0, p.amountFull!!, 0.001)
    }

    @Test
    fun `额度与持卡人的常见变体`() {
        val body = "尊敬的王芳小姐：\n您的永久额度：￥50,000.00，本期应还金额（人民币元）：¥2,000.00元\n最低还款额（人民币元）：200.00元 到期还款日2026-03-05"
        val p = BillParser.parseEmail(null, "华夏银行", "cc@hxb.com.cn", body, base)
        assertEquals("王芳", p.holder)
        assertEquals(50000.0, p.creditLimit!!, 0.001)
        assertEquals(2000.0, p.amountFull!!, 0.001)
        assertEquals(200.0, p.amountMin!!, 0.001)
        assertEquals(LocalDate.of(2026, 3, 5), p.dueDate)
    }

    @Test
    fun `持卡人无冒号写法`() {
        val body = "持卡人张伟，您尾号1234的信用卡本期应还金额1,000.00元，到期还款日：2026-02-10"
        val p = BillParser.parseEmail(null, null, null, body, base)
        assertEquals("张伟", p.holder)
        assertEquals(1000.0, p.amountFull!!, 0.001)
    }

    @Test
    fun `掩码卡号识别尾号`() {
        val body = "尊敬的客户，您的卡号****5678本期应还金额：500.00元，到期还款日：2026-03-01"
        val p = BillParser.parseEmail(null, null, null, body, base)
        assertEquals("5678", p.tail)
        assertEquals(500.0, p.amountFull!!, 0.001)
        assertEquals(LocalDate.of(2026, 3, 1), p.dueDate)
        assertNull(p.bank)
    }

    // ---------- 2026-12 修订：分表正负号 / 假交易 / 账单构成 / 打码姓名 ----------

    @Test
    fun `分表版式_还款表的金额补负号_消费表保持正数`() {
        val body = """
            还款、退货、费用返还明细
            交易
            日期
            交易
            说明
            交易
            金额
            08/27
            08/27
            0756
            信用卡还款 还款-人行-张三 9443 转入卡9443 中国建设银行
            CNY
            3000.00
            CNY
            3000.00
            消费、取现、其他费用明细
            交易
            日期
            09/03
            09/03
            0756
            消费 财付通-某石油公司
            CNY
            560.00
            CNY
            560.00
        """.trimIndent()
        val txs = BillParser.parseTransactions(body, LocalDate.of(2026, 9, 3))
        assertEquals(2, txs.size)
        assertEquals(-3000.00, txs[0].amount, 0.001)
        assertEquals(560.00, txs[1].amount, 0.001)
    }

    @Test
    fun `正文里的长句不是分表表头`() {
        val body = """
            【应还款明细】请按以下卡号、币种分别还款 ◇金额前带"-"的交易表示还款交易、调整交易等。
            交易日
            银行记账日
            卡号后四位
            2026-11-11
            2026-11-11
            1612
            支付宝-某公司
            CNY
            1552.52
            CNY
            1552.52
        """.trimIndent()
        val txs = BillParser.parseTransactions(body, LocalDate.of(2026, 12, 10))
        assertEquals(1, txs.size)
        assertEquals(1552.52, txs[0].amount, 0.001)
    }

    @Test
    fun `汇总表里的币种加金额不是交易`() {
        val body = """
            卡号末四位
            本期账单金额
            最低还款额
            最后还款日
            入账货币
            存款
            9002
            无欠款
            无欠款
            2026/09/26
            人民币
            15.00
        """.trimIndent()
        assertTrue(BillParser.parseTransactions(body, LocalDate.of(2026, 9, 6)).isEmpty())
        assertFalse(BillParser.hasTransactionSection(body))
    }

    @Test
    fun `金额后面的四位是尾号`() {
        val body = """
            交易日
            记账日
            交易摘要
            交易金额
            卡号末四位
            2026/07/18
            2026/07/18
            支付宝-某店铺
            RMB:2,000.00
            4979
            2026/07/27
            2026/07/27
            自行转入 6214000000000000
            RMB:-500.00
            4979
        """.trimIndent()
        val txs = BillParser.parseTransactions(body, LocalDate.of(2026, 8, 17))
        assertEquals(2, txs.size)
        assertEquals("4979", txs[0].tail)
        assertEquals(-500.00, txs[1].amount, 0.001)
        // 整封账单没有掩码卡号、也没有“卡号末四位”字样时，尾号从交易行兜底
        val rowsOnly = body.substringAfter("卡号末四位\n")
        val bill = "尊敬的张伟先生，本期应还款金额：1,500.00元\n$rowsOnly"
        assertEquals("4979", BillParser.parseEmail(null, null, null, bill, base).tail)
    }

    @Test
    fun `无欠款按零处理`() {
        val body = "尊敬的王芳女士，您本期账单金额 无欠款，最低还款额 无欠款，最后还款日 2026-09-26"
        val p = BillParser.parseEmail("广发信用卡 2026年09月电子账单", "广发银行", "creditcard@cgbchina.com.cn", body, base)
        assertEquals(0.0, p.amountFull!!, 0.001)
        assertEquals(0.0, p.amountMin!!, 0.001)
        assertTrue(p.problems.none { it.contains("应还金额") || it.contains("最低还款额") })
    }

    @Test
    fun `账单构成_标签块后跟等长数值`() {
        val body = """
            人民币账务信息
            本期应还款
            =
            上期账单金额
            -
            本期已还金额
            +
            本期账单金额
            +
            本期调整金额
            +
            循环利息
            ￥7,926.44
            ￥7,824.34
            ￥0.00
            ￥0.00
            ￥0.00
            ￥102.10
        """.trimIndent()
        val comp = BillParser.parseComposition(body, 7926.44).associate { it.label to it.amount }
        assertEquals(7824.34, comp["上期账单金额"]!!, 0.001)
        assertEquals(102.10, comp["循环利息"]!!, 0.001)
        // 对不上账单应还额的另一张表不算
        assertTrue(BillParser.parseComposition(body, 123.45).isEmpty())
    }

    @Test
    fun `账单构成_拆行标签和卡号币种占位`() {
        val body = """
            卡号
            末四位
            入账
            货币
            本期
            账单金额
            =
            上期
            账单金额
            -
            上期
            还款金额
            +
            本期
            消费金额
            -
            本期
            调整金额
            + 消费
            利息
            + 现金
            利息
            9002
            人民币
            1,500.00
            =
            1,000.00
            -
            1,000.00
            +
            1,500.00
            -
            0.00
            +
            0.00
            +
            0.00
        """.trimIndent()
        val rows = BillParser.parseComposition(body, 1500.0)
        assertEquals(listOf("本期账单金额", "上期账单金额", "上期还款金额", "本期消费金额", "本期调整金额", "消费利息", "现金利息"), rows.map { it.label })
        assertEquals(1500.0, rows[0].amount!!, 0.001)
    }

    @Test
    fun `有没有交易表`() {
        assertTrue(BillParser.hasTransactionSection("交易日 \n记账日 \n交易摘要 \n卡尾号后四位 \n交易金额 "))
        assertTrue(BillParser.hasTransactionSection("交易日期\nTrans Date\n记账日期\nPost Date"))
        assertTrue(BillParser.hasTransactionSection("交易\n日期\nTransaction\nDate \n记账\n日期"))
        // 正文里提到“交易明细”不算有表
        assertFalse(BillParser.hasTransactionSection("1. 账户交易明细中商户名称仅供您参考，如与签购单不符，请以签购单为准。"))
        assertFalse(BillParser.hasTransactionSection("卡号\nCard Number\n上期应还款额\nPrevious Balance"))
    }

    @Test
    fun `打码持卡人识别与还原`() {
        val body = "尊敬的 张*明 先生：感谢您使用中信银行信用卡，本期应还款总额 CNY 405.09，到期还款日 2027年01月10日"
        val p = BillParser.parseEmail("中信银行信用卡电子账单", null, "citiccard@bill.citiccard.com", body, base)
        assertEquals("张*明", p.holder)
        val known = listOf("张小明", "王小芳", "李小明", "张小")
        // 长度相同且非星号位全部一致才算命中
        assertEquals("张小明", com.juxi.cardkeeper.parse.HolderNames.unmask("张*明", known))
        // 没打码原样返回；长度对不上；对上多个就不猜
        assertEquals("王小芳", com.juxi.cardkeeper.parse.HolderNames.unmask("王小芳", known))
        assertEquals("王*", com.juxi.cardkeeper.parse.HolderNames.unmask("王*", known))
        assertEquals("李*明", com.juxi.cardkeeper.parse.HolderNames.unmask("李*明", listOf("李小明", "李大明")))
        assertEquals("*小芳", com.juxi.cardkeeper.parse.HolderNames.unmask("*小芳", listOf("王小芳", "李小芳")))
    }
}
