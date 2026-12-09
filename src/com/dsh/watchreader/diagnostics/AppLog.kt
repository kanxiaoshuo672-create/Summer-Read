package com.dsh.watchreader.diagnostics

import android.util.Log

/**
 * 统一日志入口。
 *
 * 约束：
 * - 只记录模块、操作、异常类型和可安全展示的上下文；
 * - 不记录访问令牌、书籍正文、绝对路径或完整文件名；
 * - 协程取消属于控制流，不作为错误上报；
 * - [sink] 仅用于测试捕获日志，正常运行时为 null。
 *
 * 单元测试运行在 host JVM，`android.util.Log` 是未实现的桩；这里兜底到 stderr，
 * 不让日志基础设施反过来影响业务流程。
 */
internal object AppLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    @Volatile
    var sink: ((Level, String, String, Throwable?) -> Unit)? = null

    @JvmStatic
    fun d(tag: String, message: String) = write(Level.DEBUG, tag, message, null)

    @JvmStatic
    fun i(tag: String, message: String) = write(Level.INFO, tag, message, null)

    @JvmStatic
    @JvmOverloads
    fun w(tag: String, message: String, error: Throwable? = null) = write(Level.WARN, tag, message, error)

    @JvmStatic
    @JvmOverloads
    fun e(tag: String, message: String, error: Throwable? = null) = write(Level.ERROR, tag, message, error)

    /** 异常类型 + 简短原因；调用方必须保证 message 不含隐私。 */
    @JvmStatic
    fun describe(error: Throwable): String {
        val message = error.message?.replace('\n', ' ')?.take(160).orEmpty()
        return if (message.isEmpty()) error.javaClass.simpleName else "${error.javaClass.simpleName}: $message"
    }

    /** 只记录异常类型，用于文件/路径相关故障。 */
    @JvmStatic
    fun errorClass(error: Throwable): String = error.javaClass.simpleName

    private fun write(level: Level, tag: String, message: String, error: Throwable?) {
        val custom = sink
        if (custom != null) {
            try {
                custom(level, tag, message, error)
            } catch (_: Throwable) {
                // 日志失败不能影响业务路径。
            }
            return
        }
        val fullTag = "SR/$tag"
        val line = if (error == null) message else "$message (${describe(error)})"
        try {
            when (level) {
                Level.DEBUG -> Log.d(fullTag, line)
                Level.INFO -> Log.i(fullTag, line)
                Level.WARN -> Log.w(fullTag, line, error)
                Level.ERROR -> Log.e(fullTag, line, error)
            }
        } catch (_: Throwable) {
            System.err.println("$fullTag ${level.name} $line")
        }
    }
}
