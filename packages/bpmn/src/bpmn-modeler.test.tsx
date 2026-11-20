import { render, waitFor } from "@testing-library/react";
import { StrictMode } from "react";
import { describe, expect, test, vi } from "vitest";
import { BpmnModeler } from "./bpmn-modeler";
import { blankProcessXml } from "./blank-diagram";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";
import { STD_APPROVAL_XML } from "./fixtures/std-approval";
import { exportXml, importXml, type Modeler } from "./modeler";

/** 受控 promise（在途导入窗口控制：延迟销毁/串行化断言需要） */
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

describe("@kortex/bpmn BpmnModeler（React 封装冒烟）", () => {
  test("挂载后渲染画布容器并完成样例导入，卸载安全回收", async () => {
    const onCreated = vi.fn();
    const onImported = vi.fn();
    const onImportError = vi.fn();

    const { container, unmount } = render(
      <BpmnModeler
        xml={MINIMAL_PROCESS_XML}
        onCreated={onCreated}
        onImported={onImported}
        onImportError={onImportError}
      />,
    );

    await waitFor(() => {
      expect(container.querySelector(".djs-container")).toBeTruthy();
    });
    await waitFor(() => {
      expect(onImported).toHaveBeenCalled();
    });
    expect(onImportError).not.toHaveBeenCalled();
    expect(onCreated).toHaveBeenCalledTimes(1);

    unmount();
  });

  test("空草稿（xml=undefined）挂载即导入可执行空白模板：root plane + 起始事件可放置", async () => {
    const created: Modeler[] = [];
    const onImported = vi.fn();
    const onImportError = vi.fn();
    const cmdSpy = vi.fn();

    render(
      <BpmnModeler
        xml={undefined}
        onCreated={(modeler) => {
          // onCreated 在装载 effect 之前同步回调，此处挂监听可完整覆盖引导装载全程
          modeler.on("commandStack.changed", cmdSpy);
          created.push(modeler);
        }}
        onImported={onImported}
        onImportError={onImportError}
      />,
    );

    await waitFor(() => {
      expect(onImported).toHaveBeenCalled();
    });
    expect(onImportError).not.toHaveBeenCalled();

    const modeler = created[0];
    const root = modeler
      ?.get<{ getRootElement(): { type?: string } }>("canvas", true)
      .getRootElement();
    expect(root?.type).toBe("bpmn:Process");
    expect(
      modeler
        ?.get<{ get(elementId: string): unknown }>("elementRegistry", true)
        .get("StartEvent_1"),
    ).toBeTruthy();
    // 引导空流程非用户编辑：不触发 commandStack.changed（宿主 dirty 恒 false → 不把引导内容写盘）
    expect(cmdSpy).not.toHaveBeenCalled();
    // 回归：引导模板必须可执行——createDiagram 自带模板 isExecutable=false，草稿保存即被发布校验拒
    const exported = await exportXml(modeler!);
    expect(exported).toContain('isExecutable="true"');
  });

  test('空串（xml=""）与 undefined 同走引导空流程', async () => {
    const created: Modeler[] = [];
    const onImported = vi.fn();
    const onImportError = vi.fn();

    render(
      <BpmnModeler
        xml=""
        onCreated={(modeler) => created.push(modeler)}
        onImported={onImported}
        onImportError={onImportError}
      />,
    );

    await waitFor(() => {
      expect(onImported).toHaveBeenCalled();
    });
    expect(onImportError).not.toHaveBeenCalled();
    const root = created[0]
      ?.get<{ getRootElement(): { type?: string } }>("canvas", true)
      .getRootElement();
    expect(root?.type).toBe("bpmn:Process");
  });

  test("非法 XML 装载失败经 onImportError 上抛（草稿/导入失败不再静默吞）", async () => {
    const onImported = vi.fn();
    const onImportError = vi.fn();

    render(
      <BpmnModeler xml="<this is not bpmn" onImported={onImported} onImportError={onImportError} />,
    );

    await waitFor(() => {
      expect(onImportError).toHaveBeenCalled();
    });
    const error = onImportError.mock.calls[0]?.[0] as Error;
    expect(error).toBeInstanceOf(Error);
    expect(error.message).toBeTruthy();
    expect(onImported).not.toHaveBeenCalled();
  });

  test("StrictMode 双挂载：首实例销毁、末次 onCreated 交付存活实例（导入/导出链路无悬挂引用）", async () => {
    const created: Modeler[] = [];
    const onImported = vi.fn();

    const { container } = render(
      <StrictMode>
        <BpmnModeler
          xml={MINIMAL_PROCESS_XML}
          onCreated={(modeler) => created.push(modeler)}
          onImported={onImported}
        />
      </StrictMode>,
    );

    // dev 构建 StrictMode 双挂载：setup→cleanup→setup，交付的必须是存活实例
    await waitFor(() => {
      expect(onImported).toHaveBeenCalled();
    });
    expect(created.length).toBe(2);

    // 在途导入被清理打断曾是画布空白根因——存活实例必须真实出图
    // （.djs-element > 0，与产物级走查同口径），且容器无残留双画布
    const djsContainers = container.querySelectorAll(".djs-container");
    expect(djsContainers.length).toBe(1);
    await waitFor(() => {
      expect(container.querySelectorAll(".djs-element").length).toBeGreaterThan(0);
    });

    const survivor = created[created.length - 1];
    expect(survivor).toBeDefined();
    if (!survivor) return;
    // 存活实例可继续走手动导入路径，导出往返无损
    await importXml(survivor, STD_APPROVAL_XML);
    const xml = await exportXml(survivor);
    expect(xml).toContain("std-approval");
    // 首实例已被 StrictMode 清理销毁，末实例导入后画布根平面仍在
    expect(
      survivor.get<{ getRootElement(): { type?: string } }>("canvas", true).getRootElement().type,
    ).toBe("bpmn:Process");
  });

  test("xml 变更重导入：新目标串行重导，同 xml 重渲染去重不重导", async () => {
    const created: Modeler[] = [];
    const onImported = vi.fn();
    const SECOND_XML = blankProcessXml("second-draft");

    const { rerender } = render(
      <BpmnModeler
        xml={MINIMAL_PROCESS_XML}
        onCreated={(modeler) => created.push(modeler)}
        onImported={onImported}
      />,
    );
    await waitFor(() => {
      expect(onImported).toHaveBeenCalledTimes(1);
    });

    // 同 xml 重渲染：lastXmlRef 去重，不重导
    rerender(
      <BpmnModeler
        xml={MINIMAL_PROCESS_XML}
        onCreated={(modeler) => created.push(modeler)}
        onImported={onImported}
      />,
    );
    const modeler = created[0]!;
    const importSpy = vi.spyOn(modeler, "importXML");
    rerender(
      <BpmnModeler
        xml={SECOND_XML}
        onCreated={(modeler) => created.push(modeler)}
        onImported={onImported}
      />,
    );
    await waitFor(() => {
      expect(onImported).toHaveBeenCalledTimes(2);
    });
    expect(importSpy).toHaveBeenCalledTimes(1);
    expect(importSpy.mock.calls[0]?.[0]).toBe(SECOND_XML);

    // 再渲染同 xml：仍去重（总导入次数不变）
    rerender(
      <BpmnModeler
        xml={SECOND_XML}
        onCreated={(modeler) => created.push(modeler)}
        onImported={onImported}
      />,
    );
    await waitFor(() => {
      expect(importSpy).toHaveBeenCalledTimes(1);
    });
    expect(onImported).toHaveBeenCalledTimes(2);
  });

  test("卸载即销毁（无在途导入）：destroy 同步调用", async () => {
    const created: Modeler[] = [];
    const onImported = vi.fn();

    const { unmount } = render(
      <BpmnModeler
        xml={MINIMAL_PROCESS_XML}
        onCreated={(modeler) => created.push(modeler)}
        onImported={onImported}
      />,
    );
    // 先等导入 settle（inflight 清空），卸载才走同步销毁分支
    await waitFor(() => {
      expect(onImported).toHaveBeenCalledTimes(1);
    });
    const destroySpy = vi.spyOn(created[0]!, "destroy");
    unmount();
    expect(destroySpy).toHaveBeenCalledTimes(1);
  });

  test("在途导入时卸载：销毁延迟到导入 settle，settle 后不再上抛 onImported", async () => {
    const created: Modeler[] = [];
    const onImported = vi.fn();
    const onImportError = vi.fn();
    const pending = deferred<{ warnings: string[] }>();

    const { unmount } = render(
      <BpmnModeler
        xml={MINIMAL_PROCESS_XML}
        onCreated={(modeler) => {
          // onCreated 先于装载 effect 同步回调，此处替换导入通道即可控住在途窗口
          modeler.importXML = () => pending.promise;
          created.push(modeler);
        }}
        onImported={onImported}
        onImportError={onImportError}
      />,
    );
    expect(created.length).toBe(1);
    const destroySpy = vi.spyOn(created[0]!, "destroy");

    unmount();
    // 在途即销毁会打断导入（画布空白根因）：settle 前不得 destroy
    expect(destroySpy).not.toHaveBeenCalled();

    pending.resolve({ warnings: [] });
    await waitFor(() => {
      expect(destroySpy).toHaveBeenCalledTimes(1);
    });
    // 卸载后 cancelled 位生效：结果不再上抛回调
    expect(onImported).not.toHaveBeenCalled();
    expect(onImportError).not.toHaveBeenCalled();
  });
});
