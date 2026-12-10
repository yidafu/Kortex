/**
 * 本地行键单测（测试要点矩阵 shared/ 行：生成与 reconcile 幂等——长度不齐补尾/截尾
 * 保序复用；键不入线格式的纪律由头注承载，此处验证纯函数行为）。
 */
import { describe, expect, test } from "vitest";
import { newRowKey, reconcileRowKeys } from "./row-key";

describe("newRowKey", () => {
  test("每次生成唯一非空键（两分支形态：randomUUID 或 kx-row- 回落）", () => {
    const first = newRowKey();
    const second = newRowKey();
    expect(first).not.toBe(second);
    expect(typeof first).toBe("string");
    expect(first.length).toBeGreaterThan(0);
    // 名实如实：原用例名声称「kx-row 前缀可辨」，但生产 row-key.ts:11 只在**回落分支**
    // （:12）加该前缀；jsdom 提供 crypto.randomUUID 时本用例走 :11 的 UUID 分支（无前缀）。
    // 此正则同时容纳两分支形态（UUID v4 = 36 字符十六进制+连字符；回落串以 kx-row- 起头）。
    // 登记缺口：回落分支的 kx-row- 前缀未被单独钉死——驱动该分支须摘除
    // globalThis.crypto.randomUUID（vi.stubGlobal("crypto", …)），而本机 pnpm install 失败、
    // 无法验证 stub/复原在 jsdom 下的可靠性（crypto 为只读 getter 时 defineProperty 语义存疑），
    // 按「不可验证即不留红」不写该例。
    expect(first).toMatch(/^([0-9a-f-]{36}|kx-row-)/);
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
