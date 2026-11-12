package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompilationOutcome
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.CompilerOptions

/** 编译器测试公共件：门面调用 + 规则断言 */
internal fun compileXml(
    xml: String,
    saveMode: Boolean = false,
    expectedProcessKey: String? = null,
): CompilationOutcome = BpmnCompiler.compile(xml, CompilerOptions(saveMode = saveMode, expectedProcessKey = expectedProcessKey))

internal fun CompilationOutcome.rules(): List<String> = issues.map { it.rule }

internal fun CompilationOutcome.hasRule(rule: String): Boolean = rule in rules()

internal fun CompilationOutcome.errorRules(): List<String> = issues.filter { it.level == CompileIssueLevel.ERROR }.map { it.rule }
