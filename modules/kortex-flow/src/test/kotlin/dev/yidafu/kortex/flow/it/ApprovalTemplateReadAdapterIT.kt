package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.infra.ApprovalTemplateReadAdapter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/*
 * 审批模板定义读适配器 IT（发布校验第二十号 Check20GateKeys 跨域端口供给源）：
 * 三验载体臂 = 引用存在（查无 null）/ 已发布词表（EDITING 臂）/ 挂起位透传。真 PG（FlowPgInfra
 * 共享容器）+ ProcessDefinitionRepository 真仓直插。
 */
class ApprovalTemplateReadAdapterIT :
    FunSpec({
        val repo = ProcessDefinitionRepository()
        val adapter = ApprovalTemplateReadAdapter(repo)

        fun ensureDef(
            defKey: String,
            status: String,
        ) {
            transaction {
                val existing = repo.findDef(defKey)
                if (existing == null) {
                    repo.insertDef(
                        defKey = defKey,
                        defName = "IT 模板 $defKey",
                        defCategoryKey = "it",
                        defSource = "CUSTOM",
                        actor = "it",
                        at = OffsetDateTime.now(),
                    )
                    repo.findDef(defKey)?.let { row ->
                        if (row.status != status) {
                            repo.casStatus(defKey, row.versionNo, status, "it", OffsetDateTime.now())
                        }
                    }
                } else if (existing.status != status) {
                    repo.casStatus(defKey, existing.versionNo, status, "it", OffsetDateTime.now())
                }
            }
        }

        test("三验载体臂——引用存在+词表透传+挂起位+查无 null（Check20GateKeys 供给面）") {
            FlowPgInfra.db()
            ensureDef("it-template-pub", "PUBLISHED")
            ensureDef("it-template-editing", "EDITING")
            ensureDef("it-template-susp", "SUSPENDED")

            // 适配器零事务语义（生产路径 = 发布校验 readOnly 事务内直查）——IT 侧 transaction 包裹
            val published = transaction { adapter.templateRefOf("it-template-pub") }
            published?.defKey shouldBe "it-template-pub"
            published?.status shouldBe "PUBLISHED"
            published?.suspended shouldBe false

            val editing = transaction { adapter.templateRefOf("it-template-editing") }
            editing?.status shouldBe "EDITING"
            editing?.suspended shouldBe false

            val suspended = transaction { adapter.templateRefOf("it-template-susp") }
            suspended?.status shouldBe "SUSPENDED"
            suspended?.suspended shouldBe true

            transaction { adapter.templateRefOf("it-template-ghost") }.shouldBeNull()
            // 幂等复插走零写路径（existing.status == status 不重写）——存在性判定幂等
            ensureDef("it-template-pub", "PUBLISHED")
            transaction { adapter.templateRefOf("it-template-pub") }.shouldNotBeNull()
        }
    })
