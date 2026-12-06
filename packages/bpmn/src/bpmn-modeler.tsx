import type Modeler from "bpmn-js/lib/Modeler";
import * as stylex from "@stylexjs/stylex";
import { blankProcessXml } from "./blank-diagram";
import { canvasContainerClass, canvasShellStyles } from "./canvas-container";
import { CanvasImportError } from "./canvas-overlay";
import { createKortexModeler, importXml } from "./modeler";
import { useBpmnLifecycle } from "./use-bpmn-lifecycle";

export interface BpmnModelerProps {
  /**
   * 初始/切换载入的 BPMN XML（草稿原文直读）；undefined/空串 = 空草稿 → 导入可执行空白模板
   * 建引导空流程（无根平面时 palette 的创建手势整体失效）。
   * 不用 bpmn-js createDiagram：其自带模板 isExecutable=false，草稿保存即被发布校验拒绝。
   */
  xml?: string;
  onCreated?: (modeler: Modeler) => void;
  onImported?: (warnings: string[]) => void;
  onImportError?: (error: Error) => void;
  className?: string;
}

/** modeler 侧生命周期装配：空草稿归一（undefined/空串 → 可执行空白模板）+ 归一去重键 */
const modelerLifecycle = {
  create: createKortexModeler,
  importXml,
  resolveXml: (raw: string | undefined): string => {
    const target = raw ?? "";
    return target === "" ? blankProcessXml() : target;
  },
  dedupeKey: (raw: string | undefined) => raw ?? "",
};

/**
 * bpmn-js 建模器 React 封装（mount 边界，原仓趟通口径移植）：
 * 挂载/销毁与 xml 重载生命周期（StrictMode 守卫/导入串行化/所有权守卫）收口于 useBpmnLifecycle。
 */
export function BpmnModeler({
  xml,
  onCreated,
  onImported,
  onImportError,
  className,
}: BpmnModelerProps) {
  const { containerRef, importError } = useBpmnLifecycle<Modeler>(xml, modelerLifecycle, {
    onCreated,
    onImported,
    onImportError,
  });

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
