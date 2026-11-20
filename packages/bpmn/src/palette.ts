/**
 * KortexPaletteProvider（左侧组件栏）：分组标题 + 图标上/标签下卡片网格，文案走
 * @kortex/i18n 字典（bpmn.palette.* 键段），顶部工具条（放大/缩小/框选）对齐设计稿画布左上
 * 按钮排；边界事件不进组件栏（BPMN 边界事件必须挂接宿主——创建入口收口在
 * KortexContextPadProvider「挂接边界事件」）。
 *
 * diagram-js 的 palette provider 按注册优先级降序执行（高优先级先产出）：内置 bpmn
 * palette（默认 1000）先生成英文窄条，本 provider 以低优先级（500）注册并返回 updater
 * ——接收累计 entries 后整体丢弃、返回设计稿条目，保证不与内置条目混排。
 * 自定义 entry.html 的根元素保留 .entry 类（diagram-js click/dragstart 事件委托按它
 * 命中，data-action 由 palette 落在根上），内部子元素点击冒泡即可触发。
 */
import { t } from "@kortex/i18n";
import type EventBus from "diagram-js/lib/core/EventBus";

/** palette 服务最小契约（结构化类型，避免与 diagram-js d.ts 具体类耦合） */
interface PaletteService {
  registerProvider(priority: number, provider: unknown): void;
}
interface CreateService {
  start(event: Event, shape: unknown, context?: { autoActivate?: boolean }): void;
}
interface ElementFactoryService {
  createShape(attrs: Record<string, unknown>): unknown;
}
interface LassoToolService {
  /** diagram-js v15 无 activate；palette 框选与上游 bpmn-js palette 同款走 activateSelection */
  activateSelection(event?: Event, autoActivate?: boolean): void;
}
interface CanvasService {
  zoom(scale?: number | string, center?: unknown): unknown;
  /** 画布挂载容器（palette 悬停滚轮不缩放画布的收口点） */
  getContainer(): HTMLElement;
}
interface ModdleService {
  create(type: string, attrs?: Record<string, unknown>): unknown;
}

type PaletteEntry = {
  action: Record<string, (event: Event, autoActivate: boolean) => void>;
  className?: string;
  group?: string;
  html?: string;
  title?: string;
};
type PaletteEntries = Record<string, PaletteEntry>;

const ZOOM_IN_STEP = 1.1;
const ZOOM_OUT_STEP = 1 / 1.1;

/** 组标题（设计稿：事件/任务/网关小节标题）；action 留空由 palette 吞掉点击 */
function heading(group: string, label: string): [string, PaletteEntry] {
  return [
    `kx-heading-${group}`,
    {
      group,
      html: `<div class="entry kx-palette-heading">${label}</div>`,
      action: {},
    },
  ];
}

/** 画布工具小按钮（设计稿 [+][−][框选] 横排，无文字标签） */
function toolButton(
  id: string,
  title: string,
  iconSvg: string,
  action: PaletteEntry["action"],
): [string, PaletteEntry] {
  return [
    id,
    {
      // 内置约定组名 tools：bpmn-js Palette.updateToolHighlight 按 [data-group=tools] 高亮
      // 活动工具，自造组名会让它 query 出 null 直接炸
      group: "tools",
      title,
      html: `<div class="entry kx-palette-tool">${iconSvg}</div>`,
      action,
    },
  ];
}

/** 元素卡片（图标上/中文标签下，可拖入画布放置）；icon 传 bpmn 字形类或内联 <svg> 串 */
function cardButton(
  id: string,
  group: string,
  title: string,
  icon: string,
  label: string,
  action: PaletteEntry["action"],
): [string, PaletteEntry] {
  const iconHtml = icon.startsWith("<svg")
    ? `<i class="kx-palette-icon">${icon}</i>`
    : `<i class="kx-palette-icon ${icon}"></i>`;
  return [
    id,
    {
      group,
      title,
      html: `<div class="entry kx-palette-card" draggable="true">${iconHtml}<span class="kx-palette-label">${label}</span></div>`,
      action,
    },
  ];
}

const ZOOM_IN_SVG =
  '<svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true"><path d="M7 2.5v9M2.5 7h9" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>';
const ZOOM_OUT_SVG =
  '<svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true"><path d="M2.5 7h9" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>';
const LASSO_SVG =
  '<svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true"><rect x="2" y="2.5" width="10" height="9" rx="1.5" stroke="currentColor" stroke-width="1.4" stroke-dasharray="2.6 2"/></svg>';

export class KortexPaletteProvider {
  static $inject = [
    "eventBus",
    "palette",
    "create",
    "elementFactory",
    "lassoTool",
    "canvas",
    "moddle",
  ];

  private readonly create: CreateService;
  private readonly elementFactory: ElementFactoryService;
  private readonly lassoTool: LassoToolService;
  private readonly canvas: CanvasService;
  private readonly moddle: ModdleService;

  constructor(
    eventBus: EventBus,
    palette: PaletteService,
    create: CreateService,
    elementFactory: ElementFactoryService,
    lassoTool: LassoToolService,
    canvas: CanvasService,
    moddle: ModdleService,
  ) {
    this.create = create;
    this.elementFactory = elementFactory;
    this.lassoTool = lassoTool;
    this.canvas = canvas;
    this.moddle = moddle;
    palette.registerProvider(500, this);

    // palette 悬停滚轮滚动条目，不缩放画布：ZoomScroll 在画布容器上委托 wheel 缩放，
    // 捕获阶段拦下 palette 内的 wheel 即可让原生滚动（overflow auto）生效
    const canvasContainer = canvas.getContainer();
    const onWheel = (event: WheelEvent): void => {
      const target = event.target as Element | null;
      if (target?.closest?.(".djs-palette")) event.stopPropagation();
    };
    canvasContainer.addEventListener("wheel", onWheel, { capture: true });
    eventBus.on("diagram.destroy", () => {
      canvasContainer.removeEventListener("wheel", onWheel, { capture: true });
    });
  }

  /** updater 形态：接收内置 palette 已产出的 entries，整体替换为 Kortex 条目 */
  getPaletteEntries(): (entries: PaletteEntries) => PaletteEntries {
    return () => this.buildEntries();
  }

  private buildEntries(): PaletteEntries {
    const specs: Array<[string, PaletteEntry]> = [
      toolButton("kx-zoom-in", t("bpmn.palette.zoom-in"), ZOOM_IN_SVG, {
        click: () => {
          this.canvas.zoom(ZOOM_IN_STEP);
        },
      }),
      toolButton("kx-zoom-out", t("bpmn.palette.zoom-out"), ZOOM_OUT_SVG, {
        click: () => {
          this.canvas.zoom(ZOOM_OUT_STEP);
        },
      }),
      toolButton("kx-lasso", t("bpmn.palette.lasso"), LASSO_SVG, {
        click: (event) => {
          this.lassoTool.activateSelection(event);
        },
      }),
      heading("kx-event", t("bpmn.palette.group-event")),
      cardButton(
        "kx-create-start-event",
        "kx-event",
        t("bpmn.palette.create-start-event"),
        "bpmn-icon-start-event-none",
        t("bpmn.palette.start-event"),
        this.createAction("bpmn:StartEvent"),
      ),
      cardButton(
        "kx-create-end-event",
        "kx-event",
        t("bpmn.palette.create-end-event"),
        "bpmn-icon-end-event-none",
        t("bpmn.palette.end-event"),
        this.createAction("bpmn:EndEvent"),
      ),
      heading("kx-task", t("bpmn.palette.group-task")),
      cardButton(
        "kx-create-user-task",
        "kx-task",
        t("bpmn.palette.create-user-task"),
        "bpmn-icon-user-task",
        t("bpmn.palette.user-task"),
        this.createAction("bpmn:UserTask"),
      ),
      cardButton(
        "kx-create-service-task",
        "kx-task",
        t("bpmn.palette.create-service-task"),
        "bpmn-icon-service-task",
        t("bpmn.palette.service-task"),
        this.createAction("bpmn:ServiceTask"),
      ),
      cardButton(
        "kx-create-multi-user-task",
        "kx-task",
        t("bpmn.palette.create-multi-user-task"),
        "bpmn-icon-parallel-mi-marker",
        t("bpmn.palette.multi-user-task"),
        this.createAction("bpmn:UserTask", { multiInstance: true }),
      ),
      cardButton(
        "kx-create-subprocess",
        "kx-task",
        t("bpmn.palette.create-subprocess"),
        "bpmn-icon-subprocess-expanded",
        t("bpmn.palette.subprocess"),
        this.createAction("bpmn:SubProcess", { isExpanded: true }),
      ),
      heading("kx-gateway", t("bpmn.palette.group-gateway")),
      cardButton(
        "kx-create-xor-gateway",
        "kx-gateway",
        t("bpmn.palette.create-xor-gateway"),
        "bpmn-icon-gateway-xor",
        t("bpmn.palette.xor-gateway"),
        this.createAction("bpmn:ExclusiveGateway"),
      ),
      cardButton(
        "kx-create-parallel-gateway",
        "kx-gateway",
        t("bpmn.palette.create-parallel-gateway"),
        "bpmn-icon-gateway-parallel",
        t("bpmn.palette.parallel-gateway"),
        this.createAction("bpmn:ParallelGateway"),
      ),
    ];
    const entries: PaletteEntries = {};
    for (const [id, entry] of specs) {
      entries[id] = entry;
    }
    return entries;
  }

  /** 创建动作：click 进入放置模式（autoActivate 即点即拖），dragstart 直接跟手拖拽 */
  private createAction(
    type: string,
    options?: { isExpanded?: boolean; multiInstance?: boolean },
  ): PaletteEntry["action"] {
    const build = (): unknown => {
      const attrs: Record<string, unknown> = { type };
      if (options?.isExpanded !== undefined) attrs.isExpanded = options.isExpanded;
      if (options?.multiInstance) {
        attrs.loopCharacteristics = this.moddle.create("bpmn:MultiInstanceLoopCharacteristics", {
          isSequential: false,
        });
      }
      return this.elementFactory.createShape(attrs);
    };
    return {
      click: (event, autoActivate) => {
        this.create.start(event, build(), { autoActivate });
      },
      dragstart: (event) => {
        this.create.start(event, build());
      },
    };
  }
}

/** 组件栏 DI 模块（仅建模器——查看器无 palette/create 等 service，不可混挂） */
export const KortexPaletteModule = {
  __init__: ["kortexPaletteProvider"],
  kortexPaletteProvider: ["type", KortexPaletteProvider],
};
