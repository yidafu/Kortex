package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.DraftBindingPayload
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.domain.table.ProcessDefTable
import dev.yidafu.kortex.flow.domain.table.ProcessVersionTable
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.jdbc.insert

/*
 * 草稿轴 IT（R15-3——真 PG + V19 迁移真身：PUT draft CAS 40980 / PARSE 拒存 42304 / 定义查无 40412 /
 * 草稿优先读通道回落 / 节点扩展合并 + ensureDefinition createIfAbsent 通道；纯函数面归
 * ProcessDraftXmlTest——本 IT 事务/仓/CAS 面。编译器真身 BpmnCompiler testImplementation 直引，
 * F1 发布管线 IT 同款口径）。
 */

private const val DEF_KEY = "proc-draft-it"
private val IT_NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-14T00:00:00Z")

private const val BPMN =
    """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:kortex="http://kortex.dev/bpmn" id="Defs_it" targetNamespace="http://kortex.dev">
  <bpmn:process id="$DEF_KEY" isExecutable="true">
    <bpmn:startEvent id="start"/>
    <bpmn:userTask id="task_a" name="审批A"/>
    <bpmn:userTask id="task_b" name="审批B"/>
    <bpmn:endEvent id="end"/>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="task_a"/>
    <bpmn:sequenceFlow id="f2" sourceRef="task_a" targetRef="task_b"/>
    <bpmn:sequenceFlow id="f3" sourceRef="task_b" targetRef="end"/>
  </bpmn:process>
</bpmn:definitions>"""

/** 测试侧插行（kx_process_def 最小列集——草稿两列随 V19 缺省填充） */
private fun insertDefRow(defKey: String) {
    ProcessDefTable.insert {
        it[processDefKey] = defKey
        it[ProcessDefTable.name] = defKey
        it[createBy] = "it"
        it[createTime] = IT_NOW
        it[updateBy] = "it"
        it[updateTime] = IT_NOW
    }
}

/** 测试侧发布版本插行（ir_json 须为可解码 ProcessIr——approvalChainIr 真形） */
private fun insertPublishedVersion(
    defKey: String,
    xml: String,
) {
    ProcessVersionTable.insert {
        it[processDefKey] = defKey
        it[version] = 1
        it[bpmnXml] = xml
        it[irJson] = KJson.default.encodeToJsonElement(ProcessIr.serializer(), approvalChainIr())
        it[irSchemaVersion] = ProcessIr.CURRENT_VERSION
        it[ProcessVersionTable.irHash] = "hash-it"
        it[compilerVersion] = "it"
        it[publishedAt] = IT_NOW
        it[createBy] = "it"
        it[createTime] = IT_NOW
        it[updateBy] = "it"
        it[updateTime] = IT_NOW
    }
}

class ProcessDraftIT :
    FunSpec({
        val service = ProcessDraftService(ProcessDefinitionRepository(), BpmnCompiler, ExposedTx)

        test("saveDraft——首存 0 到 1、CAS 失配 40980、PARSE 拒存 42304、定义查无 40412") {
            FlowPgInfra.db()
            truncateFlowTables()
            inTx { insertDefRow(DEF_KEY) }
            val actor = "it-actor"

            // 首存：draftVersionNo 0 → 1；携带正确版本再存：1 → 2
            service.saveDraft(DEF_KEY, BPMN, expectedDraftVersion = 0, actor = actor) shouldBe 1
            service.saveDraft(DEF_KEY, BPMN, expectedDraftVersion = 1, actor = actor) shouldBe 2

            // CAS 失配：期望 1（实际 2）→ 40980
            val conflict =
                shouldThrow<KortexException> { service.saveDraft(DEF_KEY, BPMN, expectedDraftVersion = 1, actor = actor) }
            conflict.errorCode.code shouldBe 40980

            // PARSE 拒存：DOCTYPE 禁收恒 ERROR → 42304（草稿版本不动）
            val bad =
                """<!DOCTYPE definitions><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"/>"""
            val parseFail =
                shouldThrow<KortexException> { service.saveDraft(DEF_KEY, bad, expectedDraftVersion = 2, actor = actor) }
            parseFail.errorCode.code shouldBe 42304
            service.draftVersionNo(DEF_KEY) shouldBe 2

            // 定义查无：40412
            val ghost = shouldThrow<KortexException> { service.saveDraft("proc_ghost", BPMN, 0, actor) }
            ghost.errorCode.code shouldBe 40412
        }

        test("草稿优先读通道——draft 非空优先、无草稿回落已发布版本、两者皆无 null") {
            FlowPgInfra.db()
            truncateFlowTables()
            inTx { insertDefRow(DEF_KEY) }
            // 无草稿无版本 → null
            service.draftXmlOf(DEF_KEY).shouldBeNull()
            service.listUserTasks(DEF_KEY).shouldBeEmpty()
            service.draftVersionNo("proc_ghost").shouldBeNull()

            // 发布一版（bpmn_xml = 回落语义锚）
            val publishedXml = BPMN.replace("Defs_it", "Defs_pub")
            inTx { insertPublishedVersion(DEF_KEY, publishedXml) }
            service.draftXmlOf(DEF_KEY) shouldBe publishedXml
            service.listUserTasks(DEF_KEY).map { it.nodeKey } shouldBe listOf("task_a", "task_b")

            // 存草稿 → 草稿优先
            service.saveDraft(DEF_KEY, BPMN, 0, "it")
            service.draftXmlOf(DEF_KEY) shouldBe BPMN
        }

        test("mergeNodeExtensions——扩展落草稿 + CAS 40980 + nodeKey 越集 42201 + 草稿基座缺失 42201") {
            FlowPgInfra.db()
            truncateFlowTables()
            inTx { insertDefRow(DEF_KEY) }
            // 草稿基座缺失（无 draft 无 published）→ 42201
            val noBase =
                shouldThrow<KortexException> {
                    service.mergeNodeExtensions(DEF_KEY, 0, "ff_it", 1, emptyList(), emptyList(), "it", IT_NOW)
                }
            noBase.errorCode.code shouldBe ErrorCodes.VALIDATION_FAILED.code

            // 建草稿基座 + 合并绑定/分派（task_a 绑 basic×EDIT + 分派 DSL）
            service.saveDraft(DEF_KEY, BPMN, 0, "it")
            val dispatchDsl =
                """{"nodeKey":"task_a","steps":[{"dispatcher":"ORG","op":"REPLACE","runIf":"ALWAYS","config":{"orgKey":"d1"}}]}"""
            val newVersion =
                service.mergeNodeExtensions(
                    DEF_KEY,
                    1,
                    "ff_it",
                    3,
                    listOf(DraftBindingPayload("task_a", listOf("basic" to "EDIT"))),
                    listOf("task_a" to dispatchDsl),
                    "it",
                    IT_NOW,
                )
            newVersion shouldBe 2
            val draft = service.draftXmlOf(DEF_KEY)
            withClue(draft) { draft!!.shouldContain("kortex:formBinding") }
            withClue(draft) { draft.shouldContain("""formKey="ff_it"""") }
            withClue(draft) { draft.shouldContain("kortex:dispatch") }

            // nodeKey 越集 → 42201
            val unknown =
                shouldThrow<KortexException> {
                    service.mergeNodeExtensions(
                        DEF_KEY,
                        newVersion,
                        "ff_it",
                        3,
                        listOf(DraftBindingPayload("task_ghost", listOf("basic" to "VIEW"))),
                        emptyList(),
                        "it",
                        IT_NOW,
                    )
                }
            unknown.errorCode.code shouldBe ErrorCodes.VALIDATION_FAILED.code
            checkNotNull(unknown.message).shouldContain("task_ghost")

            // CAS 失配 → 40980
            val conflict =
                shouldThrow<KortexException> {
                    service.mergeNodeExtensions(DEF_KEY, 1, "ff_it", 3, emptyList(), emptyList(), "it", IT_NOW)
                }
            conflict.errorCode.code shouldBe 40980
        }

        test("ensureDefinition——非法键 42201 拒绝（CJK 过短 过长 建绑两路同门）") {
            FlowPgInfra.db()
            truncateFlowTables()
            // CJK 键（moddle-xml ID 强校验拒收的形态——画布空白模板导入失败的根因键）
            val cjk = shouldThrow<KortexException> { service.ensureDefinition("测试流程", null, true, "it", IT_NOW) }
            cjk.errorCode shouldBe ErrorCodes.VALIDATION_FAILED
            cjk.issues?.any { it.field == "processDefKey" } shouldBe true
            // 过短（模式匹配通过但长度 <2——长度臂）
            val short = shouldThrow<KortexException> { service.ensureDefinition("a", null, true, "it", IT_NOW) }
            short.errorCode shouldBe ErrorCodes.VALIDATION_FAILED
            // 过长（>64——长度臂另一侧）
            val long = shouldThrow<KortexException> { service.ensureDefinition("a" + "-x".repeat(40), null, true, "it", IT_NOW) }
            long.errorCode shouldBe ErrorCodes.VALIDATION_FAILED
            // 大写 / 下划线开头（模式臂另一形态）
            val mixedCase =
                shouldThrow<KortexException> { service.ensureDefinition("Proc_Key", null, true, "it", IT_NOW) }
            mixedCase.errorCode shouldBe ErrorCodes.VALIDATION_FAILED
            // 非法键在 createIfAbsent=false（绑定路）同样拒——存量坏键定义无可挽救的画布面
            val bindPath =
                shouldThrow<KortexException> { service.ensureDefinition("测试流程", null, false, "it", IT_NOW) }
            bindPath.errorCode shouldBe ErrorCodes.VALIDATION_FAILED
            // 库内零残留（校验先于任何仓访问）
            service.defRef("测试流程").shouldBeNull()
            service.defRef("a").shouldBeNull()
        }

        test("ensureDefinition——createIfAbsent 建行 EDITING、已存在原样返回、未请求创建查无 null") {
            FlowPgInfra.db()
            truncateFlowTables()
            // 查无 + 未请求创建 → null
            service.ensureDefinition(DEF_KEY, null, createIfAbsent = false, actor = "it", now = IT_NOW).shouldBeNull()
            // 创建 → EDITING 行 + 名缺省取键
            val created = service.ensureDefinition(DEF_KEY, " ", createIfAbsent = true, actor = "it", now = IT_NOW)
            created?.processDefKey shouldBe DEF_KEY
            created?.status shouldBe "EDITING"
            created?.latestVersion.shouldBeNull()
            // 再就位 → 原样返回不重复建（名字保留首建值）
            val again = service.ensureDefinition(DEF_KEY, "another-name", createIfAbsent = true, actor = "it", now = IT_NOW)
            again?.processDefKey shouldBe DEF_KEY
            again?.name shouldBe DEF_KEY
            // defRef 面
            service.defRef(DEF_KEY)?.processDefKey shouldBe DEF_KEY
            service.defRef("proc_ghost").shouldBeNull()
        }

        test("草稿轴残差臂——空串草稿回落已发布基座与坏 XML 读面降级与实名建定义") {
            FlowPgInfra.db()
            truncateFlowTables()
            // 非空名建定义（name takeIf 非空臂）
            val named = service.ensureDefinition("proc-res2", "残留臂", true, "it", IT_NOW)
            named?.name shouldBe "残留臂"
            // 已发布版本在场 → toRef latestVersion 非空臂
            inTx {
                insertDefRow(DEF_KEY)
                insertPublishedVersion(DEF_KEY, BPMN)
            }
            val withVer = service.ensureDefinition(DEF_KEY, null, createIfAbsent = false, actor = "it", now = IT_NOW)
            withVer?.latestVersion shouldBe 1

            // 空串 draft_xml → 读写两通道回落已发布基座（takeIf isNotBlank false 臂）
            rawUpdate("UPDATE kx_process_def SET draft_xml = ' ', draft_version_no = 5 WHERE process_def_key = '$DEF_KEY'")
            service.draftXmlOf(DEF_KEY) shouldBe BPMN
            service.listUserTasks(DEF_KEY).map { it.nodeKey } shouldBe listOf("task_a", "task_b")
            // 合并以已发布版本为基座（mergeNodeExtensions 回落臂）→ 落草稿 version 6
            val merged =
                service.mergeNodeExtensions(
                    DEF_KEY,
                    5,
                    "ff_it",
                    1,
                    listOf(DraftBindingPayload("task_a", listOf("basic" to "VIEW"))),
                    emptyList(),
                    "it",
                    IT_NOW,
                )
            merged shouldBe 6
            withClue(service.draftXmlOf(DEF_KEY)!!) {
                service.draftXmlOf(DEF_KEY)!!.shouldContain("kortex:formBinding")
            }

            // 坏 draft_xml（raw SQL 漂移注入）→ 读面空集（runCatching getOrElse）+ 合并拒 42304
            rawUpdate("UPDATE kx_process_def SET draft_xml = '<broken', draft_version_no = 6 WHERE process_def_key = '$DEF_KEY'")
            service.listUserTasks(DEF_KEY).shouldBeEmpty()
            val bad =
                shouldThrow<KortexException> {
                    service.mergeNodeExtensions(
                        DEF_KEY,
                        6,
                        "ff_it",
                        1,
                        listOf(DraftBindingPayload("task_a", listOf("basic" to "VIEW"))),
                        emptyList(),
                        "it",
                        IT_NOW,
                    )
                }
            bad.errorCode.code shouldBe 42304
            // 定义查无读面 null 臂
            service.draftXmlOf("proc_ghost").shouldBeNull()
            service.listUserTasks("proc_ghost").shouldBeEmpty()
        }
    })
