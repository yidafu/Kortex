/**
 * KortexRenderer（画布主题）：委托默认 bpmnRenderer 画出标准形后做装饰——
 * 不重写几何（多实例标记等默认能力不丢），只改色、加圆角、追加副标题与事件装饰。
 * 条件流例外需自绘：默认渲染器的条件菱形只画在 **Activity 源** 的条件流上
 * （BpmnRenderer#renderSequenceFlow 的 source 是 Activity 分支），而本引擎只求值
 * 排他网关出线条件——恰好是默认不画的那一类，故网关出线条件由本渲染器补角标 + 摘要。
 * 装饰一律走 SVG presentation attributes（非 inline style），
 * 保证 marker 类 CSS 仍可覆盖。
 *
 * 颜色经 .kx-bpmn 容器上的 CSS 自定义变量读取（首绘惰性读一次并缓存，
 * 主题 token 变更需重挂画布——平台无运行时换肤）。无 DOM（单测 jsdom 无样式表）时
 * 走字面量缺省。缺省值 = K2 token（tokens.css light-dark 双值）的亮色锚。
 */
import BaseRenderer from "diagram-js/lib/draw/BaseRenderer";
import type { ElementLike, ShapeLike } from "diagram-js/lib/model/Types";
import type EventBus from "diagram-js/lib/core/EventBus";
import { componentsToPath } from "diagram-js/lib/util/RenderUtil";
import { is } from "bpmn-js/lib/util/ModelUtil";
import type BpmnRenderer from "bpmn-js/lib/draw/BpmnRenderer";
import type { Connection as BpmnConnection, Shape as BpmnShape } from "bpmn-js/lib/model/Types";
import { append, attr, create } from "tiny-svg";
import { deriveTaskSubtitle } from "./subtitle";

/** 主题色缺省值（= K2 tokens.css 亮色值锚；CSS 变量在场时以变量为准） */
const THEME_DEFAULTS = {
  shapeLine: "#e2e6ee",
  shapeFill: "#ffffff",
  title: "#1d2434",
  muted: "#5f6b80",
  start: "#178a4c",
  startBg: "#e4f6ec",
  end: "#c73c3c",
  endBg: "#fdecec",
  gateway: "#a96a08",
} as const;

type ThemeColorKey = keyof typeof THEME_DEFAULTS;

/** CSS 自定义变量名（theme.css 定义在 .kx-bpmn 上，缺省与 THEME_DEFAULTS 一致） */
const THEME_VARS: Record<ThemeColorKey, string> = {
  shapeLine: "--kx-bpmn-shape-line",
  shapeFill: "--kx-bpmn-shape-fill",
  title: "--kx-bpmn-title",
  muted: "--kx-bpmn-muted",
  start: "--kx-bpmn-start",
  startBg: "--kx-bpmn-start-bg",
  end: "--kx-bpmn-end",
  endBg: "--kx-bpmn-end-bg",
  gateway: "--kx-bpmn-gateway",
};

/** 自定义副标题（缺省从 kortex: 扩展元素派生）；返回 undefined 不渲染副标题行 */
export type SubtitleProvider = (element: ShapeLike) => string | undefined;

export interface KortexRendererConfig {
  subtitleProvider?: SubtitleProvider;
}

/** 元素注册表最小契约（结构化类型，避免与 diagram-js d.ts 具体类耦合） */
interface ElementRegistryLike {
  forEach(callback: (element: ShapeLike) => void): void;
}

export class KortexRenderer extends BaseRenderer {
  static $inject = ["eventBus", "bpmnRenderer", "elementRegistry", "config.kortexRenderer"];

  private readonly bpmnRenderer: BpmnRenderer;
  private readonly subtitleProvider: SubtitleProvider | undefined;
  private themeColors: Record<ThemeColorKey, string> | undefined;

  constructor(
    eventBus: EventBus,
    bpmnRenderer: BpmnRenderer,
    // 语言切换重绘任务卡副标题挂账（原仓 U10 minor-10）：en 字典懒加载落地后于本注入位
    // 恢复 onLocaleChange → elementRegistry 逐元素 element.changed 增量重绘；当前平台
    // zh-CN 单语（en 字典未挂账）无切换语义，注入位保留防 $inject 位移。
    _elementRegistry: ElementRegistryLike,
    config?: KortexRendererConfig | null,
  ) {
    super(eventBus, 1500);
    this.bpmnRenderer = bpmnRenderer;
    this.subtitleProvider = config?.subtitleProvider;
  }

  override canRender(_element: ElementLike): boolean {
    return true;
  }

  override drawShape(parentGfx: SVGElement, element: BpmnShape, attrs?: object): SVGElement {
    const visual = this.bpmnRenderer.drawShape(parentGfx, element, attrs);
    this.decorateShape(parentGfx, element, visual);
    return visual;
  }

  override drawConnection(
    parentGfx: SVGElement,
    connection: BpmnConnection,
    attrs?: object,
  ): SVGElement {
    const visual = this.bpmnRenderer.drawConnection(parentGfx, connection, attrs);
    attr(visual, { "stroke-width": 1.6 });
    this.decorateCondition(parentGfx, connection);
    return visual;
  }

  override getShapePath(shape: BpmnShape): string {
    return this.bpmnRenderer.getShapePath(shape);
  }

  override getConnectionPath(connection: BpmnConnection): string {
    // BpmnRenderer 不实现 getConnectionPath（d.ts 与 JS 原型皆无，只有 DefaultRenderer 有）
    // ——必须按 waypoints 自行产出（original 优先），不能回退空串：空串喂给
    // CroppingConnectionDocking 的路径求交会 parse 出 null，append/move/导出全链路炸
    type Waypoint = { x: number; y: number; original?: { x: number; y: number } };
    const waypoints = (connection.waypoints ?? []) as Waypoint[];
    const components = waypoints.map((point, index) => {
      const p = point.original ?? point;
      return [index === 0 ? "M" : "L", p.x, p.y] as (string | number)[];
    });
    return componentsToPath(components);
  }

  private theme(key: ThemeColorKey): string {
    if (!this.themeColors) {
      const scope =
        typeof document !== "undefined"
          ? (document.querySelector(".kx-bpmn") ?? document.documentElement)
          : null;
      const colors = {} as Record<ThemeColorKey, string>;
      for (const [name, varName] of Object.entries(THEME_VARS) as [ThemeColorKey, string][]) {
        const raw = scope ? window.getComputedStyle(scope).getPropertyValue(varName) : "";
        const value = raw.trim();
        colors[name] = value !== "" ? value : THEME_DEFAULTS[name];
      }
      this.themeColors = colors;
    }
    return this.themeColors[key];
  }

  private decorateShape(parentGfx: SVGElement, element: BpmnShape, visual: SVGElement): void {
    if (element.type === "label") {
      this.decorateExternalLabel(parentGfx);
      return;
    }
    if (is(element, "bpmn:StartEvent")) {
      this.decorateStartEvent(parentGfx, element, visual);
      return;
    }
    if (is(element, "bpmn:EndEvent")) {
      this.decorateEndEvent(parentGfx, element, visual);
      return;
    }
    if (is(element, "bpmn:Gateway")) {
      this.decorateGateway(parentGfx, visual);
      return;
    }
    if (is(element, "bpmn:Task")) {
      this.decorateTask(parentGfx, element);
    }
  }

  /** 外部标签（事件/网关/连线名称）：灰色小字 */
  private decorateExternalLabel(parentGfx: SVGElement): void {
    const text = parentGfx.querySelector("text");
    if (text) attr(text, { fill: this.theme("muted") });
  }

  /** 开始事件：绿圈 + 对勾（带事件定义的起始事件保留图标，仅换色） */
  private decorateStartEvent(parentGfx: SVGElement, element: BpmnShape, visual: SVGElement): void {
    attr(visual, {
      fill: this.theme("startBg"),
      stroke: this.theme("start"),
      "stroke-width": 2,
    });
    if (hasEventDefinitions(element)) return;
    const { cx, cy } = centerOf(element);
    const check = create("path", {
      d: `M ${cx - 7.2} ${cy} l 4.8 6 l 10.8 -12`,
      fill: "none",
      stroke: this.theme("start"),
      "stroke-width": 2.2,
      "stroke-linecap": "round",
      "stroke-linejoin": "round",
    });
    append(parentGfx, check);
  }

  /** 结束事件：红圈 + 实心内点（带事件定义的终止事件保留图标，仅换色） */
  private decorateEndEvent(parentGfx: SVGElement, element: BpmnShape, visual: SVGElement): void {
    attr(visual, {
      fill: this.theme("endBg"),
      stroke: this.theme("end"),
      "stroke-width": 2,
    });
    if (hasEventDefinitions(element)) return;
    const { cx, cy } = centerOf(element);
    const dot = create("circle", {
      cx,
      cy,
      r: 7,
      fill: this.theme("end"),
    });
    append(parentGfx, dot);
  }

  /** 网关：白底琥珀描边，内图形（排他 X / 并行 + 等，fill+stroke 同色）一并换色 */
  private decorateGateway(parentGfx: SVGElement, visual: SVGElement): void {
    const amber = this.theme("gateway");
    attr(visual, {
      fill: this.theme("shapeFill"),
      stroke: amber,
      "stroke-width": 1.8,
    });
    for (const child of siblingsAfter(parentGfx, visual)) {
      if (child.tagName.toLowerCase() === "path") attr(child, { fill: amber, stroke: amber });
    }
  }

  /**
   * 任务卡：白底圆角 + 标题上移 13px 粗体 + 第二行副标题小字；
   * 移除左上角任务类型图标（办理人信息走副标题），保留 data-marker
   * 标记（多实例/循环/补偿）。
   */
  private decorateTask(parentGfx: SVGElement, element: BpmnShape): void {
    const visual = firstElementChild(parentGfx);
    if (visual) {
      attr(visual, {
        rx: 8,
        ry: 8,
        fill: this.theme("shapeFill"),
        stroke: this.theme("shapeLine"),
        "stroke-width": 1.4,
      });
    }

    // 类型图标为无 data-marker 的 path/circle；标记（多实例等）带 data-marker 保留
    for (const child of [...parentGfx.children]) {
      const tag = child.tagName.toLowerCase();
      if ((tag === "path" || tag === "circle") && !child.hasAttribute("data-marker")) {
        child.remove();
      }
    }

    const label = parentGfx.querySelector("text");
    if (label) {
      attr(label, { fill: this.theme("title"), transform: "translate(0, -8)" });
    }

    const subtitle = this.subtitleProvider?.(element) ?? deriveTaskSubtitle(element.businessObject);
    if (subtitle) {
      const { cx, cy } = centerOf(element);
      const text = create("text", {
        x: cx,
        y: cy + 18,
        "text-anchor": "middle",
        fill: this.theme("muted"),
        "font-size": 10.5,
        class: "kx-bpmn-subtitle",
      });
      text.textContent = subtitle;
      append(parentGfx, text);
    }

    // 选中态经 CSS 命中（.djs-shape.selected .kx-task-card …）
    parentGfx.classList.add("kx-task-card");
  }

  /**
   * 条件流连线装饰：条件正文摘要（最长线段中点法向偏移，有连线名时下移一行）
   * + 网关源条件流的菱形角标（默认渲染器只对 Activity 源画，网关出线自绘补上）。
   * 连接图元的 gfx 组不带 translate（GraphicsFactory 只对 shape 平移），waypoints 即
   * 绝对坐标，故装饰直接落 waypoint 坐标；pointer-events 关闭，不抢连线点击热区。
   */
  private decorateCondition(parentGfx: SVGElement, connection: BpmnConnection): void {
    const businessObject = connection.businessObject as {
      name?: string;
      conditionExpression?: { body?: string };
    };
    const body = (businessObject.conditionExpression?.body ?? "").replace(/\s+/g, " ").trim();
    if (body === "") return;

    const source = connection.source;
    if (source !== undefined && is(source, "bpmn:Gateway")) {
      const first = (connection.waypoints ?? [])[0];
      if (first) {
        const mark = create("path", {
          d: `M ${first.x} ${first.y - 5.5} l 5.5 5.5 l -5.5 5.5 l -5.5 -5.5 z`,
          fill: this.theme("shapeFill"),
          stroke: this.theme("gateway"),
          "stroke-width": 1.4,
          class: "kx-bpmn-cond-mark",
        });
        append(parentGfx, withoutPointerEvents(mark));
      }
    }

    const anchor = conditionAnchorOf(connection, businessObject.name ?? "");
    if (anchor === null) return;
    const text = create("text", {
      x: anchor.x,
      y: anchor.y,
      "text-anchor": "middle",
      fill: this.theme("muted"),
      "font-size": 9.5,
      class: "kx-bpmn-cond",
    });
    text.textContent = truncateCondition(body, CONDITION_TEXT_MAX);
    append(parentGfx, withoutPointerEvents(text));
  }
}

/** 装饰渲染器 DI 模块（additionalModules 接线，priority 1500 > 默认 1000） */
export const KortexThemeModule = {
  __init__: ["kortexRenderer"],
  kortexRenderer: ["type", KortexRenderer],
};

/**
 * 主题基座配置（建模器/查看器共用）：连线/箭头/标签统一灰 + 文字排版
 * （任务标题 13px 600、外部标签 11px 400）。
 */
export const KORTEX_THEME_BASE_CONFIG = {
  bpmnRenderer: {
    defaultStrokeColor: "#8a93a3",
    defaultFillColor: "#ffffff",
    defaultLabelColor: "#1d2434",
  },
  textRenderer: {
    defaultStyle: {
      fontFamily: "-apple-system, 'PingFang SC', 'Microsoft YaHei', sans-serif",
      fontSize: "13px",
      fontWeight: "600",
      lineHeight: 1.2,
    },
    externalStyle: {
      fontSize: "11px",
      fontWeight: "400",
    },
  },
};

function hasEventDefinitions(element: ShapeLike): boolean {
  const definitions = element.businessObject?.eventDefinitions;
  return Array.isArray(definitions) && definitions.length > 0;
}

/** 形状几何中心（element bounds 为权威，jsdom 下同样成立） */
function centerOf(element: ShapeLike): { cx: number; cy: number } {
  return { cx: (element.width ?? 0) / 2, cy: (element.height ?? 0) / 2 };
}

/** 条件摘要最大字符数（超出截断加省略号——画布只作可读提示，正文以属性面板为权威） */
const CONDITION_TEXT_MAX = 28;

function truncateCondition(body: string, max: number): string {
  return body.length <= max ? body : `${body.slice(0, max - 1)}…`;
}

/**
 * 装饰节点不参与命中（连线的 djs-hit 热区在 djs-visual 子组内，本层节点本不是热区，
 * 显式关掉避免摘要文字挡住空白点击）。pointer-events 走原生 setAttribute——
 * tiny-svg 的 attr 把它当 CSS 属性落 inline style（同 fill/stroke），断言与调试都看属性更直观。
 */
function withoutPointerEvents<T extends SVGElement>(node: T): T {
  node.setAttribute("pointer-events", "none");
  return node;
}

/**
 * 条件摘要锚点 = 最长线段中点沿法向偏移（法向取指向下方的一侧，垂直线取右方），
 * 使摘要落在连线下方而不压线；有连线名时外部标签已占中点，再让一行。
 */
function conditionAnchorOf(
  connection: BpmnConnection,
  name: string,
): { x: number; y: number } | null {
  type Waypoint = { x: number; y: number; original?: { x: number; y: number } };
  const waypoints = ((connection.waypoints ?? []) as Waypoint[]).map(
    (point) => point.original ?? point,
  );
  let anchor: { x: number; y: number; nx: number; ny: number } | null = null;
  let longest = 0;
  for (const [index, to] of waypoints.entries()) {
    if (index === 0) continue;
    const from = waypoints[index - 1];
    if (from === undefined) continue;
    const dx = to.x - from.x;
    const dy = to.y - from.y;
    const length = Math.hypot(dx, dy);
    if (length <= longest) continue;
    longest = length;
    let nx = dy / length;
    let ny = -dx / length;
    if (ny < 0 || (ny === 0 && nx < 0)) {
      nx = -nx;
      ny = -ny;
    }
    anchor = { x: (from.x + to.x) / 2, y: (from.y + to.y) / 2, nx, ny };
  }
  if (anchor === null) return null;
  const offset = name.trim() === "" ? 13 : 26;
  return { x: anchor.x + anchor.nx * offset, y: anchor.y + anchor.ny * offset + 3 };
}

function firstElementChild(parent: SVGElement): SVGElement | null {
  for (const child of parent.children) {
    if (child instanceof SVGElement) return child;
  }
  return null;
}

function siblingsAfter(parent: SVGElement, visual: SVGElement): SVGElement[] {
  const children = [...parent.children];
  const index = children.indexOf(visual);
  return children.slice(index + 1).filter((node): node is SVGElement => node instanceof SVGElement);
}
