package dev.yidafu.kortex.design.modeling.form.core.spec

import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 键/标记规格谓词族全分支（草稿保存与发布 #1/#7/#10 双闸同源） */

class FieldKeySpecsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun cmd(
            key: String,
            dataType: String = "string",
            parent: String? = null,
            semanticRole: String? = null,
            extJson: JsonElement? = null,
        ): FieldSaveCmd =
            FieldSaveCmd(key, parent, key, dataType, "input", false, false, false, null, true, semanticRole, "NONE", 0, null, extJson)

        fun row(
            key: String,
            dataType: String = "string",
        ): FormFieldRow =
            FormFieldRow(
                1L,
                "f",
                key,
                null,
                key,
                dataType,
                "input",
                false,
                false,
                false,
                null,
                true,
                null,
                "NONE",
                0,
                null,
                false,
                null,
                0,
                "t",
                OffsetDateTime.now(),
                "t",
                OffsetDateTime.now(),
            )

        fun messages(cmds: List<FieldSaveCmd>) = FieldKeySpecs.keyIssues(cmds).map { it.message }
        test("合法键集零 issue") {
            (
                FieldKeySpecs
                    .keyIssues(
                        listOf(
                            cmd("name"),
                            cmd("order_no"),
                            cmd("items", dataType = "subtable"),
                            cmd("items.qty", dataType = "decimal", parent = "items"),
                        ),
                    ).isEmpty()
            ) shouldBe true
        }
        test("段级正则与路径上限") {
            (messages(listOf(cmd("BadKey"))).single().contains("不合法")) shouldBe true
            (messages(listOf(cmd("a".repeat(65)))).single().contains("不合法")) shouldBe true
            val long = ("a".repeat(64) + ".").repeat(3) + "a".repeat(4)
            (messages(listOf(cmd(long))).single().contains("超上限")) shouldBe true
        }
        test("行内重复") {
            (messages(listOf(cmd("dup"), cmd("dup"))).count { it.contains("重复") }) shouldBe (1)
        }
        test("保留字末段拒绝") {
            (messages(listOf(cmd("case"))).single().contains("保留字")) shouldBe true
        }
        test("平台前缀拒绝") {
            (messages(listOf(cmd("kx_id"))).single().contains("平台保留前缀")) shouldBe true
        }
        test("子表列父存在性与挂载约束") {
            (messages(listOf(cmd("items.qty", parent = "missing"))).any { it.contains("父字段不存在") }) shouldBe true
            (messages(listOf(cmd("parent_f"), cmd("parent_f.child", parent = "parent_f"))).any { it.contains("仅子表字段可挂子列") }) shouldBe true
        }
        test("截止标记规约") {
            (FieldKeySpecs.deadlineIssues(listOf(cmd("dl", dataType = "string", semanticRole = "deadline"))).size) shouldBe (1)
            (
                FieldKeySpecs
                    .deadlineIssues(
                        listOf(
                            cmd("dl1", dataType = "datetime", semanticRole = "deadline"),
                            cmd("dl2", dataType = "datetime", semanticRole = "deadline"),
                        ),
                    ).size
            ) shouldBe (1)
            (FieldKeySpecs.deadlineIssues(listOf(cmd("dl", dataType = "datetime", semanticRole = "deadline"))).isEmpty()) shouldBe true
            (FieldKeySpecs.deadlineIssues(listOf(cmd("plain"))).isEmpty()) shouldBe true
        }
        test("不可变冲突清单") {
            val conflicts =
                FieldKeySpecs.immutabilityConflicts(
                    listOf(cmd("a"), cmd("b", dataType = "integer")),
                    mapOf(
                        "a" to "string",
                        "b" to "string",
                    ),
                )
            (conflicts.map { it.first }) shouldBe (listOf("b"))
            (FieldKeySpecs.immutabilityConflicts(listOf(cmd("a")), mapOf("a" to "string")).isEmpty()) shouldBe true
        }
        test("指纹投影含 ext_json 与行等价") {
            val r1 = row("a")
            val r2 = row("a")
            (FieldKeySpecs.fingerprintOf(r2)) shouldBe (FieldKeySpecs.fingerprintOf(r1))
            (FieldKeySpecs.fingerprintOf(r1).fieldKey) shouldBe ("a")
            // extJson 非空侧（U3 口径：指纹含 ext_json——hasDraftChanges 比对基元）
            val ext = buildJsonObject { put("rule", JsonPrimitive("x")) }
            val rowFp = FieldKeySpecs.fingerprintOf(r1.copy(extJson = ext))
            val extJson = (rowFp.extJson).shouldNotBeNull()
            (extJson.contains("rule")) shouldBe true
            val snapFp =
                FieldKeySpecs.fingerprintOf(
                    SnapshotField("b", "b", "string", "input", extJson = ext),
                )
            (snapFp.extJson) shouldBe (rowFp.extJson)
        }
        test("dataType 封闭集——合法值零 issue，越界值逐字段报") {
            // 封闭集内全量值放行（CompatMatrix 单一真相）
            (FieldKeySpecs.dataTypeIssues(listOf(cmd("a", dataType = "geo_point"), cmd("b", dataType = "attachment"))).isEmpty()) shouldBe
                true
            // 越界：json / jsonb 是 PG 列类型不是 dataType；数字化别名同理
            val issues = FieldKeySpecs.dataTypeIssues(listOf(cmd("ok"), cmd("bad", dataType = "json"), cmd("bad2", dataType = "jsonb")))
            (issues.map { it.field }) shouldBe (listOf("bad", "bad2"))
            (issues.all { it.message.contains("dataType 不在封闭集") }) shouldBe true
        }
    })
