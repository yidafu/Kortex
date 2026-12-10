package dev.yidafu.kortex.flow.core.definition

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import org.xml.sax.SAXException

/*
 * 草稿 XML 纯函数族单测（R15-3——userTask 解析序 / 扩展族合并语义 / 安全基线 DOCTYPE 拒收；
 * 纯 JVM 零 DB——ProcessDraftIT 真库面互补）。
 */

private const val BASE_XML =
    """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:kortex="http://kortex.dev/bpmn" id="Defs_1" targetNamespace="http://kortex.dev">
  <bpmn:process id="proc-draft" isExecutable="true">
    <bpmn:startEvent id="start"/>
    <bpmn:userTask id="task_a" name="审批A">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="ff_old" formVersion="1" blocks="stale"/>
      </bpmn:extensionElements>
    </bpmn:userTask>
    <bpmn:userTask id="task_b" name="审批B"/>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="task_a"/>
    <bpmn:sequenceFlow id="f2" sourceRef="task_a" targetRef="task_b"/>
  </bpmn:process>
</bpmn:definitions>"""

class ProcessDraftXmlTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("parseUserTasks——文档序稳定 + name 投影") {
            val tasks = ProcessDraftXml.parseUserTasks(BASE_XML)
            (tasks.map { it.nodeKey to it.nodeName }) shouldBe listOf("task_a" to "审批A", "task_b" to "审批B")
        }

        test("parseUserTasks——无 userTask 空集 + 不可解析抛") {
            val noTask =
                """<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"><process id="p"/></definitions>"""
            ProcessDraftXml.parseUserTasks(noTask).isEmpty().shouldBeTrue()
            shouldThrow<SAXException> { ProcessDraftXml.parseUserTasks("<broken") }
        }

        test("mergeExtensions——VIEW 块仅 blocks、EDIT 块进 editableBlocks 且并集写 blocks") {
            val merged =
                ProcessDraftXml.mergeExtensions(
                    BASE_XML,
                    "ff_new",
                    2,
                    listOf(
                        DraftBinding(
                            "task_a",
                            listOf(DraftBlockRef("basic", "VIEW"), DraftBlockRef("opinion", "EDIT")),
                        ),
                    ),
                    emptyList(),
                )
            val tasks = ProcessDraftXml.parseUserTasks(merged)
            tasks.size shouldBe 2
            withClue("应写 formBinding：$merged") { merged.contains("kortex:formBinding").shouldBeTrue() }
            withClue(merged) { merged.contains("""formKey="ff_new"""").shouldBeTrue() }
            withClue(merged) { merged.contains("""formVersion="2"""").shouldBeTrue() }
            // VIEW+EDIT 并集 = blocks；EDIT 子集 = editableBlocks（展示态 CSV 序 = 声明序）
            withClue(merged) { merged.contains("""blocks="basic,opinion"""").shouldBeTrue() }
            withClue(merged) { merged.contains("""editableBlocks="opinion"""").shouldBeTrue() }
        }

        test("mergeExtensions——族全量替换（旧 stale 扩展剥除 + 未提及节点删除语义）") {
            val merged =
                ProcessDraftXml.mergeExtensions(
                    BASE_XML,
                    "ff_new",
                    2,
                    listOf(DraftBinding("task_b", listOf(DraftBlockRef("basic", "VIEW")))),
                    emptyList(),
                )
            // task_a 未在新清单内 = 绑定删除语义（旧扩展剥除）；绑定族整体按清单重写
            withClue("旧扩展应剥除：$merged") { merged.contains("ff_old").shouldBeFalse() }
            withClue(merged) { merged.contains("stale").shouldBeFalse() }
            withClue(merged) { merged.contains("""formKey="ff_new"""").shouldBeTrue() }
        }

        test("mergeExtensions——dispatch 元素文本 = DSL JSON 原文 + 空清单清空绑定族（另一族不涉）") {
            val specJson = """{"nodeKey":"task_a","steps":[{"dispatcher":"ORG","config":{"orgKey":"d1"}}]}"""
            val merged =
                ProcessDraftXml.mergeExtensions(
                    BASE_XML,
                    "ff_new",
                    2,
                    emptyList(),
                    listOf(DraftDispatch("task_a", specJson)),
                )
            withClue(merged) { merged.contains("kortex:dispatch").shouldBeTrue() }
            withClue(merged) { merged.contains(specJson).shouldBeTrue() }
            // 绑定清单空 = 整族清空（分派保存由服务侧读-改-写携带绑定现态——族零扰动归调用方）
            withClue("绑定族应清空：$merged") { merged.contains("kortex:formBinding").shouldBeFalse() }
        }

        test("mergeExtensions——无 extensionElements 节点自建挂载 + DOCTYPE 拒收") {
            val merged =
                ProcessDraftXml.mergeExtensions(
                    BASE_XML,
                    "ff_new",
                    1,
                    listOf(DraftBinding("task_b", listOf(DraftBlockRef("basic", "EDIT")))),
                    emptyList(),
                )
            withClue(merged) { merged.contains("kortex:formBinding").shouldBeTrue() }
            val doctype =
                """<!DOCTYPE definitions [<!ENTITY xxe "x">]><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"/>"""
            // DOCTYPE 拒收须为解析器安全特性拒绝（disallow-doctype-decl）——非解析器家族异常或非
            // DOCTYPE 语义消息均不可放行（安全基线断言收窄，防无关异常类型误绿）
            val doctypeEx = shouldThrow<SAXException> { ProcessDraftXml.parseUserTasks(doctype) }
            withClue("实际：${doctypeEx.message}") {
                doctypeEx.message
                    .orEmpty()
                    .contains("DOCTYPE")
                    .shouldBeTrue()
            }
            shouldThrow<SAXException> {
                ProcessDraftXml.mergeExtensions(doctype, "ff", 1, emptyList(), emptyList())
            }
        }

        test("mergeExtensions——合并产物可再解析（round-trip 幂等重入）") {
            val first =
                ProcessDraftXml.mergeExtensions(
                    BASE_XML,
                    "ff_new",
                    2,
                    listOf(DraftBinding("task_a", listOf(DraftBlockRef("basic", "EDIT")))),
                    listOf(DraftDispatch("task_a", """{"nodeKey":"task_a","steps":[]}""")),
                )
            // 重入：对合并产物再次同参合并——扩展条目不重复（族剥除先于写）
            val second =
                ProcessDraftXml.mergeExtensions(
                    first,
                    "ff_new",
                    2,
                    listOf(DraftBinding("task_a", listOf(DraftBlockRef("basic", "EDIT")))),
                    listOf(DraftDispatch("task_a", """{"nodeKey":"task_a","steps":[]}""")),
                )
            // 重入幂等：开标签计数（find 全串会把闭合标签双计）
            Regex("<kortex:formBinding").findAll(second).count() shouldBe 1
            Regex("<kortex:dispatch>").findAll(second).count() shouldBe 1
            // 原用例名声称「可再解析」但从未再解析（计数只证条目不重复）。补真读侧对偶：
            // readExtensions 逆向投影 blocks/editableBlocks → EDIT 单块、dispatch 元素文本 = DSL 原文
            // （ProcessDraftXml.kt:101-140；写侧 blocks = 展示∪编辑、editableBlocks = 编辑，:194-197）。
            val (bindings, dispatches) = ProcessDraftXml.readExtensions(second)
            bindings shouldBe listOf(DraftBinding("task_a", listOf(DraftBlockRef("basic", "EDIT"))))
            dispatches shouldBe listOf(DraftDispatch("task_a", """{"nodeKey":"task_a","steps":[]}"""))
        }

        test("parseUserTasks——缺 id 与缺 name 属性缺省投影") {
            val xml =
                """<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL">
      <process id="p">
        <userTask name="无ID"/>
        <userTask id="t2"/>
      </process>
    </definitions>"""
            val tasks = ProcessDraftXml.parseUserTasks(xml)
            tasks.size shouldBe 2
            withClue("id 缺省 = orEmpty 空串") { tasks[0].nodeKey shouldBe "" }
            tasks[0].nodeName shouldBe "无ID"
            tasks[1].nodeKey shouldBe "t2"
            withClue("name 缺省 = attrOf null") { tasks[1].nodeName shouldBe null }
        }

        test("readExtensions——绑定 CSV 投影与 dispatch DSL 原文 + 缺属性缺扩展降级") {
            val xml =
                """<definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:kortex="http://kortex.dev/bpmn">
      <process id="p">
        <bpmn:userTask id="t1">
          <bpmn:extensionElements>
            <kortex:formBinding formKey="ff" formVersion="1" blocks="basic,detail," editableBlocks="basic, "/>
            <kortex:dispatch>{"nodeKey":"t1","steps":[{"dispatcher":"ORG","config":{"orgKey":"d1"}}]}</kortex:dispatch>
          </bpmn:extensionElements>
        </bpmn:userTask>
        <bpmn:userTask id="t2">
          <bpmn:extensionElements>
            <kortex:formBinding formKey="ff" formVersion="1"/>
          </bpmn:extensionElements>
        </bpmn:userTask>
        <bpmn:userTask id="t3"/>
        <bpmn:userTask>
          <bpmn:extensionElements>
            <kortex:dispatch>{"nodeKey":"","steps":[]}</kortex:dispatch>
          </bpmn:extensionElements>
        </bpmn:userTask>
      </process>
    </definitions>"""
            val (bindings, dispatches) = ProcessDraftXml.readExtensions(xml)
            // t1：blocks CSV 剔空白项 = 展示集，editableBlocks = 编辑集——view = blocks − edit 逆向投影
            (bindings.first { it.nodeKey == "t1" }.blocks) shouldBe listOf(DraftBlockRef("detail", "VIEW"), DraftBlockRef("basic", "EDIT"))
            // t2：blocks / editableBlocks 属性双缺 = 空投影像（解析不炸）
            (bindings.first { it.nodeKey == "t2" }.blocks) shouldBe (emptyList<DraftBlockRef>())
            // 无 id 节点 = orEmpty 空键匹配 dispatch 族
            (dispatches.first { it.nodeKey == "" }.specJson) shouldBe """{"nodeKey":"","steps":[]}"""
            (
                dispatches
                    .first {
                        it.nodeKey == "t1"
                    }.specJson
            ) shouldBe """{"nodeKey":"t1","steps":[{"dispatcher":"ORG","config":{"orgKey":"d1"}}]}"""
            // 无 extensionElements 节点 = 读侧 continue 诚实跳过
            (bindings.none { it.nodeKey == "t3" }).shouldBeTrue()
            bindings.size shouldBe 2
            dispatches.size shouldBe 2
        }

        test("mergeExtensions——无 id 节点空键匹配与 ext 内异族子元素共存剥族") {
            val xml =
                """<definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:kortex="http://kortex.dev/bpmn">
      <process id="p">
        <bpmn:userTask>
          <bpmn:extensionElements>
            <documentation>无名空间子元素</documentation>
            <kortex:legacy key="x"/>
            <kortex:formBinding formKey="ff_old" formVersion="1" blocks="stale"/>
          </bpmn:extensionElements>
        </bpmn:userTask>
        <bpmn:userTask id="t2">
          <bpmn:documentation>直接子元素</bpmn:documentation>
        </bpmn:userTask>
        <bpmn:userTask id="t3">
          <kortex:marker/>
        </bpmn:userTask>
      </process>
    </definitions>"""
            val merged =
                ProcessDraftXml.mergeExtensions(
                    xml,
                    "ff_new",
                    1,
                    listOf(DraftBinding("", listOf(DraftBlockRef("basic", "VIEW")))),
                    emptyList(),
                )
            // 无 id 节点 nodeKey 空串与绑定清单空键匹配；族剥除仅动 formBinding/dispatch 两族——
            // 无名空间子元素与 kortex:legacy 异族条目零扰动
            withClue(merged) { merged.contains("""formKey="ff_new"""").shouldBeTrue() }
            withClue(merged) { merged.contains("stale").shouldBeFalse() }
            withClue(merged) { merged.contains("ff_old").shouldBeFalse() }
            withClue(merged) { merged.contains("kortex:legacy").shouldBeTrue() }
            withClue(merged) { merged.contains("documentation").shouldBeTrue() }
        }
    })
