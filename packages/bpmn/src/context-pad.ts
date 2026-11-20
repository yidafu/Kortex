/**
 * KortexContextPadProvider（上下文板两条收口）：
 * 1. **「追加下一节点」改建用户任务**：bpmn-js 内置上下文板的 `append.append-task` 建的是
 *    通用任务 `bpmn:Task`，而平台画布的元素面板只有用户任务——顺「追加」一路画出来的流程里
 *    通用任务在引擎侧自动跳过活动（无人办理、不找人），等于审批节点被静默越过。故覆盖该
 *    条目为 `bpmn:UserTask`（className/title 同步换为用户任务），与元素面板口径一致。
 * 2. 任务/子流程图元追加「挂接边界事件」条目——创建定时边界事件
 *    （bpmn:BoundaryEvent + TimerEventDefinition，interrupting 缺省 true）挂接到宿主底边中点：
 *    经 modeling.createShape(..., { attach: true }) 走 diagram-js 挂接命令（businessObject.
 *    attachedToRef 由 BpmnUpdater.updateAttachment 写入），节点超时随 kortex:timeoutAction
 *    扩展承载（发布校验 V3 同源消费）。
 *
 * 与 palette/i18n provider 同款低优先级（500）updater 包装：接收累计条目后覆写/追加；
 * bpmn-js 原生上下文板无边界事件创建入口（replace 仅对已有 BoundaryEvent 变换类型），
 * palette 直拖边界事件也无法落位（BPMN 边界事件必须挂接宿主）——故收口在本 provider。
 */
import { t } from "@kortex/i18n";

/** 边界事件定时时长缺省（ISO-8601 duration；与挂接节点超时动作对齐在属性面板维护） */
export const BOUNDARY_TIMER_DEFAULT_DURATION = "PT24H";

interface ContextPadService {
  registerProvider(priority: number, provider: unknown): void;
}

interface ModelingService {
  createShape(
    shape: unknown,
    position: Record<string, number>,
    target: unknown,
    hints?: Record<string, unknown>,
  ): unknown;
}

interface ElementFactoryService {
  createShape(attrs: Record<string, unknown>): unknown;
}

/** 自动放置（点「追加」即建在宿主下游并自动连线） */
interface AutoPlaceService {
  append(element: unknown, shape: unknown): unknown;
}

/** 拖拽放置（dragstart 跟手；source = 宿主，决定落点与连线） */
interface CreateService {
  start(event: Event | undefined, shape: unknown, context?: { source?: unknown }): void;
}

interface HostShape {
  x: number;
  y: number;
  width: number;
  height: number;
}

type ContextPadEntry = {
  group?: string;
  className?: string;
  title?: string;
  html?: string;
  /** diagram-js 触发时传 (event, target)——追加动作两参都要用（target = 宿主图元） */
  action: Record<string, (event?: Event, target?: unknown) => void>;
};
type ContextPadEntries = Record<string, ContextPadEntry>;

/** 可挂接边界事件的宿主（BPMN Activity 语义：任务/子流程/调用活动——canAttach 白名单同源） */
const ATTACHABLE_TYPES = new Set([
  "bpmn:UserTask",
  "bpmn:ServiceTask",
  "bpmn:Task",
  "bpmn:ManualTask",
  "bpmn:ReceiveTask",
  "bpmn:ScriptTask",
  "bpmn:BusinessRuleTask",
  "bpmn:SendTask",
  "bpmn:SubProcess",
  "bpmn:CallActivity",
]);

const BOUNDARY_SVG =
  '<svg width="16" height="16" viewBox="0 0 20 20" fill="none" aria-hidden="true"><circle cx="10" cy="10" r="7.2" stroke="currentColor" stroke-width="1.4"/><path d="M10 6v4.2l2.8 1.6" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/></svg>';

/** 内置条目 id 与平台任务类型（覆盖入口见 getContextPadEntries） */
const APPEND_TASK_ENTRY = "append.append-task";
const USER_TASK_TYPE = "bpmn:UserTask";
/** bpmn-js 英文原文（KortexI18nProvider 按原文映射 i18n 键） */
export const APPEND_USER_TASK_TITLE = "Append user task";

export class KortexContextPadProvider {
  static $inject = ["contextPad", "modeling", "elementFactory", "autoPlace", "create"];

  private readonly modeling: ModelingService;
  private readonly elementFactory: ElementFactoryService;
  private readonly autoPlace: AutoPlaceService;
  private readonly create: CreateService;

  constructor(
    contextPad: ContextPadService,
    modeling: ModelingService,
    elementFactory: ElementFactoryService,
    autoPlace: AutoPlaceService,
    create: CreateService,
  ) {
    this.modeling = modeling;
    this.elementFactory = elementFactory;
    this.autoPlace = autoPlace;
    this.create = create;
    contextPad.registerProvider(500, this);
  }

  /** updater 形态：覆写「追加任务」为用户任务 + 追加「挂接边界事件」（仅宿主型图元） */
  getContextPadEntries(element: unknown): (entries: ContextPadEntries) => ContextPadEntries {
    return (entries) => {
      const next = this.overrideAppendTask(entries);
      if (!isAttachable(element)) return next;
      const id = "kx-attach-boundary-event";
      if (next[id]) return next;
      return {
        ...next,
        [id]: {
          group: "event",
          html: `<div class="entry" data-action="${id}" title="${t("bpmn.context-pad.attach-boundary-event")}">${BOUNDARY_SVG}</div>`,
          title: t("bpmn.context-pad.attach-boundary-event"),
          action: {
            click: () => this.attachBoundaryEvent(element),
          },
        },
      };
    };
  }

  /**
   * 内置「追加任务」条目（`append.append-task`）改建 `bpmn:UserTask`：动作与 bpmn-js
   * appendAction 同款（click 经 autoPlace 自动连线落位、dragstart 经 create 跟手拖拽），
   * 仅类型与图标/文案换成用户任务。条目缺席（内置 provider 未产出该条，如末端事件）时不补。
   */
  private overrideAppendTask(entries: ContextPadEntries): ContextPadEntries {
    const existing = entries[APPEND_TASK_ENTRY];
    if (!existing) return entries;
    const build = (): unknown => this.elementFactory.createShape({ type: USER_TASK_TYPE });
    return {
      ...entries,
      [APPEND_TASK_ENTRY]: {
        ...existing,
        className: "bpmn-icon-user-task",
        title: APPEND_USER_TASK_TITLE,
        action: {
          click: (_event, target) => {
            this.autoPlace.append(target, build());
          },
          dragstart: (event, target) => {
            this.create.start(event, build(), { source: target });
          },
        },
      },
    };
  }

  /** 挂接定时边界事件到宿主底边中点（attach 通道：attachedToRef 由 updateAttachment 写入） */
  private attachBoundaryEvent(host: unknown): void {
    const shape = host as HostShape;
    const boundary = this.elementFactory.createShape({
      type: "bpmn:BoundaryEvent",
      eventDefinitionType: "bpmn:TimerEventDefinition",
    });
    this.modeling.createShape(
      boundary,
      {
        x: Math.round(shape.x + shape.width / 2),
        y: Math.round(shape.y + shape.height),
      },
      host,
      { attach: true },
    );
  }
}

function isAttachable(element: unknown): boolean {
  const bo = element as { businessObject?: { $type?: unknown }; waypoints?: unknown } | null;
  const type = bo?.businessObject?.$type;
  return typeof type === "string" && ATTACHABLE_TYPES.has(type) && !bo?.waypoints;
}

/** 上下文板 DI 模块（仅建模器——查看器无 contextPad service，不可混挂） */
export const KortexContextPadModule = {
  __init__: ["kortexContextPadProvider"],
  kortexContextPadProvider: ["type", KortexContextPadProvider],
};
