package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.SubmitView as FlowSubmitView
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.flow.api.ViewBaseline
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/*
 * E8 权限集桥三档分治单测（写入面对「无从判定」的处置——流程域视图解析的 baseline 档位在这里落地）。
 *
 * 判据源 = EditableScopeRule 的既有词：editablePaths 空集 = 绿地缺省全可编辑，非空 = 白名单收窄。
 * 因此「收紧」不能靠空集表达；UNRESOLVABLE 档取永不命中的白名单，令提交键整批落进 violations
 * （非严格档 Strip 进 droppedFields、严格档 42292 拒），异常态显形而非静默全开。
 */
class FlowPermissionSetBridgeTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val fake = FakeViewApi()
        val bridge = FlowPermissionSetBridge(fake)

        fun request(businessKey: String?) = SubmitViewRequest(FormDataWriteTrigger.UPDATE, businessKey, "bob")

        test("无单据锚（创建面）= 缺省全可编辑") {
            bridge.resolve(request(null)).editablePaths.shouldBeEmpty()
            fake.refs.shouldBeEmpty()
        }

        test("解析落空（无 rel / 无实例）= 缺省全可编辑且不抛") {
            fake.next = null
            bridge.resolve(request("BK-1")).editablePaths.shouldBeEmpty()
        }

        test("BOUND 非空可编辑集 = 收窄到该集") {
            fake.next =
                FlowSubmitView(
                    formKey = "f",
                    formVersion = 1,
                    editableFieldKeys = listOf("note", "amount"),
                    baseline = ViewBaseline.BOUND,
                )
            bridge.resolve(request("BK-1")).editablePaths shouldContainExactly setOf("note", "amount")
        }

        test("BOUND 空可编辑集 = 兼容回落缺省（呈现面只读，写入合法性归状态机守卫）") {
            fake.next =
                FlowSubmitView(
                    formKey = "f",
                    formVersion = 2,
                    editableFieldKeys = emptyList(),
                    baseline = ViewBaseline.BOUND,
                )
            bridge.resolve(request("BK-1")).editablePaths.shouldBeEmpty()
        }

        test("UNBOUND（存量实例 / 独立表单无绑定基线）= 零回归回落缺省") {
            fake.next =
                FlowSubmitView(
                    formKey = "f",
                    formVersion = 1,
                    displayFieldKeys = listOf("a"),
                    baseline = ViewBaseline.UNBOUND,
                )
            bridge.resolve(request("BK-1")).editablePaths.shouldBeEmpty()
        }

        test("UNRESOLVABLE（结构版本行查无）= 不回落全可编辑，取永不命中白名单") {
            fake.next =
                FlowSubmitView(
                    formKey = "f",
                    formVersion = 1,
                    baseline = ViewBaseline.UNRESOLVABLE,
                )
            val view = bridge.resolve(request("BK-1"))
            (view.editablePaths.isEmpty()) shouldBe false
            view.editablePaths shouldContainExactly setOf(FlowPermissionSetBridge.NOTHING_EDITABLE)
        }

        test("载体透传：操作人进 actor（写面语义 = 谁在改）") {
            fake.next = null
            bridge.resolve(request("BK-9"))
            fake.refs.single().actor shouldBe "bob"
        }
    })

/** 视图解析替身（端口是接口——三档基线全由用例直设） */
private class FakeViewApi : FlowViewResolutionApi {
    var next: FlowSubmitView? = null
    val refs = mutableListOf<TaskViewRef>()

    override fun resolve(
        businessKey: String,
        nodeKey: String,
        actor: String?,
    ): FlowSubmitView? = error("本桥只走 TaskViewRef 换轨入口")

    override fun resolve(ref: TaskViewRef): FlowSubmitView? {
        refs += ref
        return next
    }
}
