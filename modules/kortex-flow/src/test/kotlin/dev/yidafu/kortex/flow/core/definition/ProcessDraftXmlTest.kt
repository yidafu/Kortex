package dev.yidafu.kortex.flow.core.definition

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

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

class ProcessDraftXmlTest {
    @Test
    fun `parseUserTasks——文档序稳定 + name 投影`() {
        val tasks = ProcessDraftXml.parseUserTasks(BASE_XML)
        assertEquals(listOf("task_a" to "审批A", "task_b" to "审批B"), tasks.map { it.nodeKey to it.nodeName })
    }

    @Test
    fun `parseUserTasks——无 userTask 空集 + 不可解析抛`() {
        val noTask =
            """<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"><process id="p"/></definitions>"""
        assertTrue(ProcessDraftXml.parseUserTasks(noTask).isEmpty())
        assertFailsWith<Exception> { ProcessDraftXml.parseUserTasks("<broken") }
    }

    @Test
    fun `mergeExtensions——VIEW 块仅 blocks、EDIT 块进 editableBlocks 且并集写 blocks`() {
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
        assertEquals(2, tasks.size)
        assertTrue(merged.contains("kortex:formBinding"), "应写 formBinding：$merged")
        assertTrue(merged.contains("""formKey="ff_new""""), merged)
        assertTrue(merged.contains("""formVersion="2""""), merged)
        // VIEW+EDIT 并集 = blocks；EDIT 子集 = editableBlocks（展示态 CSV 序 = 声明序）
        assertTrue(merged.contains("""blocks="basic,opinion""""), merged)
        assertTrue(merged.contains("""editableBlocks="opinion""""), merged)
    }

    @Test
    fun `mergeExtensions——族全量替换（旧 stale 扩展剥除 + 未提及节点删除语义）`() {
        val merged =
            ProcessDraftXml.mergeExtensions(
                BASE_XML,
                "ff_new",
                2,
                listOf(DraftBinding("task_b", listOf(DraftBlockRef("basic", "VIEW")))),
                emptyList(),
            )
        // task_a 未在新清单内 = 绑定删除语义（旧扩展剥除）；绑定族整体按清单重写
        assertTrue(!merged.contains("ff_old"), "旧扩展应剥除：$merged")
        assertTrue(!merged.contains("stale"), merged)
        assertTrue(merged.contains("""formKey="ff_new""""), merged)
    }

    @Test
    fun `mergeExtensions——dispatch 元素文本 = DSL JSON 原文 + 空清单清空绑定族（另一族不涉）`() {
        val specJson = """{"nodeKey":"task_a","steps":[{"dispatcher":"ORG","config":{"orgKey":"d1"}}]}"""
        val merged =
            ProcessDraftXml.mergeExtensions(
                BASE_XML,
                "ff_new",
                2,
                emptyList(),
                listOf(DraftDispatch("task_a", specJson)),
            )
        assertTrue(merged.contains("kortex:dispatch"), merged)
        assertTrue(merged.contains(specJson), merged)
        // 绑定清单空 = 整族清空（分派保存由服务侧读-改-写携带绑定现态——族零扰动归调用方）
        assertTrue(!merged.contains("kortex:formBinding"), "绑定族应清空：$merged")
    }

    @Test
    fun `mergeExtensions——无 extensionElements 节点自建挂载 + DOCTYPE 拒收`() {
        val merged =
            ProcessDraftXml.mergeExtensions(
                BASE_XML,
                "ff_new",
                1,
                listOf(DraftBinding("task_b", listOf(DraftBlockRef("basic", "EDIT")))),
                emptyList(),
            )
        assertTrue(merged.contains("kortex:formBinding"), merged)
        val doctype =
            """<!DOCTYPE definitions [<!ENTITY xxe "x">]><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"/>"""
        assertFailsWith<Exception> { ProcessDraftXml.parseUserTasks(doctype) }
        assertFailsWith<Exception> {
            ProcessDraftXml.mergeExtensions(doctype, "ff", 1, emptyList(), emptyList())
        }
    }

    @Test
    fun `mergeExtensions——合并产物可再解析（round-trip 幂等重入）`() {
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
        assertEquals(1, Regex("<kortex:formBinding").findAll(second).count())
        assertEquals(1, Regex("<kortex:dispatch>").findAll(second).count())
    }

    @Test
    fun `parseUserTasks——缺 id 与缺 name 属性缺省投影`() {
        val xml =
            """<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL">
  <process id="p">
    <userTask name="无ID"/>
    <userTask id="t2"/>
  </process>
</definitions>"""
        val tasks = ProcessDraftXml.parseUserTasks(xml)
        assertEquals(2, tasks.size)
        assertEquals("", tasks[0].nodeKey, "id 缺省 = orEmpty 空串")
        assertEquals("无ID", tasks[0].nodeName)
        assertEquals("t2", tasks[1].nodeKey)
        assertEquals(null, tasks[1].nodeName, "name 缺省 = attrOf null")
    }

    @Test
    fun `mergeExtensions——无 id 节点空键匹配与 ext 内异族子元素共存剥族`() {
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
        assertTrue(merged.contains("""formKey="ff_new""""), merged)
        assertTrue(!merged.contains("stale"), merged)
        assertTrue(!merged.contains("ff_old"), merged)
        assertTrue(merged.contains("kortex:legacy"), merged)
        assertTrue(merged.contains("documentation"), merged)
    }
}
