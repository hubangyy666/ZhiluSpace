package com.zhilu.space.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhilu.space.ui.theme.Forest
import com.zhilu.space.ui.theme.Mint
import com.zhilu.space.ui.theme.Muted
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.zhilu.space.ui.home.HomeScreen
import com.zhilu.space.ui.offline.OfflineScreen
import com.zhilu.space.ui.player.PlayerScreen
import com.zhilu.space.ui.search.SearchScreen
import com.zhilu.space.ui.study.StudyScreen
import com.zhilu.space.ui.upload.UploadScreen

/**
 * 【阅读顺序 #3】导航图：5 个底部 Tab + 1 个播放页。
 *
 * 播放页路由 player/{videoId}?startMs={startMs}：
 *   startMs 是可选参数 —— 首页点进来从 0 开始；搜索结果点进来从命中的时间点开始（字幕/笔记跳转）。
 */
object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val UPLOAD = "upload"
    const val OFFLINE = "offline"
    const val STUDY = "study"
    const val PLAYER = "player/{videoId}?startMs={startMs}"

    fun player(videoId: String, startMs: Long = 0L) = "player/$videoId?startMs=$startMs"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.HOME, "首页", Icons.Filled.Home),
    Tab(Routes.SEARCH, "检索", Icons.Filled.Search),
    Tab(Routes.UPLOAD, "发布", Icons.Filled.CloudUpload),
    Tab(Routes.OFFLINE, "离线", Icons.Filled.DownloadForOffline),
    Tab(Routes.STUDY, "学习", Icons.Filled.CalendarMonth),
)

@Composable
fun AppNavHost() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val showBottomBar = tabs.any { it.route == currentRoute }
    val openPlayer: (String, Long) -> Unit = { id, ms -> nav.navigate(Routes.player(id, ms)) }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                Surface(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), shape = RoundedCornerShape(26.dp), color = Color.White, shadowElevation = 4.dp) {
                NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                nav.navigate(tab.route) {
                                    // 标准底部导航写法：回到起点、保存/恢复各 Tab 状态、避免重复入栈
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label, modifier = Modifier.size(22.dp)) },
                            label = { Text(tab.label, fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Forest, selectedTextColor = Forest,
                                indicatorColor = Mint, unselectedIconColor = Muted, unselectedTextColor = Muted),
                        )
                    }
                }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = Routes.HOME, modifier = Modifier.padding(padding)) {
            composable(Routes.HOME) { HomeScreen(onOpenVideo = { openPlayer(it, 0L) }, onSearch = { nav.navigate(Routes.SEARCH) { launchSingleTop = true } }) }
            composable(Routes.SEARCH) { SearchScreen(onOpenAt = openPlayer) }
            composable(Routes.UPLOAD) { UploadScreen() }
            composable(Routes.OFFLINE) { OfflineScreen(onPlay = { openPlayer(it, 0L) }, onExplore = { nav.navigate(Routes.HOME) { launchSingleTop = true; popUpTo(nav.graph.findStartDestination().id) { saveState = true }; restoreState = true } }) }
            composable(Routes.STUDY) { StudyScreen() }
            composable(
                Routes.PLAYER,
                arguments = listOf(
                    navArgument("videoId") { type = NavType.StringType },
                    navArgument("startMs") { type = NavType.LongType; defaultValue = 0L },
                ),
            ) {
                PlayerScreen(onBack = { nav.popBackStack() })
            }
        }
    }
}
