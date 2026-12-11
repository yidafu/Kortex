package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.flow.api.ViewBaseline
import dev.yidafu.kortex.runtime.formdata.core.validation.PermissionSetProvider
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import org.springframework.stereotype.Component

/*
 * E8 PermissionSetProvider 槽位桥（R15-6 换轨同缝收口——R12-a 挂账「视图权限装载」消账）。
 *
 * 装配面：kortex-app（唯一同见 flow.api 与 runtime 校验两侧类型的层；GreenFieldPermissionProvider
 * 的 @ConditionalOnMissingBean 让位本 bean）。链路 = 提交时点 → 流程域节点视图解析（release 钉版 /
 * 节点绑定行 / IR 既有嵌段三级降级）→ runtime 提交视图权限集。
 *
 * 三档分治（写入面不再把「无从判定」当「全可编辑」）：
 * - BOUND（命中绑定）：非空可编辑集 → 收窄到该集（越界字段按既有 EditableScopeRule Strip 进
 *   droppedFields，不升格为拒）；空可编辑集 = 该节点本就零可编辑块，回落缺省全可编辑——
 *   写入合法性由任务状态机命令守卫（I6 单写者）兜底，只读呈现是渲染面职责（SubmitView.editableBlocks），
 *   不在写入链以 40302 扩面封锁（P0 期保守口径，防误伤存量）。
 * - UNBOUND（无绑定基线：存量实例 / 独立表单）：合法形态，维持既有缺省全可编辑，零回归。
 * - UNRESOLVABLE（已发布结构版本行查无 = 数据异常）：**不回落全可编辑**——写入面没有
 *   「零可编辑」的词（见 EditableScopeRule：editablePaths 空集 = 绿地缺省全开），
 *   故给一个永不命中的白名单，提交键整批落进 violations（非严格档 Strip 进 droppedFields、
 *   严格档 42292 拒），异常态如实显形，不静默放开。
 */
@Component
class FlowPermissionSetBridge(
    private val viewApi: FlowViewResolutionApi,
) : PermissionSetProvider {
    override fun resolve(request: SubmitViewRequest): SubmitView {
        val businessKey = request.businessKey ?: return SubmitView()
        val view =
            viewApi.resolve(TaskViewRef(businessKey = businessKey, actor = request.actor)) ?: return SubmitView()
        if (view.baseline == ViewBaseline.UNRESOLVABLE) {
            return SubmitView(editablePaths = setOf(NOTHING_EDITABLE))
        }
        val editable = view.editableFieldKeys.toSet()
        if (editable.isEmpty()) return SubmitView()
        return SubmitView(editablePaths = editable)
    }

    companion object {
        /** 永不命中的可编辑白名单占位路径（字段键形状 = 建模白名单标识符，不含 `~`）*/
        const val NOTHING_EDITABLE = "~none"
    }
}
