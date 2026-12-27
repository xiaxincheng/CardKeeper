package com.juxi.cardkeeper.parse

import java.time.LocalDate

/**
 * 从账单邮件正文 / 银行短信里提取：银行、卡号尾号、还款日、账单日、应还金额、最低还款额。
 * 各银行格式不一且会改版，解析不到的字段会记进 problems，由日志页展示。
 */
object BillParser {

    data class Parsed(
        var bank: String? = null,
        var holder: String? = null,
        var tail: String? = null,
        var dueDate: LocalDate? = null,
        var billDate: LocalDate? = null,
        var amountFull: Double? = null,
        var amountMin: Double? = null,
        var creditLimit: Double? = null,
        val problems: MutableList<String> = mutableListOf()
    )

    private const val NUM = "([0-9][0-9,]*(?:\\.[0-9]{1,2})?)"

    private val FULL_LABELS = listOf(
        "本期应还款金额", "本期应还欠款金额", "本期全部应还款额", "本期应还款总额",
        "本期新增应还款", "本期应还款额", "本期应还金额", "本期应还款", "本期账单金额",
        "本期应还欠款", "本期应还总额", "账单应还总额", "应还款总额", "应还款金额",
        "应还款额", "应还总金额", "应还金额", "应还总额", "账单金额", "本期应还", "应还欠款"
    ).sortedByDescending { it.length }

    private val MIN_LABELS = listOf(
        "最低还款金额", "最低应还款额", "最低还款额", "最低应还金额", "最低应还款", "最低还款"
    ).sortedByDescending { it.length }

    private val DUE_LABELS = listOf(
        "到期还款日期", "最后还款日期", "到期还款日", "最后还款日", "最迟还款日",
        "还款到期日", "本期到期日", "本期还款日", "应还款日", "还款日期",
        "到期日", "还款日"
    ).sortedByDescending { it.length }

    // (?<!上期)(?<!最低)：避免“上期账单金额 / 最低应还款额”里的子串被误当成全额
    // (?!组成|说明|详情|信息)：排除“本期账单金额组成说明”这类正文提及（广发实测踩坑）
    // 闸门间隔：标签到数值最多 42 个非数字字符（光大双语表格+空行实测 34），但中途不许
    // 跨过其他字段标签——防广发式“表头一行、数值一行”的列式表格串列（把卡号 9002 当金额）
    private const val LABEL_GATE =
        "最低还款金额|最低应还款额|最低还款额|最低应还金额|最低应还款|最低还款|" +
            "最后还款日|到期还款日|还款日|卡号末四位|尾号|账单周期|账单日|" +
            "信用额度|个人消费额度|授信额度|取现额度|可用额度"

    private val fullAmountRegex =
        Regex("(?<!上期)(?<!最低)(?:${FULL_LABELS.joinToString("|")})(?!组成|说明|详情|信息)(?:(?!$LABEL_GATE)[^0-9]){0,42}$NUM")
    private val minAmountRegex =
        Regex("(?:${MIN_LABELS.joinToString("|")})(?!组成|说明|详情|信息)(?:(?!$LABEL_GATE)[^0-9]){0,42}$NUM")

    // 双币账单（华夏实测）：美元 ＄0.00 排在人民币 ￥7,520.61 前面——优先取带 ￥/¥ 标记的人民币金额
    private val fullRmbRegex =
        Regex("(?<!上期)(?<!最低)(?:${FULL_LABELS.joinToString("|")})(?!组成|说明|详情|信息)[\\s\\S]{0,30}?[￥¥]\\s*$NUM")
    private val minRmbRegex =
        Regex("(?:${MIN_LABELS.joinToString("|")})(?!组成|说明|详情|信息)[\\s\\S]{0,30}?[￥¥]\\s*$NUM")

    // 信用额度（不用“可用额度”，那个随消费变动不代表总额度）；广发叫“个人消费额度”
    private val limitRegex =
        Regex("(?:个人消费额度|信用卡额度|信用额度|固定额度|授信额度|总额度|永久额度)[^0-9]{0,32}$NUM")

    // 建行列式表格：本期全部应还款额 … 最低还款额 … 人民币（CNY）后跟两个金额（全额、最低）
    private val ccbAmountRegex =
        Regex("本期全部应还款额[\\s\\S]{0,150}?最低还款额[\\s\\S]{0,150}?人民币[^0-9]{0,14}([0-9][0-9,]*\\.[0-9]{2})[^0-9]{0,16}([0-9][0-9,]*\\.[0-9]{2})")

    // 账单周期 “2026/08/11-2026/09/10” → 账单日取周期末日
    private val billPeriodRegex =
        Regex("账单周期[^0-9]{0,32}(\\d{4})[/.\\-](\\d{1,2})[/.\\-](\\d{1,2})\\s*[-—~至]\\s*(?:\\d{4}[/.\\-])?(\\d{1,2})[/.\\-](\\d{1,2})")

    // 广发式表头：卡号末四位 … 值行 … 9002（60 字符窗口，排除日期片段）
    private val tailLenientRegex =
        Regex("(?:卡号末四位|尾号|尾数)[\\s\\S]{0,60}?(?<!\\d)(\\d{4})(?![\\d/])")

    // 交行/建行等双语表格：“到期还款日\nPayment Due Date\n2026-09-28”，间隔放宽到 26
    private val dueWithYearRegex =
        Regex("(?:${DUE_LABELS.joinToString("|")})[^0-9]{0,32}(\\d{4})\\s*[年./\\-]\\s*(\\d{1,2})\\s*[月./\\-]\\s*(\\d{1,2})\\s*日?")
    private val dueNoYearRegex =
        Regex("(?:${DUE_LABELS.joinToString("|")})[^0-9]{0,32}(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日?")
    // “请于01月08日前还清” 这类没有还款日标签的写法
    private val dueBeforeRegex =
        Regex("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日?前还(?:款|清)")
    // 广发式“表头一行、数值一行”：标签后 60 字符窗口内找完整日期（年/月/日结构自校验）
    private val dueLenientRegex =
        Regex("(?:到期还款日|最后还款日|还款日)[\\s\\S]{0,60}?(?<!\\d)(\\d{4})[/.\\-](\\d{1,2})[/.\\-](\\d{1,2})(?!\\d)")

    // 中信等银行：金额不带标签，直接跟在还款日后面（“到期还款日：2026年01月17日 RMB12,345.67”）
    private val dueWithAmountRegex =
        Regex("(?:${DUE_LABELS.joinToString("|")})[^0-9]{0,10}(\\d{4})\\s*[年./\\-]\\s*(\\d{1,2})\\s*[月./\\-]\\s*(\\d{1,2})\\s*日?[^0-9]{0,8}([0-9][0-9,]*\\.[0-9]{2})")

    private val billDateWithYearRegex =
        Regex("(?:账单日|结账日|记账日|出账日)[^0-9]{0,32}(\\d{4})\\s*[年./\\-]\\s*(\\d{1,2})\\s*[月./\\-]\\s*(\\d{1,2})\\s*日?")

    // “账单日：每月17日” 只有几号没有年月，结合还款日反推所在账期
    private val billDayOnlyRegex =
        Regex("(?:账单日|结账日|记账日|出账日)[^0-9]{0,10}(\\d{1,2})\\s*日")

    private val tailLabeledRegex =
        Regex("(?:尾号|尾数|卡号末四位|卡尾号后四位|末四位|账户末四位|卡号后四位)[^0-9]{0,6}(\\d{4})")
    // 中信掩码卡号带分隔线：6229-18**-****-5918
    private val tailMaskedAfterRegex = Regex("[*xX＊]{2,}[\\s\\-]*(\\d{4})")
    private val tailMaskedBeforeRegex = Regex("(\\d{4})[\\s\\-]*[*xX＊]{2,}")

    // “尊敬的张伟先生 / 王芳小姐 / 持卡人张伟，” → 姓名；排除“尊敬的客户”这类无姓名称呼
    // 中信会打码成“夏*成”：允许星号占位，由 HolderNames.unmask 用已知持卡人还原
    private val holderRegex =
        Regex("(?:尊敬的|亲爱的|持卡人[：:]?)\\s*([\\u4e00-\\u9fa5·*＊]{2,6}?)(?=\\s*(?:先生|女士|小姐|同学|老师|博士|教授|您好|：|，|,))")
    private val HOLDER_BLACKLIST =
        setOf("客户", "用户", "会员", "持卡人", "贵宾", "您", "先生", "女士", "卡友", "阁下", "姓名", "名字", "亲")

    fun parseEmail(
        subject: String?,
        fromPersonal: String?,
        fromAddress: String?,
        body: String,
        sentDate: LocalDate
    ): Parsed {
        val text = (subject?.let { it + "\n" } ?: "") + body
        val p = Parsed()
        p.bank = Banks.fromAddress(fromAddress)
            ?: Banks.fromText(subject)
            ?: Banks.fromText(fromPersonal)
            ?: Banks.fromText(body.take(400))
        parseInto(p, text, sentDate)
        return p
    }

    /** @return 银行都识别不出来时返回 null（多半不是银行短信） */
    fun parseSmsBody(body: String, smsDate: LocalDate): Parsed? {
        val bracket = Regex("【([^】]{2,20})】").find(body)?.groupValues?.get(1)
        val bank = when {
            bracket != null -> Banks.fromText(bracket) ?: Banks.cleanBracketName(bracket)
            else -> Banks.fromText(body)
        } ?: return null
        val p = Parsed(bank = bank)
        parseInto(p, body, smsDate)
        return p
    }

    fun parseInto(p: Parsed, text: String, base: LocalDate) {
        // 建行的列式表格优先：一次配对拿到全额和最低，避免串列
        ccbAmountRegex.find(text)?.let { m ->
            p.amountFull = toAmount(m.groupValues[1])
            p.amountMin = toAmount(m.groupValues[2])
        }
        if (p.amountFull == null) {
            p.amountFull = fullRmbRegex.find(text)?.let { toAmount(it.groupValues[1]) }
        }
        if (p.amountFull == null) {
            p.amountFull = fullAmountRegex.find(text)?.let { toAmount(it.groupValues[1]) }
            if (p.amountFull == null) {
                p.amountFull = dueWithAmountRegex.find(text)?.let { toAmount(it.groupValues[4]) }
            }
        }
        if (p.amountMin == null) {
            p.amountMin = minRmbRegex.find(text)?.let { toAmount(it.groupValues[1]) }
        }
        if (p.amountMin == null) {
            p.amountMin = minAmountRegex.find(text)?.let { toAmount(it.groupValues[1]) }
        }
        p.creditLimit = limitRegex.find(text)?.let { toAmount(it.groupValues[1]) }
        // 广发等无欠款月直接写“无欠款”而不是 0.00：按 0 处理，否则会被当成“未识别金额”
        if (p.amountFull == null && Regex("无欠款").containsMatchIn(text)) {
            p.amountFull = 0.0
            if (p.amountMin == null) p.amountMin = 0.0
        }
        if (p.amountFull == null) p.problems += "未找到应还金额"
        if (p.amountMin == null) p.problems += "未找到最低还款额"

        dueWithYearRegex.find(text)?.let { m ->
            p.dueDate = safeDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        if (p.dueDate == null) {
            dueNoYearRegex.find(text)?.let { m ->
                p.dueDate = resolveYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), base)
            }
        }
        if (p.dueDate == null) {
            dueLenientRegex.find(text)?.let { m ->
                p.dueDate = safeDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }
        }
        if (p.dueDate == null) {
            dueBeforeRegex.find(text)?.let { m ->
                p.dueDate = resolveYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), base)
            }
        }
        if (p.dueDate == null) p.problems += "未找到还款日"

        billDateWithYearRegex.find(text)?.let { m ->
            p.billDate = safeDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        if (p.billDate == null) {
            billPeriodRegex.find(text)?.let { m ->
                val y = m.groupValues[1].toInt()
                p.billDate = safeDate(y, m.groupValues[4].toInt(), m.groupValues[5].toInt())
            }
        }
        if (p.billDate == null) {
            billDayOnlyRegex.find(text)?.let { m ->
                val day = m.groupValues[1].toInt()
                val due = p.dueDate
                if (due != null && day in 1..31) {
                    val base0 = try { due.withDayOfMonth(day) } catch (_: Exception) { null }
                    if (base0 != null) {
                        p.billDate = if (base0.isAfter(due)) base0.minusMonths(1) else base0
                    }
                }
            }
        }

        p.tail = tailLabeledRegex.find(text)?.groupValues?.get(1)
            ?: tailMaskedAfterRegex.find(text)?.groupValues?.get(1)
            ?: tailMaskedBeforeRegex.find(text)?.groupValues?.get(1)
            ?: tailLenientRegex.find(text)?.groupValues?.get(1)

        p.holder = holderRegex.findAll(text)
            .mapNotNull { m -> m.groupValues[1].takeIf { it !in HOLDER_BLACKLIST } }
            .firstOrNull()

        // 尾号兜底：北京等版式没有掩码卡号，卡号末四位只出现在每笔交易金额后面
        if (p.tail == null) {
            val ctxDate = p.billDate ?: p.dueDate ?: base
            parseTransactions(text, ctxDate).mapNotNull { it.tail }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key?.let { p.tail = it }
        }
        if (p.tail == null) p.problems += "未找到卡号尾号"
    }

    /** 诊断用：暴露金额正则的 pattern 和匹配结果 */
    fun debugAmountMatches(text: String): String =
        "FULL_PATTERN=" + fullAmountRegex.pattern + "\n" +
            "MIN_PATTERN=" + minAmountRegex.pattern + "\n" +
            "FULL_MATCH=" + fullAmountRegex.find(text)?.groupValues + "\n" +
            "MIN_MATCH=" + minAmountRegex.find(text)?.groupValues

    private fun toAmount(raw: String): Double? = raw.replace(",", "").toDoubleOrNull()

    data class Tx(val date: LocalDate?, val memo: String, val amount: Double, val tail: String? = null)

    // 交行等把交易拆成两张表：“还款、退货、费用返还明细”和“消费、取现、其他费用明细”，
    // 金额都是正数，方向靠表头——不认表头就会把还款记成消费
    private val debitSectionRegex =
        Regex("^(?=.*(?:消费|取现|支出|借方|(?i:purchase|charge))).*(?:明细|详情|记录|(?i:items|transactions|detail)).*$")
    private val creditSectionRegex =
        Regex("^(?=.*(?:还款|退货|退款|返还|贷方|(?i:repay|refund|credit))).*(?:明细|详情|记录|(?i:items|transactions|detail)).*$")
    // 表头是独立短行；正文里“【应还款明细】请按…还款交易…”这种长句不算（建行实测踩坑）
    private val sectionLineShape = Regex("^[\\u4e00-\\u9fa5A-Za-z、，,/\\s]{2,24}$")
    // 只有币种/账户词的“摘要”不是交易（广发汇总表：最后还款日 → 人民币 → 存款 15.00）
    private val notMemoRegex =
        Regex("^(?:(?:人民币|美元|港币|日元|欧元|存款|溢缴款|欠款|余额)(?:[（(]存款[）)])?\\s*)+$")

    /**
     * 从账单文本提取交易明细。真实账单（HTML 提取后）每个字段独占一行：
     *   日期 / 日期(记账日) / [尾号] / 摘要… / [CNY] / 金额 / [尾号]
     * 北京、建行、华夏、交行、兴业实测版式均覆盖；负数金额表示还款/退款——
     * 银行自己标了负号的照用，没标的（分表版式）按所在表的表头补符号。
     */
    fun parseTransactions(text: String, ctx: LocalDate): List<Tx> {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val dateFull = Regex("^(\\d{4})[/.\\-](\\d{1,2})[/.\\-](\\d{1,2})$")
        // 短日期只认 斜杠/横杠 分隔——不能含点，否则金额 "2.00" 会被当成日期
        val dateShort = Regex("^(\\d{1,2})[/\\-](\\d{1,2})$")
        val amountLine = Regex("^(?:RMB:|CNY|RMB|USD|￥|¥|＄|\\$|人民币)?\\s*(-?[0-9][0-9,]*\\.[0-9]{2})$")
        val currencyOnly = Regex("^(?:CNY|RMB|USD|￥|¥|＄|\\$)$")
        val tailLine = Regex("^\\d{4}$")
        val commaInt = Regex("^(?:CNY|RMB|USD|￥|¥|＄|\\$|人民币)?\\s*-?\\d{1,3}(,\\d{3})+$")
        // 描述里出现其他字段标签 → 是汇总表头不是交易
        val labelAbort = Regex("应还款|最低还款|账单金额|账户币种|还款日|账单日|额度|Balance|Payment|Currency|Dispute|Statement")
        val out = mutableListOf<Tx>()
        fun isDate(s: String) = dateFull.matches(s) || dateShort.matches(s)
        var creditSection = false
        var i = 0
        while (i < lines.size) {
            val mf = dateFull.find(lines[i])
            val ms = if (mf == null) dateShort.find(lines[i]) else null
            if (mf == null && ms == null) {
                // 非日期行：只关心它是不是分表表头
                val headerCandidate = lines[i]
                if (sectionLineShape.matches(headerCandidate)) {
                    if (debitSectionRegex.matches(headerCandidate)) creditSection = false
                    else if (creditSectionRegex.matches(headerCandidate)) creditSection = true
                }
                i++
                continue
            }
            var j = i + 1
            if (j < lines.size && isDate(lines[j])) j++                       // 记账日
            if (j < lines.size && tailLine.matches(lines[j])) j++             // 前置尾号（建行）
            val memo = StringBuilder()
            var amount: Double? = null
            var invalid = false
            while (j < lines.size && j < i + 14) {
                val s = lines[j]
                // 金额判断必须在日期判断之前（防御 "2.00" 之类歧义）
                val am = amountLine.find(s)
                if (am != null) {
                    if (memo.isEmpty()) break
                    amount = toAmount(am.groupValues[1])
                    break
                }
                if (isDate(s)) break
                if (currencyOnly.matches(s)) { j++; continue }
                if (commaInt.matches(s)) { invalid = true; break }
                if (labelAbort.containsMatchIn(s)) { invalid = true; break }
                memo.append(if (memo.isEmpty()) s else " $s")
                j++
            }
            if (memo.isNotEmpty() && notMemoRegex.matches(memo)) invalid = true
            if (!invalid && amount != null && memo.isNotBlank()) {
                val cleaned = memo.toString().replace(Regex("\\s+\\d{4}$"), "").take(60).trim()
                // 北京版式：卡号末四位跟在金额后面
                var tail: String? = null
                if (j + 1 < lines.size && tailLine.matches(lines[j + 1])) {
                    tail = lines[j + 1]
                    j++
                }
                val date = when {
                    mf != null -> safeDate(mf.groupValues[1].toInt(), mf.groupValues[2].toInt(), mf.groupValues[3].toInt())
                    ms != null -> {
                        val base0 = safeDate(ctx.year, ms.groupValues[1].toInt(), ms.groupValues[2].toInt())
                        if (base0 != null && base0.isAfter(ctx.plusDays(10))) base0.minusYears(1) else base0
                    }
                    else -> null
                }
                val signed = if (creditSection && amount > 0) -amount else amount
                out += Tx(date, cleaned, signed, tail)
                i = j + 1
            } else {
                i++
            }
        }
        return out
    }

    /** 账单构成的一行：银行自己的标签 + 金额（标签原样保留，不做角色解释） */
    data class CompRow(val label: String, val amount: Double?)

    // 构成表里的已知标签（长名优先；广发把“本期/账单金额”拆成两行，扫描时会拼回去）
    private val COMP_LABELS = listOf(
        "上期账单金额", "上期应还款额", "上期应还欠款", "上期余额", "上期欠款", "上期应还款", "上期账单",
        "上期还款金额", "上期已还款额", "本期已还金额", "已还款金额", "上期还款额", "已还款额", "还款金额",
        "本期新增金额", "本期消费金额", "本期账单金额", "本期新增应还款", "本期消费", "新增金额",
        "本期调整金额", "调整金额", "本期调整",
        "循环利息", "消费利息", "现金利息", "分期利息", "利息", "违约金", "手续费",
        "本期应还款金额", "本期应还欠款金额", "本期应还款额", "本期应还金额", "本期应还款", "账户账单金额",
        "本期应还款总额", "本期余额", "本期欠款",
        "最低还款金额", "最低还款额", "最低应还款额",
        // 下面两类只占位（卡号/币种列），不进结果
        "卡号末四位", "信用卡卡号", "账户币种", "入账货币", "卡号", "账号"
    ).sortedByDescending { it.length }
    private val COMP_CARD_LABELS = setOf("卡号末四位", "信用卡卡号", "卡号", "账号")
    private val COMP_CURRENCY_LABELS = setOf("账户币种", "入账货币")

    /**
     * 解析账单金额构成表——“本期应还 = 上期账单 − 上期还款 + 本期账单 + 调整 + 利息”这类等式表。
     * 中信等银行的邮件不带交易明细，只有这张表；按银行原样返回“标签 → 金额”，用于解释账单怎么来的。
     * 要求：至少 3 个标签、含“上期”项、数值个数与标签数一致，且有一项对得上账单应还额——对不上就当没找到。
     */
    fun parseComposition(text: String, amountFull: Double?): List<CompRow> {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val englishLine = Regex("^[A-Za-z0-9 .,()/'&\\-]+$")
        val operatorLine = Regex("^[=+\\-−－•·]+$")
        val currencyToken = Regex("^(?:CNY|RMB|USD|人民币|美元)$", RegexOption.IGNORE_CASE)
        val amountToken = Regex("^(?:[￥¥＄$]|CNY|RMB)?\\s*(-?[0-9][0-9,]*\\.[0-9]{2})\\s*(?:元|[（(]存款[）)])?$")
        val cardToken = Regex("^[0-9xX*＊\\-\\s]{8,}$")
        val tailToken = Regex("^\\d{4}$")
        val stripOp = Regex("^[=+\\-−]+\\s*")

        // 当前行起是不是标签：单行直接命中，或 1~3 行拼起来命中（广发：“+ 消费”+“利息”）
        fun labelAt(i: Int): Pair<String, Int>? {
            for (take in 1..3) {
                if (i + take > lines.size) break
                val joined = (0 until take).joinToString("") { lines[i + it].replace(stripOp, "") }
                if (joined in COMP_LABELS) return joined to take
            }
            return null
        }

        var i = 0
        while (i < lines.size) {
            val first = labelAt(i)
            if (first == null) { i++; continue }
            // 1) 标签块：标签行之间允许夹英文对照行、运算符行
            val labels = mutableListOf<String>()
            var k = i
            while (k < lines.size) {
                val lab = labelAt(k)
                if (lab != null) { labels += lab.first; k += lab.second; continue }
                val s = lines[k]
                if (englishLine.matches(s) || operatorLine.matches(s)) { k++; continue }
                break
            }
            // 2) 紧随其后的数值行：逐个对到标签上
            val values = mutableListOf<Double?>()
            var v = k
            while (v < lines.size && values.size < labels.size) {
                val s = lines[v]
                val nextLabel = labels[values.size]
                when {
                    nextLabel in COMP_CARD_LABELS && (cardToken.matches(s) || tailToken.matches(s)) -> { values += null; v++ }
                    nextLabel in COMP_CURRENCY_LABELS && currencyToken.matches(s) -> { values += null; v++ }
                    cardToken.matches(s) -> break                                   // 另一张卡的数据行，不是本表的值
                    else -> {
                        val am = amountToken.find(s)
                        if (am != null) { values += toAmount(am.groupValues[1]); v++ }
                        else if (currencyToken.matches(s) || operatorLine.matches(s) ||
                            s == "（存款）" || s == "(存款)"
                        ) v++
                        else break
                    }
                }
            }
            val ok = labels.size >= 3 && labels.any { it.startsWith("上期") } &&
                values.size == labels.size &&
                (amountFull == null || values.any { it != null && kotlin.math.abs(it - amountFull) < 0.02 })
            if (ok) {
                return labels.zip(values)
                    .filter { it.first !in COMP_CARD_LABELS && it.first !in COMP_CURRENCY_LABELS }
                    .map { CompRow(it.first, it.second) }
            }
            i = maxOf(k, i + 1)
        }
        return emptyList()
    }

    // 交易表的表头行（整行就是表头，不是正文里提到这几个字）
    private val txHeaderLine = Regex(
        "^(?:交易日(?:期)?|记账日(?:期)?|入账日(?:期)?|交易时间|入账时间|交易摘要|交易描述|交易说明|交易金额|" +
            "Trans\\.?\\s*Date|Transaction(?:\\s+Date)?|Post(?:ing)?\\s*Date|" +
            "Description(?:\\s+of\\s+Transaction)?|Trans\\s+Description|T-Date|P-Date)$",
        RegexOption.IGNORE_CASE
    )
    // 交行把表头拆成单字行：“交易 / 日期 / Transaction / Date”
    private val txHeaderSplit = setOf("交易日期", "记账日期", "入账日期", "交易说明", "交易金额", "入账金额", "卡末四位")

    /**
     * 邮件里有没有交易表。有表但一行都没解析出来 = 版式不支持（要反馈）；
     * 没表 = 银行这封邮件本来就不给明细（中信）或本期无交易（光大/广发无欠款月）。
     */
    fun hasTransactionSection(text: String): Boolean {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { txHeaderLine.matches(it) }) return true
        for (i in 0 until lines.size - 1) {
            if (lines[i] + lines[i + 1] in txHeaderSplit) return true
        }
        return false
    }

    private fun safeDate(y: Int, m: Int, d: Int): LocalDate? = try {
        LocalDate.of(y, m, d)
    } catch (_: Exception) {
        null
    }

    /** 只有月日没有年份时，参照邮件/短信的发送日期推年份（含跨年） */
    private fun resolveYear(month: Int, day: Int, base: LocalDate): LocalDate? {
        val candidate = safeDate(base.year, month, day) ?: return null
        return if (candidate.isBefore(base.minusDays(15))) candidate.plusYears(1) else candidate
    }
}
