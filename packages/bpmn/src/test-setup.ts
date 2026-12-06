// 组件测试公共装桩沉淀 @kortex/test-utils（cleanup/ResizeObserver 单份）
import "@kortex/test-utils/setup";
import { initLocale } from "@kortex/i18n";

// 画布交互控件文案（palette/替换弹窗/上下文板/副标题）渲染期经 i18next 求值——
// 测试环境无 apps/web 的 initLocale 调用点，此处显式装载 zh-CN 字典（t() 才有值）。
await initLocale();

/**
 * bpmn 域专属桩：jsdom 缺失的 SVG 布局/矩阵 API——
 * bpmn-js × diagram-js 画布初始化、viewbox 计算与文本测量所需的最小桩（恒等矩阵）。
 */

class StubMatrix {
  a = 1;
  b = 0;
  c = 0;
  d = 1;
  e = 0;
  f = 0;
  multiply(): StubMatrix {
    return this;
  }
  translate(): StubMatrix {
    return this;
  }
  scale(): StubMatrix {
    return this;
  }
  scaleNonUniform(): StubMatrix {
    return this;
  }
  rotate(): StubMatrix {
    return this;
  }
  rotateFromVector(): StubMatrix {
    return this;
  }
  skewX(): StubMatrix {
    return this;
  }
  skewY(): StubMatrix {
    return this;
  }
  flipX(): StubMatrix {
    return this;
  }
  flipY(): StubMatrix {
    return this;
  }
  inverse(): StubMatrix {
    return this;
  }
}

class StubTransform {
  type = 1;
  angle = 0;
  matrix = new StubMatrix();
  setMatrix(matrix: unknown): StubTransform {
    this.matrix = matrix as StubMatrix;
    return this;
  }
  setTranslate(): StubTransform {
    return this;
  }
  setScale(): StubTransform {
    return this;
  }
  setRotate(): StubTransform {
    return this;
  }
}

const globalWithSvg = globalThis as unknown as Record<string, unknown>;
// tiny-svg 以 instanceof SVGMatrix 分支判定，全局类必须存在；经 unknown 展宽以覆盖 lib.dom 的构造器类型
if (!globalWithSvg.SVGMatrix) globalWithSvg.SVGMatrix = StubMatrix;
if (!globalWithSvg.DOMMatrix) globalWithSvg.DOMMatrix = StubMatrix;

// tiny-svg getNode().createSVGMatrix() —— 静态 <svg> 工厂节点上的矩阵/变换工厂
const svgSvgPrototype = window.SVGSVGElement.prototype as unknown as Record<string, unknown>;
if (typeof svgSvgPrototype.createSVGMatrix !== "function") {
  svgSvgPrototype.createSVGMatrix = () => new StubMatrix();
}
if (typeof svgSvgPrototype.createSVGTransform !== "function") {
  svgSvgPrototype.createSVGTransform = () => new StubTransform();
}
if (typeof svgSvgPrototype.createSVGTransformFromMatrix !== "function") {
  svgSvgPrototype.createSVGTransformFromMatrix = (matrix: unknown) => {
    const transform = new StubTransform();
    if (matrix) transform.matrix = matrix as StubMatrix;
    return transform;
  };
}
if (typeof svgSvgPrototype.createSVGPoint !== "function") {
  svgSvgPrototype.createSVGPoint = () => ({
    x: 0,
    y: 0,
    matrixTransform: () => ({ x: 0, y: 0 }),
  });
}

// tiny-svg transform(node) 读写 node.transform.baseVal（consolidate/appendItem/clear）
const transformLists = new WeakMap<object, Record<string, unknown>>();

function makeTransformList(): Record<string, unknown> {
  const items: unknown[] = [];
  return {
    numberOfItems: 0,
    clear() {
      items.length = 0;
      this.numberOfItems = 0;
    },
    appendItem(item: unknown) {
      items.push(item);
      this.numberOfItems = items.length;
      return item;
    },
    getItem(index: number) {
      return items[index];
    },
    createSVGTransformFromMatrix(matrix: unknown) {
      const transform = new StubTransform();
      if (matrix) transform.matrix = matrix as StubMatrix;
      return transform;
    },
    consolidate() {
      const last = items[items.length - 1];
      if (last === undefined) return null;
      return last instanceof StubTransform ? last : new StubTransform().setMatrix(last);
    },
  };
}

Object.defineProperty(window.SVGElement.prototype, "transform", {
  configurable: true,
  get(this: SVGElement) {
    let list = transformLists.get(this);
    if (!list) {
      list = makeTransformList();
      transformLists.set(this, list);
    }
    return { baseVal: list };
  },
});

// 文本测量与画布 CTM
const svgPrototype = window.SVGElement.prototype as unknown as Record<string, unknown>;
if (typeof svgPrototype.getBBox !== "function") {
  svgPrototype.getBBox = () => ({ x: 0, y: 0, width: 0, height: 0 });
}
if (typeof svgPrototype.getCTM !== "function") {
  svgPrototype.getCTM = () => new StubMatrix();
}

// jsdom 未实现 elementFromPoint（拖拽 hover 解析 HoverFix._findTargetGfx 走此路径）：
// 恒返回 null → 走无 hover 分支，免掉 VirtualConsole "not implemented" 错误噪声
document.elementFromPoint = () => null;

// path-intersection 经 getAttribute("d") 读路径数据（LabelLink 选中标签连线）：jsdom 部分
// 图元（外置标签 g 等）无 d 属性，原样 null 使 parsePathString 崩（null.length）。缺 d 回落
// 退化线段让相交计算空转（真实浏览器有真路径，测试只求不崩且不画线）
const svgGetAttribute = window.SVGElement.prototype.getAttribute;
window.SVGElement.prototype.getAttribute = function (name: string): string | null {
  const value = svgGetAttribute.call(this, name);
  if (value === null && name === "d") return "M 0 0 L 0 0";
  return value;
};

// jsdom 不实现 SVG 几何属性（SVGRectElement.x / SVGCircleElement.cx 等）：LabelLink
// getElementOutlinePath 直读 outlineShape.x/.cx 真值分流——双双 undefined 时隐式返回
// undefined 路径串 → parsePathString(undefined) → null → isPathCurve(null) 崩。属性 getter
// 读同数字属性（缺属性保持 undefined 语义），数值只求分流真值性正确
for (const key of ["x", "y", "width", "height", "cx", "cy", "r", "rx", "ry"]) {
  Object.defineProperty(window.SVGElement.prototype, key, {
    configurable: true,
    get(this: SVGElement) {
      const raw = svgGetAttribute.call(this, key);
      if (raw === null) return undefined;
      return parseFloat(raw);
    },
  });
}
