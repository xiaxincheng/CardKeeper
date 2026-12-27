package com.juxi.cardkeeper.mail

import android.content.Context
import com.juxi.cardkeeper.data.AppDatabase
import com.juxi.cardkeeper.data.CardEntity
import com.juxi.cardkeeper.data.CardMerger
import com.juxi.cardkeeper.data.ParseLogEntity
import com.juxi.cardkeeper.data.TransactionEntity
import com.juxi.cardkeeper.parse.BillParser
import com.juxi.cardkeeper.parse.HolderNames
import com.juxi.cardkeeper.security.CryptoBox
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 同步一次：遍历所有已配置邮箱，拉取近两个月账单邮件（含 PDF 附件）并解析入库。
 * 前台「同步邮件账单」按钮和后台每日任务（MailSyncWorker）共用这一份逻辑。
 */
object MailSync {

    const val TX_OK = "ok"       // 交易明细已解析
    const val TX_NONE = "none"   // 邮件里没有交易表（本期无交易，或银行邮件本来就不给明细）
    const val TX_FAIL = "fail"   // 有交易表但一行都没解析出来（版式待适配）

    private val RANK = mapOf(TX_OK to 2, TX_FAIL to 1, TX_NONE to 0)

    /** 一次同步的结果，给界面提示用 */
    data class Summary(
        val mails: Int = 0,          // 命中的银行邮件数
        val bills: Int = 0,          // 识别出的账单数
        val errors: List<String> = emptyList()   // 每个出错邮箱一条
    )

    // 打开 App 的自动同步和手动点按钮可能同时触发，串行执行免得重复拉邮件
    private val mutex = Mutex()

    suspend fun runOnce(context: Context): Summary = mutex.withLock { withContext(Dispatchers.IO) {
        val summary = Summary()
        try { PDFBoxResourceLoader.init(context.applicationContext) } catch (_: Exception) {}
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val pdfPasswords = (prefs.getString("pdf_passwords", "") ?: "")
            .split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }

        val db = AppDatabase.get(app)
        val logDao = db.parseLogDao()
        val cardDao = db.cardDao()
        val txDao = db.transactionDao()
        val boxes = db.mailboxDao().getAll()

        var mails = 0
        var bills = 0
        val errors = mutableListOf<String>()
        if (boxes.isEmpty()) {
            // 没配邮箱也要做一次清理，别让旧数据一直躺着
            cleanup(db, LocalDate.now())
            return@withContext summary
        }

        // 已知的完整持卡人姓名：把“夏*成”这类打码姓名对回去
        val knownHolders = cardDao.distinctHolders()
        for (box in boxes) {
            try {
                val fetched = MailFetcher.fetch(
                    box.copy(authCode = CryptoBox.decrypt(box.authCode)),
                    daysBack = 62, pdfPasswords
                )
                mails += fetched.size
                var ok = 0
                for (mail in fetched) {
                    val sent = Instant.ofEpochMilli(mail.sentDate).atZone(ZoneId.systemDefault()).toLocalDate()
                    val parsed = BillParser.parseEmail(
                        mail.subject, mail.fromPersonal, mail.fromAddress, mail.bodyText, sent
                    )
                    val bank = parsed.bank
                    val due = parsed.dueDate
                    val accepted = bank != null && due != null
                    val holder = parsed.holder?.let { HolderNames.unmask(it, knownHolders) }
                    val missing = buildString {
                        if (holder == null) append(" [持卡人未识别]")
                        if (parsed.creditLimit == null) append(" [额度未识别]")
                    }
                    // 失败或缺字段时附上正文片段，方便远程定位各银行的写法
                    val excerpt = if (!accepted || missing.isNotEmpty()) {
                        "\n正文片段: ${mail.bodyText.take(150).replace("\n", " ")}"
                    } else ""
                    // 既没有还款日也没有金额：是银行的营销/通知邮件，不是账单——和“账单没解析出来”分开写，免得看着像出故障
                    val notABill = !accepted && parsed.dueDate == null && parsed.amountFull == null
                    logDao.insert(
                        ParseLogEntity(
                            time = System.currentTimeMillis(),
                            source = "EMAIL",
                            fromInfo = "${box.email} ← ${mail.fromAddress ?: "?"}",
                            subject = mail.subject.take(120),
                            ok = accepted,
                            detail = when {
                                accepted ->
                                    "银行=$bank 尾号=${parsed.tail ?: "-"} 持卡人=${holder ?: "-"} 还款日=$due 应还=${parsed.amountFull ?: "-"} 最低=${parsed.amountMin ?: "-"} 额度=${parsed.creditLimit ?: "-"}$missing${if (mail.hadPdf) "（PDF账单）" else ""}$excerpt"
                                notABill -> "不是账单（银行的营销/通知邮件），已忽略"
                                else -> "未识别（${parsed.problems.joinToString("、")}）$excerpt"
                            }
                        )
                    )
                    if (bank == null || due == null) continue
                    val tail = parsed.tail ?: ""
                    val dueDay = due.toEpochDay()
                    if (db.ignoredCardDao().count(bank, tail) > 0) {
                        logDao.insert(
                            ParseLogEntity(
                                time = System.currentTimeMillis(), source = "EMAIL",
                                fromInfo = mail.fromAddress ?: "?", subject = mail.subject.take(120),
                                ok = false, detail = "已跳过：此卡被标记为弃用"
                            )
                        )
                        continue
                    }
                    storeBill(db, bank, tail, dueDay, parsed, holder, mail.bodyText)
                    ok++
                }
                bills += ok
                db.mailboxDao().upsert(box.copy(lastSyncAt = System.currentTimeMillis(), lastError = null))
                logDao.insert(
                    ParseLogEntity(
                        time = System.currentTimeMillis(), source = "EMAIL",
                        fromInfo = box.email, subject = "同步完成", ok = true,
                        detail = "命中邮件 ${fetched.size} 封，识别账单 $ok 封"
                    )
                )
            } catch (e: Exception) {
                val msg = e.message?.take(200)
                db.mailboxDao().upsert(box.copy(lastError = msg))
                logDao.insert(
                    ParseLogEntity(
                        time = System.currentTimeMillis(), source = "EMAIL",
                        fromInfo = box.email, subject = "同步失败", ok = false,
                        detail = e.message ?: e.javaClass.simpleName
                    )
                )
                errors += "${box.email}：${msg ?: "连接失败"}"
            }
        }
        cleanup(db, LocalDate.now())
        Summary(mails = mails, bills = bills, errors = errors)
    } }

    /** 一封账单邮件 → 账单行 + 交易明细（按账期全量重建，幂等） */
    private suspend fun storeBill(
        db: AppDatabase, bank: String, tail: String, dueDay: Long,
        parsed: BillParser.Parsed, holder: String?, body: String
    ) {
        val txDao = db.transactionDao()
        // 交易明细：有表且解析出来 = ok；有表解析不出 = fail；邮件里没有表 = none
        val txCtx = parsed.billDate ?: LocalDate.ofEpochDay(dueDay)
        val txs = BillParser.parseTransactions(body, txCtx)
        val hasTable = BillParser.hasTransactionSection(body)
        var txState = when {
            txs.isNotEmpty() -> TX_OK
            hasTable -> TX_FAIL
            else -> TX_NONE
        }
        // 同一账期常有“账单已出”+“提醒还款”两封邮件，还款日相同。提醒邮件里没有交易表，
        // 不能让它把从账单邮件解析出的明细抹掉——已有的结果只升级、不降级
        val keptTx = txDao.countForBill(bank, tail, dueDay, TransactionEntity.KIND_TX)
        val keptComp = txDao.countForBill(bank, tail, dueDay, TransactionEntity.KIND_COMP)
        if (RANK.getValue(txState) >= rankOf(keptTx, keptComp)) {
            txDao.deleteForBill(bank, tail, dueDay)
            if (txs.isNotEmpty()) {
                txDao.insertAll(
                    txs.map { t ->
                        TransactionEntity(
                            bank = bank, tail = tail, dueEpochDay = dueDay,
                            txEpochDay = t.date?.toEpochDay(), memo = t.memo, amount = t.amount
                        )
                    }
                )
            } else if (txState == TX_FAIL) {
                // 有表解析不出：退一步显示银行自己的账单构成，至少说明钱是怎么来的
                txDao.insertAll(
                    BillParser.parseComposition(body, parsed.amountFull).map { row ->
                        TransactionEntity(
                            bank = bank, tail = tail, dueEpochDay = dueDay, txEpochDay = null,
                            memo = row.label, amount = row.amount ?: 0.0,
                            kind = TransactionEntity.KIND_COMP
                        )
                    }
                )
            }
        } else {
            txState = if (keptTx > 0) TX_OK else TX_FAIL
        }

        CardMerger.upsertMerged(
            db.cardDao(),
            CardEntity(
                bank = bank,
                tail = tail,
                holder = holder ?: "",
                dueEpochDay = dueDay,
                billEpochDay = parsed.billDate?.toEpochDay(),
                amountFull = parsed.amountFull,
                amountMin = parsed.amountMin,
                creditLimit = parsed.creditLimit,
                source = "EMAIL",
                txState = txState
            )
        )
    }

    /** 库里已有的明细处于什么等级 */
    private fun rankOf(keptTx: Int, keptComp: Int): Int = when {
        keptTx > 0 -> RANK.getValue(TX_OK)
        keptComp > 0 -> RANK.getValue(TX_FAIL)
        else -> -1
    }

    /** 清理：短信提醒过期即失效，45 天后删除；邮件账单保留 400 天作往期记录，连同它们的还款/明细一起清 */
    private suspend fun cleanup(db: AppDatabase, today: LocalDate) {
        db.cardDao().deleteStaleSms(today.minusDays(45).toEpochDay())
        val oldCutoff = today.minusDays(400).toEpochDay()
        db.cardDao().deleteOlderThan(oldCutoff)
        db.transactionDao().deleteOlderThan(oldCutoff)
        db.repaymentDao().deleteOlderThan(oldCutoff)
        db.parseLogDao().deleteOlderThan(System.currentTimeMillis() - 30L * 24 * 3600_000L)
    }
}
