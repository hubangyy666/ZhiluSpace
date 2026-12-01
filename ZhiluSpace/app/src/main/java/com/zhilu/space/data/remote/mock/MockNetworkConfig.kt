package com.zhilu.space.data.remote.mock

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 弱网模拟开关（首页右上角的 Switch 控制）。
 *
 * 打开后 MockServerInterceptor 会：
 *  - 增加 600~2000ms 随机延迟；
 *  - 35% 概率请求失败，其中一半是"请求没到服务端"，一半是"服务端处理了但响应丢了"。
 *    后一种最考验客户端：本地回滚了，但服务端其实成功了 → 需要靠幂等键 + 刷新对账来收敛。
 */
object MockNetworkConfig {
    private val _weakNetwork = MutableStateFlow(false)
    val weakNetwork: StateFlow<Boolean> = _weakNetwork

    fun setWeakNetwork(enabled: Boolean) {
        _weakNetwork.value = enabled
    }

    const val FAILURE_RATE_WEAK = 0.35
}
