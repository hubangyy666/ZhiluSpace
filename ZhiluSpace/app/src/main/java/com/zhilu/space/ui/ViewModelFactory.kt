package com.zhilu.space.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.zhilu.space.ZhiluApp
import com.zhilu.space.di.AppContainer

/**
 * 创建 ViewModel 的小工具：从 Application 拿到 AppContainer，交给调用方组装依赖。
 *
 * 用法：val vm = appViewModel { c -> SearchViewModel(c.searchRepository) }
 * 需要导航参数时，在 lambda 里调用 createSavedStateHandle()（CreationExtras 的扩展函数），
 * 它会自动带上 NavBackStackEntry 的 arguments（例如 videoId、startMs）。
 */
@Composable
inline fun <reified VM : ViewModel> appViewModel(
    crossinline create: CreationExtras.(AppContainer) -> VM,
): VM {
    val container = (LocalContext.current.applicationContext as ZhiluApp).container
    return viewModel(factory = viewModelFactory { initializer { create(container) } })
}
