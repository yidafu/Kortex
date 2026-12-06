import { useEffect, useRef, useState } from "react";
import type NavigatedViewer from "bpmn-js/lib/NavigatedViewer";
import * as stylex from "@stylexjs/stylex";
import { canvasContainerClass, canvasShellStyles } from "./canvas-container";
import { CanvasImportError } from "./canvas-overlay";
import { createKortexViewer, viewerImportXml } from "./viewer";
import { useBpmnLifecycle } from "./use-bpmn-lifecycle";

export interface ViewerHighlight {
  elementId: string;
  /** diagram-js marker 类名（CSS 由宿主样式定型，如 kx-sim-current） */
  className: string;
}

export interface BpmnViewerProps {
  /** 初始/切换载入的 BPMN XML；undefined 表示等待外部载入 */
  xml?: string;
  /** 载入完成后注入的画布高亮（轨迹当前节点 / 流程进度） */
  highlights?: ViewerHighlight[];
  onCreated?: (viewer: NavigatedViewer) => void;
  onImported?: (warnings: string[]) => void;
  onImportError?: (error: Error) => void;
  className?: string;
}

/**
 * bpmn-js 只读查看器 React 封装（NavigatedViewer）：版本读回 / 流程进度画布。
 * 挂载/销毁与 xml 重载生命周期收口同 BpmnModeler（useBpmnLifecycle）；
 * highlight 变化经 canvas marker 增删，导入重建后靠 importSeq 驱动重放。
 */
export function BpmnViewer({
  xml,
  highlights,
  onCreated,
  onImported,
  onImportError,
  className,
}: BpmnViewerProps) {
  // 本轮已打上的 marker（elementId × className）：高亮切换时先摘除不再持有的旧标记，
  // 当前节点推进/进度刷新后旧高亮不残留
  const appliedMarkersRef = useRef<ViewerHighlight[]>([]);
  // 成功导入次数：导入重建元素后 marker 全部丢失，计数变化驱动高亮重放
  const [importSeq, setImportSeq] = useState(0);

  const { containerRef, instanceRef, importError } = useBpmnLifecycle<NavigatedViewer>(
    xml,
    {
      create: createKortexViewer,
      importXml: viewerImportXml,
      // undefined = 等待外部载入（不消费本轮、不记游标）；其余按原样导入
      resolveXml: (raw) => (raw === undefined ? null : raw),
      dedupeKey: (raw) => raw,
      afterImported: () => setImportSeq((seq) => seq + 1),
      onTeardown: () => {
        appliedMarkersRef.current = [];
      },
    },
    { onCreated, onImported, onImportError },
  );

  useEffect(() => {
    const viewer = instanceRef.current;
    if (!viewer) return;
    const canvas = viewer.get<{
      addMarker(elementId: string, className: string): void;
      removeMarker(elementId: string, className: string): void;
    }>("canvas", true);
    const registry = viewer.get<{ get(elementId: string): unknown }>("elementRegistry", true);
    const list = highlights ?? [];
    const nextKeys = new Set(
      list.map(({ elementId, className }) => `${elementId}\u0000${className}`),
    );
    for (const { elementId, className } of appliedMarkersRef.current) {
      if (nextKeys.has(`${elementId}\u0000${className}`)) continue;
      // 导入重建后旧元素可能已不存在，摘除前按注册表守卫
      if (!registry.get(elementId)) continue;
      canvas.removeMarker(elementId, className);
    }
    for (const { elementId, className } of list) {
      if (!registry.get(elementId)) continue;
      canvas.addMarker(elementId, className);
    }
    appliedMarkersRef.current = [...list];
  }, [highlights, xml, importSeq, instanceRef]);

  const shellProps = stylex.props(canvasShellStyles.base);

  return (
    <div
      {...shellProps}
      ref={containerRef}
      className={canvasContainerClass(className, shellProps.className)}
    >
      {importError && <CanvasImportError />}
    </div>
  );
}
