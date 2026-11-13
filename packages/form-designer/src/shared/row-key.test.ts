/**
 * 本地行键单测（§2-6 测试要点矩阵 shared/ 行：生成与 reconcile 幂等——长度不齐补尾/截尾
 * 保序复用；键不入线格式的纪律由头注承载，此处验证纯函数行为）。
 */
import { describe, expect, test } from "vitest";
import { newRowKey, reconcileRowKeys } from "./row-key";

describe("newRowKey", () => {
  test("每次生成唯一键（kx-row 前缀可辨）", () => {
    const first = newRowKey();
    const second = newRowKey();
    expect(first).not.toBe(second);
    expect(typeof first).toBe("string");
    expect(first.length).toBeGreaterThan(0);
  });
});

describe("reconcileRowKeys（行键锁步）", () => {
  test("等长原引用返回（渲染期幂等）", () => {
    const keys = ["a", "b", "c"];
    expect(reconcileRowKeys(keys, 3)).toBe(keys);
  });

  test("收缩截尾保序", () => {
    expect(reconcileRowKeys(["a", "b", "c"], 1)).toEqual(["a"]);
  });

  test("增长补尾新键、既有键复用（防 index 键删行错位复用）", () => {
    const grown = reconcileRowKeys(["a", "b"], 4);
    expect(grown).toHaveLength(4);
    expect(grown[0]).toBe("a");
    expect(grown[1]).toBe("b");
    expect(new Set(grown).size).toBe(4);
    expect(reconcileRowKeys(grown, 4)).toBe(grown);
  });

  test("0 行归空集", () => {
    expect(reconcileRowKeys(["a"], 0)).toEqual([]);
  });
});
