package com.peli.drawfloat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 태블릿을 껐다 켜거나 앱을 업데이트해도 플로팅이 켜져 있던 상태면 자동으로 다시 띄움 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (BuildConfig.IS_TABLE && Native.floatOn(c)) Native.startFloat(c)
    }
}
