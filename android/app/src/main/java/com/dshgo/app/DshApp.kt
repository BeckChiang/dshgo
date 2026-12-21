package com.dshgo.app

import android.app.Application

/**
 * 装上全局崩溃钩子。
 *
 * 只做一件事：记录。记录完仍然交还给系统默认处理器，**不吞异常**——
 * 吞掉会让 app 卡在半死状态，比直接闪退更难排查。
 */
class DshApp : Application() {

    override fun onCreate() {
        super.onCreate()

        // 进程无论因何启动（打开 App、桌面广播、闹钟唤醒）都确保小组件兜底闹钟已登记；
        // 没有小组件时内部会取消，不留空转唤醒。
        com.dshgo.app.notify.WidgetRefreshScheduler.ensureScheduled(this)

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            CrashLog.record(applicationContext, thread, error)
            previous?.uncaughtException(thread, error)
        }
    }
}
