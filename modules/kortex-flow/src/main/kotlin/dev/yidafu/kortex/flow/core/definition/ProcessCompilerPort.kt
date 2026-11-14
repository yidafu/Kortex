package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr

/**
 * 发布期编译端口（FL9 / 流程引擎核心设计 §2.4 两段式）：BPMN XML → IR 编译 + V1–V5 子集校验。
 *
 * - 实现落独立 Gradle 模块 `kortex-flow-compiler`（parser + IR 编译器），app 装配——
 *   本模块（内核 / 发布路径）零 parser 依赖（依赖审计双断言，§2.11）；
 * - 发布档零 ERROR 才携 IR 与 irHash（"V1–V6 全绿才落 ir_json"）；编译失败 = issues 明细，
 *   发布路径映射 42271；保存档（草稿）规则级 issue 降 WARNING（承原仓 C-03 双档口径）；
 * - V2 绑定引用 / V3 参与者与规则引用的跨域目录三态校验不属编译器（发布管线随表单 / 分派 /
 *   SLA 域目录端口另行装配），本端口只承载编译器本地可判定的检查面。
 */
fun interface ProcessCompilerPort {
    /** @param bpmnXml BPMN 2.0 XML 原文（bpmn-js 画布原生产物；DOCTYPE / 外部实体禁收） */
    fun compile(
        bpmnXml: String,
        options: CompilerOptions,
    ): CompilationOutcome
}

/** 编译选项 */
data class CompilerOptions(
    /**
     * 保存档（草稿校验-only）：V1/V4/V5/SUBSET 等规则级 issue 降 WARNING；
     * PARSE（XML 不可解析 / DOCTYPE 拒收）恒 ERROR。发布档缺省 false。
     */
    val saveMode: Boolean = false,
    /** 期望流程键（发布路径传 defKey；与 process@id 不一致 → V1 ERROR——部署后按 key 查回为空防线） */
    val expectedProcessKey: String? = null,
)

/** 编译诊断级别（发布 ERROR / 保存 WARNING 双档） */
enum class CompileIssueLevel { ERROR, WARNING }

/** 编译诊断（规则锚 = "V1-…" / "V4-…" 家族 + PARSE/SUBSET 前置阶段；发布路径全 ERROR → 42271 + issues） */
data class CompileIssue(
    val rule: String,
    val level: CompileIssueLevel,
    val elementId: String? = null,
    val message: String,
)

/** 编译产物：零 ERROR 才携 [ir] 与 [irHash]（确定性——同 XML + 同编译器版本 → 同 hash） */
data class CompilationOutcome(
    val ir: ProcessIr?,
    val irHash: String?,
    val issues: List<CompileIssue>,
    /** 编译器版本（kx_process_version.compiler_version 权威源——实现自报，缺省空串兼容旧 fake） */
    val compilerVersion: String = "",
) {
    /** 编译成功 = 无 ERROR（WARNING 不阻断） */
    val success: Boolean get() = ir != null
}
