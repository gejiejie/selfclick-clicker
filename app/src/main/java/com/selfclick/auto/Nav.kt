package com.selfclick.auto

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 跨界面的一次性跳转请求。
 * 悬浮面板里的动作行点「改」时，面板自己没有编辑能力（那是 Compose 的底部弹窗），
 * 就往这里塞一个动作 id，主界面拿到后直接把编辑弹窗打开。
 */
object Nav {
    val pendingEdit = MutableStateFlow<String?>(null)

    fun editAction(id: String) {
        pendingEdit.value = id
    }

    fun takePending(): String? {
        val v = pendingEdit.value
        if (v != null) pendingEdit.value = null
        return v
    }
}

/** 面板里点一行要去主界面改参数，统一从这里拉起，避免两处写 intent */
object OpenApp {
    fun forEdit(id: String) {
        Nav.editAction(id)
        runCatching {
            U.ctx.startActivity(
                android.content.Intent(U.ctx, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
