package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.runtime.formdata.core.validation.PermissionSetProvider
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import org.springframework.stereotype.Component

/*
 * E8 PermissionSetProvider 槽位桥（R15-6 §10.2 换轨同缝收口——R12-a 挂账「视图权限装载」消账）。
 *
 * 装配面：kortex-app（唯一同见 flow.api 与 runtime 校验两侧类型的层；GreenFieldPermissionProvider
 * 的 @ConditionalOnMissingBean 让位本 bean）。链路 = 提交时点 → 流程域节点视图解析（release 钉版 /
 * 节点绑定行 / IR 既有嵌段三级降级）→ runtime 提交视图权限集。
 *
 * 收窄口径（保守，P0 期防误伤）：仅当解析出**非空可编辑字段集**时把 editablePaths 收窄到该集
 * （越界字段按既有 EditableScopeRule Strip 进 droppedFields，不升格为拒）；解析不出（新单无实例 /
 * 单据无 rel / 节点无绑定）时回落缺省全可编辑——写入合法性由任务状态机命令守卫（I6 单写者）兜底，
 * 只读呈现是渲染面职责（SubmitView.editableBlocks），不在写入链以 40302 扩面封锁。
 */
@Component
class FlowPermissionSetBridge(
    private val viewApi: FlowViewResolutionApi,
) : PermissionSetProvider {
    override fun resolve(request: SubmitViewRequest): SubmitView {
        val businessKey = request.businessKey ?: return SubmitView()
        val view =
            viewApi.resolve(TaskViewRef(businessKey = businessKey, assignee = request.actor)) ?: return SubmitView()
        val editable = view.editableFieldKeys.toSet()
        if (editable.isEmpty()) return SubmitView()
        return SubmitView(editablePaths = editable)
    }
}
