package com.juxi.cardkeeper.mail

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * 后台定时同步（每天早上 9 点）。逻辑全在 [MailSync.runOnce]，
 * 和前台「同步邮件账单」按钮走同一条路。
 */
class MailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        MailSync.runOnce(applicationContext)
        return Result.success()
    }
}
