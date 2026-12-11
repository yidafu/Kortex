// 流程表单工作台会话推导纯函数测试（R15 硬锁 + 矩阵三态 + issue 分组）。
import { describe, expect, it } from "vitest";
import {
  bindingsToMatrix,
  deriveFlowSteps,
  emptyNodeKeys,
  focusStepOf,
  groupIssuesByStep,
  issuesFromReadiness,
  matrixToBindings,
  nextBindingMode,
  readyCountOf,
  readinessMap,
  unboundBlockKeys,
  unlockedThroughOf,
  type ReadinessStep,
} from "./session";

const readiness = (...flags: boolean[]): ReadinessStep[] =>
  flags.map((ready, index) => ({
    step: String(index + 1),
    ready,
    reason: ready ? "" : `步骤${index + 1}未就绪原因`,
  }));

describe("readinessMap（缺步 fail-closed）", () => {
  it("缺步补未就绪占位；命中步原样透传", () => {
    const map = readinessMap([{ step: "2", ready: true, reason: "" }]);
    expect(map["1"]?.ready).toBe(false);
    expect(map["2"]?.ready).toBe(true);
    expect(map["7"]?.ready).toBe(false);
    expect(map["7"]?.reason).toBe("");
  });
});

describe("硬锁解锁位（当前就绪口径——连续就绪前缀）", () => {
  it("空 readiness = 无就绪步", () => {
    expect(readyCountOf([])).toBe(0);
    expect(unlockedThroughOf([])).toBe(0);
    expect(focusStepOf([])).toBe("1");
  });

  it("前缀连续就绪计到断点；后续步锁定", () => {
    const r = readiness(true, true, false, true, true, true, true);
    expect(readyCountOf(r)).toBe(2);
    expect(unlockedThroughOf(r)).toBe(1);
    expect(focusStepOf(r)).toBe("3");
  });

  it("全就绪解锁到步⑦", () => {
    const r = readiness(true, true, true, true, true, true, true);
    expect(readyCountOf(r)).toBe(7);
    expect(unlockedThroughOf(r)).toBe(6);
    expect(focusStepOf(r)).toBe("7");
  });

  it("步①未就绪时仅步①解锁", () => {
    expect(unlockedThroughOf(readiness(false))).toBe(0);
    expect(focusStepOf(readiness(false))).toBe("1");
  });
});

describe("deriveFlowSteps（五态推导 + current 叠加）", () => {
  it("就绪步 done、行动步 current、后续步 todo 携带 reason", () => {
    const r = readiness(true, false, false);
    const steps = deriveFlowSteps(r, "2");
    expect(steps[0]).toMatchObject({ key: "1", state: "done" });
    expect(steps[1]).toMatchObject({ key: "2", state: "current" });
    expect(steps[2]).toMatchObject({ key: "3", state: "todo", reason: "步骤3未就绪原因" });
  });

  it("当前步落在已就绪步 = current（回看重编辑不吞 done 语义位）", () => {
    const steps = deriveFlowSteps(readiness(true, true), "1");
    expect(steps[0]?.state).toBe("current");
    expect(steps[1]?.state).toBe("done");
  });

  it("就绪步携带 note；未就绪步不携 note（提醒语义归就绪态，未就绪归 reason）", () => {
    const r = readiness(true, true, true, true, true, true, true);
    const withNote: ReadinessStep[] = r.map((entry) =>
      entry.step === "7" ? { ...entry, note: "草稿比发布态更新" } : entry,
    );
    expect(deriveFlowSteps(withNote, "7")[7 - 1]).toMatchObject({
      key: "7",
      state: "current",
      note: "草稿比发布态更新",
    });
    const notReady = deriveFlowSteps(
      [{ step: "7", ready: false, reason: "尚未联合发布", note: "脏" }],
      "7",
    );
    expect(notReady[7 - 1]?.note).toBeUndefined();
    expect(notReady[7 - 1]?.reason).toBe("尚未联合发布");
    expect(deriveFlowSteps(readiness(true), "1")[0]?.note).toBeUndefined();
  });
});

describe("矩阵三态循环（— → 展示 → 编辑 → —）", () => {
  it("nextBindingMode 封闭循环", () => {
    expect(nextBindingMode(null)).toBe("VIEW");
    expect(nextBindingMode("VIEW")).toBe("EDIT");
    expect(nextBindingMode("EDIT")).toBeNull();
  });

  it("bindingsToMatrix 过滤非法 mode；matrixToBindings 全量还原节点条目", () => {
    const bindings = [
      {
        nodeKey: "task-a",
        nodeName: "甲",
        nodeType: "userTask",
        blocks: [
          { blockKey: "basic", mode: "EDIT" },
          { blockKey: "x", mode: "BOGUS" },
        ],
      },
    ];
    const matrix = bindingsToMatrix(bindings);
    expect(matrix.get("task-a")?.get("basic")).toBe("EDIT");
    expect(matrix.get("task-a")?.has("x")).toBe(false);
    const out = matrixToBindings(matrix, ["task-a", "task-b"], (key) =>
      key === "task-a" ? "甲" : null,
    );
    expect(out).toHaveLength(2);
    expect(out[0]).toMatchObject({ nodeKey: "task-a", nodeName: "甲", nodeType: "userTask" });
    expect(out[0]?.blocks).toEqual([{ blockKey: "basic", mode: "EDIT" }]);
    expect(out[1]).toMatchObject({ nodeKey: "task-b", nodeName: null, blocks: [] });
  });

  it("未绑块 / 零块节点红标集合", () => {
    const bindings = [
      { nodeKey: "task-a", nodeType: "userTask", blocks: [{ blockKey: "basic", mode: "VIEW" }] },
      { nodeKey: "task-b", nodeType: "userTask", blocks: [] },
    ];
    const matrix = bindingsToMatrix(bindings);
    const blocks = [{ blockKey: "basic" }, { blockKey: "detail" }];
    expect(unboundBlockKeys(blocks, matrix)).toEqual(["detail"]);
    expect(emptyNodeKeys(["task-a", "task-b"], matrix)).toEqual(["task-b"]);
  });
});

describe("issue 分组（步⑦ 通用渲染数据面）", () => {
  it("按 step 升序分组", () => {
    const groups = groupIssuesByStep([
      { checkId: "B", severity: "WARN", step: "5", message: "b" },
      { checkId: "A", severity: "ERROR", step: "2", message: "a" },
      { checkId: "C", severity: "ERROR", step: "5", message: "c" },
    ]);
    expect(groups.map((g) => g.step)).toEqual(["2", "5"]);
    expect(groups[1]?.issues.map((i) => i.checkId)).toEqual(["B", "C"]);
  });

  it("step 越界归入尾组容错", () => {
    const groups = groupIssuesByStep([
      { checkId: "X", severity: "ERROR", step: "99", message: "x" },
    ]);
    expect(groups[0]?.step).toBe("7");
  });

  it("issuesFromReadiness 只产未就绪项（checkId 定步）", () => {
    const issues = issuesFromReadiness(readiness(true, false, true, false, true, true, true));
    expect(issues).toHaveLength(2);
    expect(issues[0]).toMatchObject({
      checkId: "Readiness.Step2",
      severity: "ERROR",
      step: "2",
      message: "步骤2未就绪原因",
    });
    expect(issues[1]?.step).toBe("4");
  });
});
