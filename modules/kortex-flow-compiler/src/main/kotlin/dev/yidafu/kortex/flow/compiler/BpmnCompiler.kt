package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompilationOutcome
import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.CompilerOptions
import dev.yidafu.kortex.flow.core.definition.ProcessCompilerPort

/**
 * BPMN 2.0 XML → IR 编译器门面（FL9；§2.4 两段式编排：解析 → 值域映射 → 规则校验 → 确定性 hash）。
 *
 * - 零 ERROR 才携 IR 与 irHash（"V1–V6 全绿才落 ir_json"）；发布路径把 ERROR 映射 42271 + issues；
 * - 保存档（saveMode = true）：规则级 issue（V1/V4/V5/SUBSET…）降 WARNING——承原仓 C-03
 *   「保存告警级 / 发布错误级」双档；PARSE_* 恒 ERROR（不可解析的草稿无从保存）；
 * - V2/V3 跨域目录三态校验不在本端口（发布管线随表单 / 分派 / SLA 目录端口装配）；
 * - 无状态线程安全；app 装配为 [ProcessCompilerPort] bean（内核模块零 parser 依赖）。
 */
object BpmnCompiler : ProcessCompilerPort {
    /** 编译器版本（随 kx_process_version.compiler_version 记录；变更须重验 golden 语料）——1.1.0 = T1 serviceTask 词汇收编 */
    const val COMPILER_VERSION: String = "1.1.0"

    override fun compile(
        bpmnXml: String,
        options: CompilerOptions,
    ): CompilationOutcome {
        val parse = BpmnParser.parse(bpmnXml)
        val parsed =
            parse.process
                ?: return CompilationOutcome(null, null, leveled(parse.issues, options), COMPILER_VERSION)
        val emissionIssues = mutableListOf<CompileIssue>()
        val ir = IrEmitter.emit(parsed, emissionIssues)
        val validationIssues = BpmnValidator.validate(parsed, options.expectedProcessKey)
        val issues = leveled(parse.issues + emissionIssues + validationIssues, options)
        return if (issues.any { it.level == CompileIssueLevel.ERROR }) {
            CompilationOutcome(null, null, issues, COMPILER_VERSION)
        } else {
            CompilationOutcome(ir, IrHasher.hash(ir), issues, COMPILER_VERSION)
        }
    }

    /** 级别档单点：保存档规则级降 WARNING；PARSE_*（不可解析）恒 ERROR */
    private fun leveled(
        raw: List<CompileIssue>,
        options: CompilerOptions,
    ): List<CompileIssue> =
        raw.map { item ->
            if (options.saveMode && !item.rule.startsWith(PARSE_PREFIX)) {
                item.copy(level = CompileIssueLevel.WARNING)
            } else {
                item
            }
        }

    private const val PARSE_PREFIX = "PARSE"
}
