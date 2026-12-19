package com.selfclick.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            OverlayService.ACTION_STOP -> Engine.stop("已停止")
            OverlayService.ACTION_HIDE -> OverlayService.hide(context)
            OverlayService.ACTION_SHOW -> OverlayService.show(context)
        }
    }
}
