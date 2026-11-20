// MessageEvents 常量注册表前端静态投影（规则编辑器事件下拉源）。
// wire 值权威 = modules/kortex-api dev.yidafu.kortex.message.api.MessageEvents（后端单一出处）；
// 本投影随域落码同步维护——后端扩常量时本表补行（设计文档 §4.1：事件下拉 = MessageEvents
// 常量注册表接口或静态投影）。清单 = MessageEvents.kt 33 常量起步集 wire 值。
export interface MessageEventOption {
  value: string;
  label: string;
}

export const MESSAGE_EVENTS: readonly MessageEventOption[] = [
  { value: "document.created", label: "document.created 单据创建" },
  { value: "document.concluded", label: "document.concluded 单据办结" },
  { value: "dispatch.completed", label: "dispatch.completed 分派完成" },
  { value: "dispatch.cc", label: "dispatch.cc 分派抄送" },
  { value: "dispatch.reassigned", label: "dispatch.reassigned 分派改派" },
  { value: "workorder.deadline.urge", label: "workorder.deadline.urge 催办" },
  { value: "workorder.overdue", label: "workorder.overdue 工单超期" },
  { value: "sla.tto.breach", label: "sla.tto.breach TTO 越限" },
  { value: "sla.ttr.breach", label: "sla.ttr.breach TTR 越限" },
  { value: "escalation.tier.fired", label: "escalation.tier.fired 升级档触发" },
  { value: "task.urged", label: "task.urged 任务催办" },
  { value: "extension.request.pending", label: "extension.request.pending 延期申请" },
  { value: "extension.request.result", label: "extension.request.result 延期结论" },
  { value: "duty.handover.created", label: "duty.handover.created 交接创建" },
  { value: "duty.handover.signed", label: "duty.handover.signed 交接签收" },
  { value: "duty.handover.refused", label: "duty.handover.refused 交接拒收" },
  { value: "duty.handover.overdue", label: "duty.handover.overdue 交接超期" },
  { value: "roster.period.published", label: "roster.period.published 排班发布" },
  { value: "roster.period.unpublished", label: "roster.period.unpublished 排班撤发" },
  { value: "roster.entry.declined", label: "roster.entry.declined 排班拒班" },
  { value: "form.published", label: "form.published 表单发布" },
  { value: "form.disabled", label: "form.disabled 表单停用" },
  { value: "form.enabled", label: "form.enabled 表单启用" },
  { value: "form.widget.changed", label: "form.widget.changed 组件变更" },
  { value: "ddl.changed", label: "ddl.changed DDL 变更" },
  { value: "task.created", label: "task.created 任务创建" },
  { value: "task.claimed", label: "task.claimed 任务签收" },
  { value: "task.completed", label: "task.completed 任务完成" },
  { value: "task.reassigned", label: "task.reassigned 任务改派" },
  { value: "task.delegated", label: "task.delegated 任务委托" },
  { value: "task.add.signed", label: "task.add.signed 加签" },
  { value: "task.cc", label: "task.cc 抄送" },
  { value: "task.timeout", label: "task.timeout 任务超时" },
];

/** 筛选/编辑器下拉共享 options（首项 = 全部/占位由调用方拼） */
export const messageEventOptions = MESSAGE_EVENTS.map((event) => ({
  value: event.value,
  label: event.label,
}));
