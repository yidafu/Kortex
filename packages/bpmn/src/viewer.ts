import NavigatedViewer from "bpmn-js/lib/NavigatedViewer";
import { KortexModdleDescriptor } from "./descriptor";
import { KORTEX_THEME_BASE_CONFIG, KortexThemeModule } from "./kortex-renderer";

export type { NavigatedViewer };

export interface CreateViewerOptions {
  /** 挂载容器；不传则创建后手动 attachTo */
  container?: HTMLElement;
  /** 追加的 moddle 扩展（与 kortex 描述符并存） */
  moddleExtensions?: Record<string, object>;
}

/**
 * 创建注册了 kortex 扩展描述符 + 画布主题的只读查看器（NavigatedViewer：缩放/平移可拖、
 * 无编辑面）——版本读回、轨迹呈现、流程进度画布共用，不承载草稿编辑。
 */
export function createKortexViewer(options: CreateViewerOptions = {}): NavigatedViewer {
  return new NavigatedViewer({
    container: options.container,
    moddleExtensions: {
      kortex: KortexModdleDescriptor,
      ...options.moddleExtensions,
    },
    additionalModules: [KortexThemeModule],
    ...KORTEX_THEME_BASE_CONFIG,
  });
}

/** 查看器导入 BPMN XML（草稿/版本原文直读，与建模器同口径） */
export async function viewerImportXml(
  viewer: NavigatedViewer,
  xml: string,
): Promise<{ warnings: string[] }> {
  const { warnings } = await viewer.importXML(xml);
  return { warnings };
}

/** 导入后视图适配：全图居中缩放至可视区（viewer/modeler 共用，画布形态） */
export function zoomFitCanvas(diagram: { get<T>(name: string, strict: boolean): T }): void {
  const canvas = diagram.get<{ zoom(fit: string, bbox?: string): void }>("canvas", true);
  canvas.zoom("fit-viewport", "auto");
}

/** 画布标记注入（diagram-js marker 类，CSS 按 `.类名:not(.djs-connection)` 定型） */
export function setViewerMarkers(
  viewer: NavigatedViewer,
  highlights: ReadonlyArray<{ elementId: string; className: string }>,
): void {
  const canvas = viewer.get<{
    addMarker(elementId: string, className: string): void;
    removeMarker(elementId: string, className: string): void;
  }>("canvas", true);
  const registry = viewer.get<{
    get(elementId: string): unknown;
  }>("elementRegistry", true);
  for (const { elementId, className } of highlights) {
    if (!registry.get(elementId)) continue;
    canvas.addMarker(elementId, className);
  }
}
