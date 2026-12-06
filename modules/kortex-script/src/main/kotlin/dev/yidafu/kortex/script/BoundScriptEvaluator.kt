package dev.yidafu.kortex.script

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.ObjectBindingScope
import com.dokar.quickjs.binding.define
import dev.yidafu.kortex.common.json.KJson
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.springframework.stereotype.Component

/*
 * QuickJS 求值底座（表单域核心设计 §4.3-24 / §4.13.2 互操作三契约；行为基线 = 原仓
 * BoundScriptEvaluator 载体 B 形态）：每求值一独立运行时（1.0.15 并发创建 NPE 坑——创建/关闭期
 * Mutex 串行化，求值本身并行）；同运行时内先执行顶层脚本再调入口函数（顶层状态每求值重建）。
 * 表单三键（evaluate 入口）与写接管脚本（buildWriteData 入口）共用本底座。
 */

@Component
class BoundScriptEvaluator(
    private val registry: ScriptFunctionRegistry,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val creationLock = Mutex()

    /**
     * 保存/发布期编译校验：通过返回 null；失败返回可直接进校验清单的错误文案。
     * 校验三项：体积上限、入口为函数、两次独立试算结果一致（禁系统时钟/随机数——确定性红线）。
     */
    fun compile(
        script: String,
        entryFunction: String = DEFAULT_ENTRY,
        limits: ScriptLimits = ScriptLimits.DEFAULT,
    ): String? =
        try {
            compileChecked(script, entryFunction, limits)
            null
        } catch (ex: Exception) {
            // 非即失败信号；quickjs-kt 异常 message 恒非空（栈迹并入）——String.valueOf 兜 null 零分支
            "" + ex.message
        }

    /**
     * 求值（ctx 扁平面 + payload JSON 通道 + 宿主函数命名空间 + KxError 预注入）：
     * 入口返回 undefined/null → Kotlin null；number → Double（契约①权威载体）。
     */
    fun evaluate(
        script: String,
        entryFunction: String = DEFAULT_ENTRY,
        variables: Map<String, Any?> = emptyMap(),
        limits: ScriptLimits = ScriptLimits.DEFAULT,
    ): Any? =
        try {
            runBlocking(dispatcher) {
                withRuntime(limits.timeoutMillis, limits.memoryLimitBytes) { js ->
                    bindContext(js, variables)
                    bindHostFunctions(js)
                    js.evaluate<Any?>(program(script, entryFunction))
                }
            }
        } catch (ex: QuickJsInterruptedException) {
            throw ScriptEvaluationException("脚本求值超时（${limits.timeoutMillis}ms）", ex)
        } catch (ex: QuickJsException) {
            // KX-ERR 前缀 → 结构化拒绝还原；否则求值失败（含 KX-HOST-ERR 保底透出）
            val message = "" + ex.message
            val marker = message.indexOf(KX_ERR_PREFIX)
            if (marker >= 0) {
                // 先截到行首（QuickJS 未捕获错误的 message 附带栈迹，栈内 main.js:8:45 会污染冒号拆分）
                val head = message.substring(marker + KX_ERR_PREFIX.length).substringBefore('\n').trimEnd()
                val parts = head.split(':', limit = 2)
                throw ScriptRejectException(parts.first(), if (parts.size > 1) parts[1].trim() else "")
            }
            throw ScriptEvaluationException("脚本求值失败：$message", ex)
        } catch (ex: Exception) {
            // 宿主函数异常原样穿透（quickjs-kt 绑定异常不包装——脚本未捕获时直达此处）：统一归口求值失败
            throw ScriptEvaluationException("脚本求值失败：${ex.message}", ex)
        }

    // ---------------------------------------------------------------- 编译与探针

    private fun compileChecked(
        script: String,
        entryFunction: String,
        limits: ScriptLimits,
    ) {
        val byteSize = script.toByteArray(Charsets.UTF_8).size
        if (byteSize > limits.scriptMaxBytes) {
            throw ScriptEvaluationException("脚本体积超上限：$byteSize > ${limits.scriptMaxBytes} 字节")
        }
        val first = probeOnce(script, entryFunction, limits)
        val second = probeOnce(script, entryFunction, limits)
        if (first != second) {
            throw ScriptEvaluationException(
                "脚本不可复现：两次独立试算结果不一致（禁系统时钟/随机数——请只保留 $entryFunction 声明与常量）",
            )
        }
    }

    /** 单次探针：编译期预算执行 + 入口形态检查 + 结果串化（跨运行时比对确定性） */
    private fun probeOnce(
        script: String,
        entryFunction: String,
        limits: ScriptLimits,
    ): String =
        runBlocking(dispatcher) {
            withRuntime(ScriptLimits.COMPILE_TIMEOUT_MILLIS, limits.memoryLimitBytes) { js ->
                bindContext(js, emptyMap())
                bindHostFunctions(js)
                js.evaluate<String>(probeProgram(script, entryFunction))
            }
        }.let { probe ->
            if (probe.startsWith(PROBE_OK_PREFIX)) {
                probe
            } else {
                val kind = probe.substringAfter("\"k\":\"").substringBefore('"')
                throw ScriptEvaluationException(
                    "脚本入口缺失：须定义 function $entryFunction(ctx){ ... }（实际 typeof $entryFunction = $kind）",
                )
            }
        }

    // ---------------------------------------------------------------- 运行时

    /** 创建/关闭期各自串行（Mutex 非重入：不得在持锁区段内再取运行时） */
    private suspend fun <T> withRuntime(
        timeoutMillis: Long,
        memoryLimitBytes: Long,
        block: suspend (QuickJs) -> T,
    ): T {
        val js = createRuntime()
        return try {
            js.memoryLimit = memoryLimitBytes
            js.evaluationTimeoutMillis = timeoutMillis
            block(js)
        } finally {
            closeQuietly(js)
        }
    }

    internal suspend fun createRuntime(): QuickJs = creationLock.withLock { QuickJs.create(jobDispatcher = dispatcher) }

    /** 关停（幂等——重复关停安全，quickjs-kt 1.0.15 实证）；创建/关闭期串行化 */
    internal suspend fun closeQuietly(js: QuickJs) {
        creationLock.withLock { js.close() }
    }

    // ---------------------------------------------------------------- 绑定面

    /** ctx 扁平面 + payload JSON 通道（null 属性不注入——B3 继承：getter 返回 null → JNI NPE） */
    private fun bindContext(
        js: QuickJs,
        variables: Map<String, Any?>,
    ) {
        val payload = payloadJson(variables)
        js.define("ctx") {
            for ((key, value) in variables) {
                if (key == PAYLOAD_KEY) continue
                val literal = jsLiteral(value) ?: continue
                property(key) { getter { literal } }
            }
            property(PAYLOAD_KEY) { getter { payload } }
        }
    }

    /** 宿主函数命名空间（E17 启用集；未注册名脚本侧调用即 TypeError——不做静默兜底） */
    private fun bindHostFunctions(js: QuickJs) {
        registry
            .functions()
            .groupBy { it.namespace.ifBlank { ScriptFunction.DEFAULT_NAMESPACE } }
            .forEach { (namespace, group) -> js.define(namespace) { bindFunctions(this, group) } }
    }

    private fun bindFunctions(
        scope: ObjectBindingScope,
        group: List<ScriptFunction>,
    ) {
        group.forEach { fn ->
            scope.function(fn.name, FunctionBinding { args -> hostValue(fn, args.toList()) })
        }
    }

    /** 宿主出参 → JS 值（契约①）；宿主异常 → KX-HOST-ERR 前缀透传脚本侧可 try/catch（契约②） */
    private fun hostValue(
        fn: ScriptFunction,
        args: List<Any?>,
    ): Any? =
        try {
            when (val result = fn.fn(args)) {
                is HostResult.Num -> result.value
                is HostResult.Text -> result.value
                is HostResult.Flag -> result.value
                is HostResult.Json -> result.text
                HostResult.Null -> null
            }
        } catch (ex: Exception) {
            throw IllegalStateException("KX-HOST-ERR:${ex.message}", ex)
        }

    /** Kotlin→JS 字面量（契约①）：BigDecimal/BigInteger 降 Double；集合/Map = JSON 文本；Instant 缺席由调用方预转 ISO 文本 */
    private fun jsLiteral(value: Any?): Any? =
        when (value) {
            null -> null
            is BigDecimal -> value.toDouble()
            is BigInteger -> value.toDouble()
            is Boolean, is String, is Int, is Long, is Double, is Float -> value
            is Map<*, *> -> payloadJsonOf(value.entries.associate { it.key.toString() to it.value })
            is Collection<*> -> jsonArrayText(value.toList())
            is Array<*> -> jsonArrayText(value.toList())
            else -> value.toString()
        }

    private fun payloadJson(variables: Map<String, Any?>): String = payloadJsonOf(variables)

    private fun payloadJsonOf(variables: Map<String, Any?>): String {
        val obj =
            kotlinx.serialization.json.buildJsonObject {
                variables.forEach { (key, value) -> jsonLiteral(value)?.let { put(key, it) } }
            }
        return KJson.default.encodeToString(
            kotlinx.serialization.json.JsonObject
                .serializer(),
            obj,
        )
    }

    private fun jsonArrayText(values: List<Any?>): String {
        val arr = kotlinx.serialization.json.buildJsonArray { values.forEach { v -> jsonLiteral(v)?.let { add(it) } } }
        return KJson.default.encodeToString(
            kotlinx.serialization.json.JsonArray
                .serializer(),
            arr,
        )
    }

    /** 任意值 → JsonElement（null 缺席；集合/Map 递归——payload/数组通道唯一过界形态） */
    private fun jsonLiteral(value: Any?): kotlinx.serialization.json.JsonElement? =
        when (val v = value) {
            null -> {
                null
            }

            is String -> {
                kotlinx.serialization.json.JsonPrimitive(v)
            }

            is Boolean -> {
                kotlinx.serialization.json.JsonPrimitive(v)
            }

            is Int -> {
                kotlinx.serialization.json.JsonPrimitive(v)
            }

            is Long -> {
                kotlinx.serialization.json.JsonPrimitive(v)
            }

            is Double -> {
                kotlinx.serialization.json.JsonPrimitive(v)
            }

            is Float -> {
                kotlinx.serialization.json.JsonPrimitive(v.toDouble())
            }

            is BigDecimal -> {
                kotlinx.serialization.json.JsonPrimitive(v.toDouble())
            }

            is BigInteger -> {
                kotlinx.serialization.json.JsonPrimitive(v.toDouble())
            }

            is Map<*, *> -> {
                kotlinx.serialization.json.buildJsonObject {
                    v.entries.forEach { (k, vv) ->
                        jsonLiteral(vv)?.let { put(k.toString(), it) }
                    }
                }
            }

            is Collection<*> -> {
                kotlinx.serialization.json.buildJsonArray { v.forEach { vv -> jsonLiteral(vv)?.let { add(it) } } }
            }

            is Array<*> -> {
                kotlinx.serialization.json.buildJsonArray { v.forEach { vv -> jsonLiteral(vv)?.let { add(it) } } }
            }

            else -> {
                kotlinx.serialization.json.JsonPrimitive(v.toString())
            }
        }

    // ---------------------------------------------------------------- 异常通道

    companion object {
        const val DEFAULT_ENTRY = "evaluate"

        /** 保留键（ctx 内变量不得重名：payload 是原始 JSON 文本通道） */
        const val PAYLOAD_KEY = "payload"

        const val KX_ERR_PREFIX = "KX-ERR:"

        /** 探针结果前缀（入口形态位） */
        const val PROBE_OK_PREFIX = "{\"k\":\"function\""

        /**
         * 平台预注入（prelude，随运行时装配、不进快照资产）：KxError 构造器把结构化字段编码进
         * message 前缀（messageKey 为 i18n 键不含冒号；detail 允许任意文本）。
         * KxError 须为原生 Error 子类（class extends）——非原生对象跨 JNI 会被包成 JsObject 宿主
         * 包装、message 丢失（quickjs-kt 1.0.15 实证）；原生 Error 子类的 message 逐字透传。
         */
        val PRELUDE =
            """class KxError extends Error {
              |  constructor(messageKey, detail) {
              |    super('KX-ERR:' + (messageKey || '') + ':' + (detail || ''));
              |    this.name = 'KxError';
              |  }
              |}
            """.trimMargin()

        private fun program(
            script: String,
            entryFunction: String,
        ): String = "$PRELUDE\n$script\n;(typeof $entryFunction === 'function') ? $entryFunction(ctx) : undefined"

        private fun probeProgram(
            script: String,
            entryFunction: String,
        ): String =
            "$PRELUDE\n$script\n;JSON.stringify({ k: typeof $entryFunction, r: " +
                "(typeof $entryFunction === 'function') ? $entryFunction(ctx) : null })"
    }
}
