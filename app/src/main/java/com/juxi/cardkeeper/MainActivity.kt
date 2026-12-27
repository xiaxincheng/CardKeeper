package com.juxi.cardkeeper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.juxi.cardkeeper.notify.Notifier
import com.juxi.cardkeeper.ui.DetailScreen
import com.juxi.cardkeeper.ui.HomeScreen
import com.juxi.cardkeeper.ui.LogScreen
import com.juxi.cardkeeper.ui.MailSetupScreen
import com.juxi.cardkeeper.ui.RankScreen
import com.juxi.cardkeeper.ui.SettingsScreen
import com.juxi.cardkeeper.ui.theme.CardKeeperTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

enum class Screen { HOME, DETAIL, RANK, MAIL, LOGS, SETTINGS }

class MainActivity : ComponentActivity() {

    /** 点通知时要打开的卡片（通知栏 → onNewIntent → 界面层），消费后置空 */
    private val pendingCardId = mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifier.ensureChannel(this)
        pendingCardId.value = cardIdExtra(intent)
        setContent {
            CardKeeperTheme {
                AppRoot(pendingCardId.value) { pendingCardId.value = null }
            }
        }
    }

    // singleTop：App 已在前台/后台时点通知不会重建页面，走这里直接跳到那张卡
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        cardIdExtra(intent)?.let { pendingCardId.value = it }
    }

    private fun cardIdExtra(intent: Intent?): Long? =
        intent?.getLongExtra(EXTRA_CARD_ID, -1L)?.takeIf { it > 0 }

    companion object {
        const val EXTRA_CARD_ID = "card_id"
    }
}

@Composable
fun AppRoot(pendingCardId: Long?, onPendingConsumed: () -> Unit) {
    val vm: AppViewModel = viewModel()
    val context = LocalContext.current
    // rememberSaveable：转屏/系统回收后还停在原来的页面，不会莫名跳回首页
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var detailCardId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val snack by vm.snack.collectAsState()

    LaunchedEffect(Unit) { vm.onAppOpen() }
    LaunchedEffect(snack) {
        snack?.let {
            snackbarHostState.showSnackbar(it)
            vm.snack(null)
        }
    }
    // 点通知直达：等卡片列表从库里读出来（最多 1.5 秒）再跳；卡片已删除就只停在首页
    LaunchedEffect(pendingCardId) {
        val id = pendingCardId ?: return@LaunchedEffect
        val list = withTimeoutOrNull(1500) { vm.cards.first { it.isNotEmpty() } } ?: emptyList()
        if (list.any { it.id == id }) {
            detailCardId = id
            screen = Screen.DETAIL
        }
        onPendingConsumed()
    }

    // 返回键按常规 App 的习惯：子页面返回首页；首页 2 秒内连按两次才退出
    var lastBackAt by remember { mutableStateOf(0L) }
    BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }
    BackHandler(enabled = screen == Screen.HOME) {
        val now = System.currentTimeMillis()
        if (now - lastBackAt < 2000) {
            (context as? Activity)?.finish()
        } else {
            lastBackAt = now
            Toast.makeText(context, "再按一次退出", Toast.LENGTH_SHORT).show()
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.scanSms()
        else vm.snack("没有短信权限，无法扫描。只用邮箱账单也不影响主要功能")
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val ok = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!ok) notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    vm = vm,
                    onNavigate = { screen = it },
                    onRequestSms = { smsPermissionLauncher.launch(Manifest.permission.READ_SMS) },
                    onOpenDetail = { detailCardId = it; screen = Screen.DETAIL }
                )
                Screen.DETAIL -> {
                    val id = detailCardId
                    if (id == null) {
                        // 没有目标卡片：回到首页（在副作用里改状态，不在组合过程中改）
                        LaunchedEffect(Unit) { screen = Screen.HOME }
                    } else {
                        DetailScreen(vm = vm, cardId = id, onBack = { screen = Screen.HOME })
                    }
                }
                Screen.RANK -> RankScreen(vm) { screen = Screen.HOME }
                Screen.MAIL -> MailSetupScreen(vm) { screen = Screen.HOME }
                Screen.LOGS -> LogScreen(vm) { screen = Screen.HOME }
                Screen.SETTINGS -> SettingsScreen(vm) { screen = Screen.HOME }
            }
        }
    }
}
