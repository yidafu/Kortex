package dev.yidafu.kortex.common.db.table

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 *  FormDataChangeTable 对齐断言（2026-11-14 P3 收口批）：
 * 跨域平台表（runtime 写接管审计壳 + 审计域读面双消费）唯一权威对象的列集/索引面常驻锚——
 * 契约收编（C2）后 idempotency/outbox 两对象不在本文件（对齐断言归各自域）。
 */
class FormDataChangeTableTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("表对象对齐——表名与列名族冻结（写面与读面双侧消费锚）") {
            FormDataChangeTable.tableName shouldBe "kx_form_data_change"
            val names = FormDataChangeTable.columns.map { it.name }.toSet()
            val expected =
                setOf(
                    "id",
                    "tenant_id",
                    "op_log_id",
                    "business_key",
                    "table_name",
                    "row_key",
                    "parent_row_key",
                    "column_name",
                    "field_path",
                    "field_label",
                    "change_type",
                    "before_value",
                    "after_value",
                    "masked",
                    "create_time",
                )
            // 列集冻结——新增列须随审计壳批同步本锚
            names shouldBe expected
        }

        test("索引与可空面——idx_form_data_change_bk 在场，before-after-parent 可空而 create_time 非空") {
            val indexNames = FormDataChangeTable.indices.map { it.indexName }.toSet()
            indexNames.contains("idx_form_data_change_bk") shouldBe true
            FormDataChangeTable.parentRowKey.columnType.nullable
                .shouldBe(true, "parent_row_key 可空")
            FormDataChangeTable.beforeValue.columnType.nullable
                .shouldBe(true, "before_value 可空")
            FormDataChangeTable.afterValue.columnType.nullable
                .shouldBe(true, "after_value 可空")
            FormDataChangeTable.createTime.columnType.nullable
                .not()
                .shouldBe(true, "create_time 非空（每变更行必带时戳）")
        }
    })
