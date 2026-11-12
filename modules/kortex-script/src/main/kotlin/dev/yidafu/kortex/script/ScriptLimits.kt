package dev.yidafu.kortex.script

/*
 * 求值限额护栏（行为对齐原仓 ②栈 ScriptLimits：缺省 100ms/32MB/64KB，上界 60s/256MB/1MB；
 * 与 D8 记录级会话限额并列不合并——护栏常量同源）。编译期预算与单次求值超时解耦
 * （1ms 求值上限的脚本同样需要能完成编译）。
 */

class ScriptLimits(
    val timeoutMillis: Long,
    val memoryLimitBytes: Long,
    val scriptMaxBytes: Long,
) {
    init {
        require(timeoutMillis in 1..MAX_TIMEOUT_MILLIS) { "timeoutMillis 须在 1..$MAX_TIMEOUT_MILLIS：$timeoutMillis" }
        require(memoryLimitBytes >= MIN_MEMORY_LIMIT_BYTES && memoryLimitBytes <= MAX_MEMORY_LIMIT_BYTES) {
            "memoryLimitBytes 须在 $MIN_MEMORY_LIMIT_BYTES..$MAX_MEMORY_LIMIT_BYTES：$memoryLimitBytes"
        }
        require(scriptMaxBytes in 1..MAX_SCRIPT_BYTES) { "scriptMaxBytes 须在 1..$MAX_SCRIPT_BYTES：$scriptMaxBytes" }
    }

    companion object {
        const val MAX_TIMEOUT_MILLIS = 60_000L
        const val MIN_MEMORY_LIMIT_BYTES = 1024L * 1024 // 1MB 下界
        const val MAX_MEMORY_LIMIT_BYTES = 256L * 1024 * 1024
        const val MAX_SCRIPT_BYTES = 1024L * 1024

        /** 编译期预算：与单次求值超时解耦（原仓三处同值口径） */
        const val COMPILE_TIMEOUT_MILLIS = 5_000L

        val DEFAULT = ScriptLimits(timeoutMillis = 100, memoryLimitBytes = 32L * 1024 * 1024, scriptMaxBytes = 64L * 1024)
    }
}
