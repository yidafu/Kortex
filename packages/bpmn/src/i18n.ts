/**
 * KortexI18nProvider（bpmn-js 交互控件本地化）：替换弹窗（label）与节点上下文板
 * （title）的文案映射——「追加下一节点」「改变类型」等选项按当前语言出文案。
 *
 * 文案本体在 @kortex/i18n 字典（bpmn.replace.* / bpmn.context-pad.* 键段），
 * 这里只保留 bpmn-js 英文原文 → i18n key 的映射。与 palette 同款低优先级（500）
 * updater 包装：内置 provider（1000）先产出条目（action/className/active 全保留），
 * 本 provider 后执行只替换命中的文案字段，未命中保留原文。替换弹窗按注册 id
 * 'bpmn-replace' 定向挂载，不影响其他 popup。
 */
import { t } from "@kortex/i18n";

interface PopupMenuService {
  registerProvider(id: string, priority: number, provider: unknown): void;
  open(
    target: unknown,
    providerId: string,
    position: unknown,
    options?: { title?: string; width?: string; search?: boolean },
  ): void;
}
interface ContextPadService {
  registerProvider(priority: number, provider: unknown): void;
}

type MappableEntry = { label?: string; title?: string };
type EntryMap = Record<string, MappableEntry>;

/** 替换弹窗条目文案（bpmn-js PopupEntries 英文原文 → i18n key；元素/连线/池/多实例变体） */
const REPLACE_LABELS: Record<string, string> = {
  Task: "bpmn.replace.task",
  "User task": "bpmn.replace.user-task",
  "Service task": "bpmn.replace.service-task",
  "Send task": "bpmn.replace.send-task",
  "Receive task": "bpmn.replace.receive-task",
  "Manual task": "bpmn.replace.manual-task",
  "Business rule task": "bpmn.replace.business-rule-task",
  "Script task": "bpmn.replace.script-task",
  "Call activity": "bpmn.replace.call-activity",
  Transaction: "bpmn.replace.transaction",
  "Event sub-process": "bpmn.replace.event-sub-process",
  "Sub-process (collapsed)": "bpmn.replace.sub-process-collapsed",
  "Sub-process (expanded)": "bpmn.replace.sub-process-expanded",
  "Ad-hoc sub-process (collapsed)": "bpmn.replace.ad-hoc-sub-process-collapsed",
  "Ad-hoc sub-process (expanded)": "bpmn.replace.ad-hoc-sub-process-expanded",
  "Exclusive gateway": "bpmn.replace.exclusive-gateway",
  "Parallel gateway": "bpmn.replace.parallel-gateway",
  "Inclusive gateway": "bpmn.replace.inclusive-gateway",
  "Complex gateway": "bpmn.replace.complex-gateway",
  "Event-based gateway": "bpmn.replace.event-based-gateway",
  "Data store reference": "bpmn.replace.data-store-reference",
  "Data object reference": "bpmn.replace.data-object-reference",
  "Expanded pool/participant": "bpmn.replace.expanded-pool-participant",
  "Empty pool/participant": "bpmn.replace.empty-pool-participant",
  "Empty pool/participant (removes content)": "bpmn.replace.empty-pool-participant-removes-content",
  "Start event": "bpmn.replace.start-event",
  "Intermediate throw event": "bpmn.replace.intermediate-throw-event",
  "Boundary event": "bpmn.replace.boundary-event",
  "End event": "bpmn.replace.end-event",
  "Message start event": "bpmn.replace.message-start-event",
  "Timer start event": "bpmn.replace.timer-start-event",
  "Conditional start event": "bpmn.replace.conditional-start-event",
  "Signal start event": "bpmn.replace.signal-start-event",
  "Error start event": "bpmn.replace.error-start-event",
  "Escalation start event": "bpmn.replace.escalation-start-event",
  "Compensation start event": "bpmn.replace.compensation-start-event",
  "Message start event (non-interrupting)": "bpmn.replace.message-start-event-non-interrupting",
  "Timer start event (non-interrupting)": "bpmn.replace.timer-start-event-non-interrupting",
  "Conditional start event (non-interrupting)":
    "bpmn.replace.conditional-start-event-non-interrupting",
  "Signal start event (non-interrupting)": "bpmn.replace.signal-start-event-non-interrupting",
  "Escalation start event (non-interrupting)":
    "bpmn.replace.escalation-start-event-non-interrupting",
  "Message intermediate catch event": "bpmn.replace.message-intermediate-catch-event",
  "Message intermediate throw event": "bpmn.replace.message-intermediate-throw-event",
  "Timer intermediate catch event": "bpmn.replace.timer-intermediate-catch-event",
  "Escalation intermediate throw event": "bpmn.replace.escalation-intermediate-throw-event",
  "Conditional intermediate catch event": "bpmn.replace.conditional-intermediate-catch-event",
  "Link intermediate catch event": "bpmn.replace.link-intermediate-catch-event",
  "Link intermediate throw event": "bpmn.replace.link-intermediate-throw-event",
  "Compensation intermediate throw event": "bpmn.replace.compensation-intermediate-throw-event",
  "Signal intermediate catch event": "bpmn.replace.signal-intermediate-catch-event",
  "Signal intermediate throw event": "bpmn.replace.signal-intermediate-throw-event",
  "Message boundary event": "bpmn.replace.message-boundary-event",
  "Timer boundary event": "bpmn.replace.timer-boundary-event",
  "Escalation boundary event": "bpmn.replace.escalation-boundary-event",
  "Conditional boundary event": "bpmn.replace.conditional-boundary-event",
  "Error boundary event": "bpmn.replace.error-boundary-event",
  "Cancel boundary event": "bpmn.replace.cancel-boundary-event",
  "Signal boundary event": "bpmn.replace.signal-boundary-event",
  "Compensation boundary event": "bpmn.replace.compensation-boundary-event",
  "Message boundary event (non-interrupting)":
    "bpmn.replace.message-boundary-event-non-interrupting",
  "Timer boundary event (non-interrupting)": "bpmn.replace.timer-boundary-event-non-interrupting",
  "Escalation boundary event (non-interrupting)":
    "bpmn.replace.escalation-boundary-event-non-interrupting",
  "Conditional boundary event (non-interrupting)":
    "bpmn.replace.conditional-boundary-event-non-interrupting",
  "Signal boundary event (non-interrupting)": "bpmn.replace.signal-boundary-event-non-interrupting",
  "Message end event": "bpmn.replace.message-end-event",
  "Escalation end event": "bpmn.replace.escalation-end-event",
  "Error end event": "bpmn.replace.error-end-event",
  "Cancel end event": "bpmn.replace.cancel-end-event",
  "Compensation end event": "bpmn.replace.compensation-end-event",
  "Signal end event": "bpmn.replace.signal-end-event",
  "Terminate end event": "bpmn.replace.terminate-end-event",
  "Sequence flow": "bpmn.replace.sequence-flow",
  "Default flow": "bpmn.replace.default-flow",
  "Conditional flow": "bpmn.replace.conditional-flow",
  "Parallel multi-instance": "bpmn.replace.parallel-multi-instance",
  "Sequential multi-instance": "bpmn.replace.sequential-multi-instance",
  Loop: "bpmn.replace.loop",
};

/** 节点上下文板（追加下一节点/连线/删除等）提示文案 */
const CONTEXT_PAD_TITLES: Record<string, string> = {
  Delete: "bpmn.context-pad.delete",
  "Change element": "bpmn.context-pad.change-element",
  "Connect to other element": "bpmn.context-pad.connect-to-other-element",
  "Connect using association": "bpmn.context-pad.connect-using-association",
  "Connect using data input association": "bpmn.context-pad.connect-using-data-input-association",
  "Add text annotation": "bpmn.context-pad.add-text-annotation",
  // KortexContextPadProvider 覆写内置「追加任务」后的新原文（该条目实际建 bpmn:UserTask）
  "Append user task": "bpmn.context-pad.append-user-task",
  "Append task": "bpmn.context-pad.append-task",
  "Append gateway": "bpmn.context-pad.append-gateway",
  "Append end event": "bpmn.context-pad.append-end-event",
  "Append receive task": "bpmn.context-pad.append-receive-task",
  "Append message intermediate catch event":
    "bpmn.context-pad.append-message-intermediate-catch-event",
  "Append timer intermediate catch event": "bpmn.context-pad.append-timer-intermediate-catch-event",
  "Append conditional intermediate catch event":
    "bpmn.context-pad.append-conditional-intermediate-catch-event",
  "Append signal intermediate catch event":
    "bpmn.context-pad.append-signal-intermediate-catch-event",
  "Append compensation activity": "bpmn.context-pad.append-compensation-activity",
  "Append intermediate/boundary event": "bpmn.context-pad.append-intermediate-boundary-event",
  "Add lane above": "bpmn.context-pad.add-lane-above",
  "Add lane below": "bpmn.context-pad.add-lane-below",
  "Divide into two lanes": "bpmn.context-pad.divide-into-two-lanes",
  "Divide into three lanes": "bpmn.context-pad.divide-into-three-lanes",
};

/** 只替换命中的文案字段（浅拷贝条目），action/className/active 等原样保留 */
function mapEntryText(
  entries: EntryMap,
  field: "label" | "title",
  dict: Record<string, string>,
): EntryMap {
  for (const id of Object.keys(entries)) {
    const value = entries[id]?.[field];
    const key = value === undefined ? undefined : dict[value];
    if (key !== undefined) {
      entries[id] = { ...entries[id], [field]: t(key) };
    }
  }
  return entries;
}

/** 替换弹窗标题（bpmn-js open config.title 由 ContextPadProvider 硬编码英文传入，entries updater 管不到） */
const REPLACE_POPUP_TITLES: Record<string, string> = {
  "Change element": "bpmn.context-pad.change-element",
};

export class KortexI18nProvider {
  static $inject = ["popupMenu", "contextPad"];

  constructor(popupMenu: PopupMenuService, contextPad: ContextPadService) {
    popupMenu.registerProvider("bpmn-replace", 500, {
      getPopupMenuEntries: () => (entries: EntryMap) =>
        mapEntryText(entries, "label", REPLACE_LABELS),
    });
    const padProvider = {
      getContextPadEntries: () => (entries: EntryMap) =>
        mapEntryText(entries, "title", CONTEXT_PAD_TITLES),
      getMultiElementContextPadEntries: () => (entries: EntryMap) =>
        mapEntryText(entries, "title", CONTEXT_PAD_TITLES),
    };
    contextPad.registerProvider(500, padProvider);
    // 弹窗标题走 open 的 config（不经 entries）：包装 open 只对 bpmn-replace 翻译 title
    const originalOpen = popupMenu.open.bind(popupMenu);
    popupMenu.open = (target, providerId, position, options) => {
      if (providerId === "bpmn-replace" && options && typeof options.title === "string") {
        const key = REPLACE_POPUP_TITLES[options.title];
        if (key !== undefined) options.title = t(key);
      }
      return originalOpen(target, providerId, position, options);
    };
    // 语言切换重建已展开上下文板挂账（原仓 U10 minor-10）：en 字典懒加载落地后于本构造内
    // 恢复 onLocaleChange → close+open(force) 重建；当前平台 zh-CN 单语无切换语义，
    // eventBus 注入随批恢复（diagram.destroy 退订防泄漏）。
  }
}

/** 本地化 DI 模块（仅建模器——查看器无 popupMenu/contextPad service，不可混挂） */
export const KortexI18nModule = {
  __init__: ["kortexI18nProvider"],
  kortexI18nProvider: ["type", KortexI18nProvider],
};
