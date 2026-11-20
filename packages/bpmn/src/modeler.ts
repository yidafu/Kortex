import Modeler from "bpmn-js/lib/Modeler";
import { KortexContextPadModule } from "./context-pad";
import { KortexModdleDescriptor } from "./descriptor";
import { KortexI18nModule } from "./i18n";
import { KortexPaletteModule } from "./palette";
import {
  KORTEX_THEME_BASE_CONFIG,
  KortexThemeModule,
  type KortexRendererConfig,
} from "./kortex-renderer";

export { KORTEX_NAMESPACE_URI, KORTEX_PREFIX } from "./descriptor";
export { zoomFitCanvas } from "./viewer";

export type { Modeler };

export interface CreateModelerOptions {
  /** 挂载容器；不传则创建后手动 attachTo（画布懒加载 chunk 由路由级分割承担） */
  container?: HTMLElement;
  /** 追加的 moddle 扩展（与 kortex 描述符并存，如第三方插件扩展） */
  moddleExtensions?: Record<string, object>;
  /** 画布主题配置（KortexRenderer 装饰渲染器；缺省派生即平台画布主题） */
  theme?: KortexRendererConfig;
}

/** 创建注册了 kortex 扩展描述符 + 画布主题的 bpmn-js 建模器（画布 mount 边界） */
export function createKortexModeler(options: CreateModelerOptions = {}): Modeler {
  return new Modeler({
    container: options.container,
    moddleExtensions: {
      kortex: KortexModdleDescriptor,
      ...options.moddleExtensions,
    },
    // KortexThemeModule 建模器/查看器共用；palette / 上下文板（挂接边界事件）与中文化模块
    // 依赖 create/popupMenu 等仅建模器具备的 service，不可混挂查看器
    additionalModules: [
      KortexThemeModule,
      KortexPaletteModule,
      KortexContextPadModule,
      KortexI18nModule,
    ],
    ...(options.theme ? { kortexRenderer: options.theme } : {}),
    ...KORTEX_THEME_BASE_CONFIG,
  });
}

export interface ImportResult {
  warnings: string[];
}

/** 导入 BPMN XML（草稿/版本原文直读，不经引擎模型重建——往返一致性口径） */
export async function importXml(modeler: Modeler, xml: string): Promise<ImportResult> {
  const { warnings } = await modeler.importXML(xml);
  return { warnings };
}

/** 导出 BPMN XML（含 kortex 扩展属性；format=true 带缩进便于 diff） */
export async function exportXml(modeler: Modeler): Promise<string> {
  const { xml } = await modeler.saveXML({ format: true });
  if (xml === undefined) throw new Error("saveXML 未返回 XML 内容");
  return xml;
}
