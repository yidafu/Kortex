package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.port.ScriptEvaluator
import dev.yidafu.kortex.design.modeling.form.core.spec.FormScriptKeys
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import java.time.Instant
import org.springframework.stereotype.Component

/*
 * #9 脚本三键编译 + 零值试算；旧表达式键残留拦截（促改写不自动翻译）——行为对齐原仓 checkScripts：
 * 样例值按 dataType（integer/decimal/money→1、boolean→true、date/datetime→ISO 常量、其余 "sample"）
 * + initiator/now；试算异常即 issue（返回值丢弃仅验形态）。
 */

@Component
class Check09Scripts(
    private val scripts: ScriptEvaluator,
) : FormPublishCheck {
    override val order: Int = 9

    override fun check(ctx: PublishContext): List<PublishIssueValue> = ctx.rows.flatMap(::issuesOf)

    private fun issuesOf(row: FormFieldRow): List<PublishIssueValue> {
        val ext = row.extJson ?: return emptyList()
        val legacy = FormScriptKeys.legacyKeyOf(ext)
        if (legacy != null) {
            return listOf(
                PublishIssueValue.error(
                    "9",
                    "表达式键已退役（$legacy）：${row.fieldKey}——请改写为 function evaluate(ctx){ ... } 脚本并迁到 " +
                        FormScriptKeys.ALL.joinToString("/"),
                    row.fieldKey,
                ),
            )
        }
        return FormScriptKeys.ALL.flatMap { key ->
            val script = FormScriptKeys.scriptOf(ext, key) ?: return@flatMap emptyList()
            trialOf(row, key, script)
        }
    }

    private fun trialOf(
        row: FormFieldRow,
        key: String,
        script: String,
    ): List<PublishIssueValue> {
        val error =
            scripts.compile(script)
                ?: try {
                    scripts.evaluate(script, trialContextOf(row))?.let { null } // 形态校验：返回值丢弃
                } catch (ex: Exception) {
                    ex.message
                }
        if (error == null) return emptyList()
        return listOf(
            PublishIssueValue.error(
                "9",
                "脚本试算失败（$key）：${truncate(script)}（${row.fieldKey}）—— $error",
                row.fieldKey,
            ),
        )
    }

    private fun trialContextOf(row: FormFieldRow): Map<String, Any?> =
        mapOf(
            row.fieldKey to sampleByType(row.dataType),
            "initiator" to "publish-check",
            "now" to Instant.now().toString(),
        )

    internal fun sampleByType(dataType: String): Any = samples[dataType] ?: "sample"

    internal fun truncate(script: String): String = if (script.length > 64) script.take(64) + "…" else script

    private val sampleIso = "2026-01-01T00:00:00Z"

    private val samples: Map<String, Any> =
        mapOf(
            "integer" to 1,
            "decimal" to 1,
            "money" to 1,
            "boolean" to true,
            "date" to sampleIso,
            "datetime" to sampleIso,
        )
}
