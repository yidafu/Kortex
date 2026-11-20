import { render, waitFor } from "@testing-library/react";
import { StrictMode } from "react";
import { describe, expect, test, vi } from "vitest";
import type NavigatedViewer from "bpmn-js/lib/NavigatedViewer";
import { BpmnViewer, type ViewerHighlight } from "./bpmn-viewer";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";

/** canvas marker 断言通道（diagram-js Canvas#hasMarker 接受 elementId） */
function hasMarker(viewer: NavigatedViewer, elementId: string, className: string): boolean {
  return viewer
    .get<{
      hasMarker(elementId: string, className: string): boolean;
    }>("canvas", true)
    .hasMarker(elementId, className);
}

describe("@kortex/bpmn BpmnViewer（React 封装冒烟）", () => {
  test("挂载导入后按 highlights 打 marker（当前节点高亮）", async () => {
    const created: NavigatedViewer[] = [];
    const onImportError = vi.fn();
    const highlights: ViewerHighlight[] = [{ elementId: "Start_1", className: "kx-sim-current" }];

    const { unmount } = render(
      <BpmnViewer
        xml={MINIMAL_PROCESS_XML}
        highlights={highlights}
        onCreated={(viewer) => created.push(viewer)}
        onImportError={onImportError}
      />,
    );

    // 高亮重放随导入完成触发（导入重建元素后 marker 才打得上）
    await waitFor(() => {
      const viewer = created[0];
      expect(viewer && hasMarker(viewer, "Start_1", "kx-sim-current")).toBe(true);
    });
    expect(onImportError).not.toHaveBeenCalled();

    unmount();
  });

  test("highlights 切换：旧节点 marker 摘除、新节点打上（模拟推进不残留）", async () => {
    const created: NavigatedViewer[] = [];
    const highlights: ViewerHighlight[] = [{ elementId: "Start_1", className: "kx-sim-current" }];

    const { rerender } = render(
      <BpmnViewer
        xml={MINIMAL_PROCESS_XML}
        highlights={highlights}
        onCreated={(viewer) => created.push(viewer)}
      />,
    );

    await waitFor(() => {
      const viewer = created[0];
      expect(viewer && hasMarker(viewer, "Start_1", "kx-sim-current")).toBe(true);
    });

    // 当前节点推进 Start_1 → Task_1：旧高亮必须摘除（add-only 时代会双高亮残留）
    rerender(
      <BpmnViewer
        xml={MINIMAL_PROCESS_XML}
        highlights={[{ elementId: "Task_1", className: "kx-sim-current" }]}
        onCreated={(viewer) => created.push(viewer)}
      />,
    );
    const viewer = created[0]!;
    await waitFor(() => {
      expect(hasMarker(viewer, "Task_1", "kx-sim-current")).toBe(true);
    });
    expect(hasMarker(viewer, "Start_1", "kx-sim-current")).toBe(false);
  });

  test("highlights 清空（undefined）后旧 marker 全部摘除", async () => {
    const created: NavigatedViewer[] = [];
    const highlights: ViewerHighlight[] = [{ elementId: "Task_1", className: "kx-sim-current" }];

    const { rerender } = render(
      <BpmnViewer
        xml={MINIMAL_PROCESS_XML}
        highlights={highlights}
        onCreated={(viewer) => created.push(viewer)}
      />,
    );

    await waitFor(() => {
      const viewer = created[0];
      expect(viewer && hasMarker(viewer, "Task_1", "kx-sim-current")).toBe(true);
    });

    rerender(
      <BpmnViewer
        xml={MINIMAL_PROCESS_XML}
        highlights={undefined}
        onCreated={(viewer) => created.push(viewer)}
      />,
    );
    const viewer = created[0]!;
    await waitFor(() => {
      expect(hasMarker(viewer, "Task_1", "kx-sim-current")).toBe(false);
    });
  });

  test("StrictMode 双挂载安全回收，存活实例高亮重放", async () => {
    const created: NavigatedViewer[] = [];

    render(
      <StrictMode>
        <BpmnViewer
          xml={MINIMAL_PROCESS_XML}
          highlights={[{ elementId: "End_1", className: "kx-sim-current" }]}
          onCreated={(viewer) => created.push(viewer)}
        />
      </StrictMode>,
    );

    // 末个存活实例上 marker 可用即可（前实例已销毁，marker 断言只对 survivor 生效）
    await waitFor(() => {
      const survivor = created[created.length - 1];
      expect(survivor && hasMarker(survivor, "End_1", "kx-sim-current")).toBe(true);
    });
    expect(created.length).toBe(2);
  });

  test("xml=undefined 等待外部载入不导入，载入后恢复导入（与 modeler 空草稿语义分野）", async () => {
    const created: NavigatedViewer[] = [];
    const onImported = vi.fn();

    const { rerender } = render(
      <BpmnViewer
        xml={undefined}
        onCreated={(viewer) => created.push(viewer)}
        onImported={onImported}
      />,
    );
    // undefined：实例已创建但不导入（等待外部载入），无空白模板引导
    expect(created.length).toBe(1);
    const importSpy = vi.spyOn(created[0]!, "importXML");
    await waitFor(() => {
      expect(importSpy).not.toHaveBeenCalled();
    });
    expect(onImported).not.toHaveBeenCalled();

    rerender(
      <BpmnViewer
        xml={MINIMAL_PROCESS_XML}
        onCreated={(viewer) => created.push(viewer)}
        onImported={onImported}
      />,
    );
    await waitFor(() => {
      expect(onImported).toHaveBeenCalledTimes(1);
    });
    expect(importSpy).toHaveBeenCalledTimes(1);
  });
});
