package dev.yidafu.kortex.script

import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import java.util.Objects
import org.springframework.stereotype.Component

/*
 * E17 宿主函数注册面（注册期校验——启动 fail-fast）：
 * Spring bean 收集 ScriptFunctionContributor → 函数面校验（JS 标识符/保留键/命名空间缺省/arity）→
 * SpiRegistry 按**贡献方**整体登记（Plugin 来源贡献方随插件启停守卫整体过滤，归因不散）；
 * 注册键 = 贡献方类名 kebab 归一（SpiRegistry 键格式 = 小写字母/数字/连字符，`.`/`_` → `-`）。
 */

@Component
class ScriptFunctionRegistry(
    private val spiRegistry: SpiRegistry,
    contributors: List<ScriptFunctionContributor>,
) {
    init {
        val seenKeys = HashSet<String>()
        contributors.forEach { contributor ->
            contributor.functions().forEach { fn ->
                validate(fn)
                val composite = "${fn.namespace.ifBlank { ScriptFunction.DEFAULT_NAMESPACE }}.${fn.name}"
                check(seenKeys.add(composite)) { "宿主函数重复注册（跨贡献方同名拒绝）：$composite" }
            }
            spiRegistry.register(SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR, keyOf(contributor), contributor)
        }
    }

    /** 启用贡献方的函数全集（求值上下文装配点消费；实现不进发布快照——引用集校验用 [functionNames]） */
    fun functions(): List<ScriptFunction> =
        spiRegistry
            .lookup(SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR)
            .mapNotNull { it.implementation as? ScriptFunctionContributor }
            .flatMap { it.functions() }

    /** 已注册函数全名集合（"namespace.name"——发布校验脚本引用集比对用） */
    fun functionNames(): Set<String> = functions().map { "${it.namespace.ifBlank { ScriptFunction.DEFAULT_NAMESPACE }}.${it.name}" }.toSet()

    /** 注册期校验（契约⑥）：JS 标识符名 / 保留键 / 命名空间缺省 / arity ≥ 0 / 命名空间+名重复 */
    private fun validate(fn: ScriptFunction) {
        val namespace = fn.namespace.ifBlank { ScriptFunction.DEFAULT_NAMESPACE }
        require(fn.name.matches(JS_IDENTIFIER)) { "宿主函数名须为 JS 标识符：${fn.name}" }
        require(namespace.matches(JS_IDENTIFIER)) { "宿主函数命名空间须为 JS 标识符：$namespace" }
        require(namespace !in RESERVED_KEYS) { "宿主函数命名空间为保留键（$RESERVED_KEYS）：$namespace" }
        require(fn.name !in RESERVED_KEYS) { "宿主函数名为保留键（$RESERVED_KEYS）：${fn.name}" }
        require(fn.arity >= 0) { "宿主函数 arity 须 ≥ 0：$namespace.${fn.name}" }
    }

    private fun keyOf(contributor: ScriptFunctionContributor): String {
        // requireNonNull（JDK 零分支）：贡献方须为具名类（SAM lambda 类名非空——JVM 匿名类 simpleName 为空串也不入此径）
        // requireNonNull 显式类型实参（A2 批同款零分支形态）；SAM lambda 类名恒非空——JVM 匿名类 simpleName 为空串亦不入此径
        val raw = Objects.requireNonNull<String>(contributor::class.simpleName, "贡献方须为具名类")
        val kebab = raw.replace('_', '-').replace("([a-z0-9])([A-Z])".toRegex(), "$1-$2").lowercase()
        return kebab.map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").take(64)
    }

    companion object {
        /** JS 标识符（宽松面：$ 允许——宿主命名约定仍走评审） */
        val JS_IDENTIFIER = Regex("^[a-zA-Z_$][a-zA-Z0-9_$]*$")

        /**
         * 保留键（契约⑥）：ctx 求值上下文 / payload JSON 通道 + JS 原型链与内建成员危险键
         * （namespace 与 name 双面禁占）。2026-11-15 审查批次 3 补后者：宿主函数若命名成
         * `__proto__` / `constructor` 等，会在 `js.define(namespace)` 装配时污染命名空间对象或
         * 遮蔽内建成员，脚本侧可借此越出「已注册函数白名单」。全集由
         * `ScriptFunctionAllowlistGuardTest` 的离线黄金向量冻结，增删都须显式评审。
         */
        val RESERVED_KEYS =
            setOf(
                "ctx",
                "payload",
                "__proto__",
                "constructor",
                "prototype",
                "__defineGetter__",
                "__defineSetter__",
                "hasOwnProperty",
                "toString",
                "valueOf",
            )
    }
}
