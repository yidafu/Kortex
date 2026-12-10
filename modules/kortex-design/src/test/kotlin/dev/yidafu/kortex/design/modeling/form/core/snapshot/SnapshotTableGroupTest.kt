package dev.yidafu.kortex.design.modeling.form.core.snapshot

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/*
 * 快照 tableGroup 段测（R15-2 D）：
 * 表组拷贝随 form_version 不可变（序列化往返）+ 独立表单零回归（空表组 = 键零落 JSON，
 * encodeDefaults=false 线格式与旧形逐字节一致）。
 */

class SnapshotTableGroupTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now = OffsetDateTime.now()

        fun def() =
            FormDefRow(
                1L,
                "ff_snap",
                "表单",
                null,
                null,
                "20100",
                FormStatus.PUBLISHED,
                1,
                false,
                false,
                FormSource.CUSTOM,
                3,
                "t",
                now,
                "t",
                now,
            )

        fun row(key: String): FormFieldRow =
            FormFieldRow(
                1L,
                "ff_snap",
                key,
                null,
                key,
                "string",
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
                now,
                "t",
                now,
            )

        test("表组段进快照——序列化往返保真（角色父 join 显示名 版本集）") {
            val tableGroup =
                listOf(
                    SnapshotTableGroupEntry(
                        tableName = "wo_main",
                        role = "MAIN",
                        displayName = "主表",
                        sortNo = 0,
                        structureVersion = 7,
                    ),
                    SnapshotTableGroupEntry(
                        tableName = "wo_sub",
                        role = "SUB",
                        parentTableName = "wo_main",
                        joinColumn = "business_key",
                        displayName = "子表",
                        sortNo = 1,
                        structureVersion = 2,
                    ),
                    SnapshotTableGroupEntry(tableName = "wo_ledger", role = "ASSOC", structureVersion = null),
                )
            val snapshot =
                SnapshotAssembler.assemble(
                    def(),
                    listOf(row("a")),
                    null,
                    nextVersion = 2,
                    bizPrefix = "ABCD",
                    bindings = listOf(BindingEntry("a", "wo_main", "col")),
                    tableVersions = mapOf("wo_main" to 7, "wo_sub" to 2, "wo_ledger" to 4),
                    blocks = emptyList(),
                    tableGroup = tableGroup,
                )
            val parsed = SnapshotAssembler.parse(SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()))
            val rt = KJson.default.decodeFromJsonElement(FormSnapshot.serializer(), parsed.json)
            rt.tableGroup shouldBe tableGroup
            rt.tableGroup.size shouldBe 3
            rt.tableGroup[1].role shouldBe "SUB"
            rt.tableGroup[1].joinColumn shouldBe "business_key"
            rt.tableGroup[0].structureVersion shouldBe 7
        }

        test("独立表单零回归——空表组键零落 JSON（线格式与 R13 旧形一致）") {
            val snapshot =
                SnapshotAssembler.assemble(
                    def(),
                    listOf(row("a")),
                    buildJsonObject { put("node", "root") },
                    nextVersion = 2,
                    bizPrefix = null,
                    bindings = emptyList(),
                    tableVersions = emptyMap(),
                    blocks = emptyList(),
                )
            val json = SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()).jsonObject["json"]!!.jsonObject
            json.containsKey("tableGroup").shouldBe(false, "空表组不得落线格式（encodeDefaults=false）")
            json.containsKey("blocks").shouldBe(false, "空块目录同口径零落线")
            json.containsKey("tableVersions").shouldBe(false, "空版本集同口径零落线")
            json.containsKey("layout").shouldBe(true, "非空 layout 仍落线（既有成员不受影响）")
        }

        test("表组在场线格式——tableGroup 数组结构（tableName-role 结构面）") {
            val snapshot =
                SnapshotAssembler.assemble(
                    def(),
                    emptyList(),
                    null,
                    nextVersion = 1,
                    bizPrefix = null,
                    bindings = emptyList(),
                    tableVersions = emptyMap(),
                    blocks = emptyList(),
                    tableGroup =
                        listOf(
                            SnapshotTableGroupEntry(
                                tableName = "wo_main",
                                role = "MAIN",
                                displayName = "主表",
                                sortNo = 0,
                                structureVersion = 5,
                            ),
                        ),
                )
            val json = SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()).jsonObject["json"]!!.jsonObject
            val group = json["tableGroup"]!!.jsonArray
            group.size shouldBe 1
            val entry = group[0].jsonObject
            entry["tableName"]!!.jsonPrimitive.content shouldBe "wo_main"
            entry["role"]!!.jsonPrimitive.content shouldBe "MAIN"
            entry["structureVersion"]!!.jsonPrimitive.int shouldBe 5
            // nullable 缺省成员零线格式扰动（explicitNulls=false）
            entry.containsKey("parentTableName").not() shouldBe true
        }
    })
