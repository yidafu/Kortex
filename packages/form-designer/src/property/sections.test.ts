/**
 * 分节目录纯函数测试（§2-10 分节折叠——折叠键 / 默认展开集 / 持久化三件事唯一出处的
 * 行为锚）：13 分节封闭集 / 默认展开集 = 基本信息·组件·数据绑定 / 装载 merge 与损坏回默认 /
 * 未知键逐条忽略 / 持久化与容忍（配额满不抛）。
 */

import { describe, expect, test } from "vitest";
import {
  PROPERTY_SECTIONS,
  PROPERTY_SECTIONS_STORAGE_KEY,
  defaultSectionFolds,
  loadSectionFolds,
  persistSectionFolds,
} from "./sections";

function fakeStorage(initial: Record<string, string> = {}, broken = false): Storage {
  const map = new Map(Object.entries(initial));
  return {
    length: map.size,
    clear: () => {
      map.clear();
    },
    getItem: (key: string) => (broken ? undefined : (map.get(key) ?? null)),
    key: (index: number) => [...map.keys()][index] ?? null,
    removeItem: (key: string) => {
      map.delete(key);
    },
    setItem: (key: string, value: string) => {
      if (broken) throw new DOMException("quota", "QuotaExceededError");
      map.set(key, value);
    },
  } as Storage;
}

describe("PROPERTY_SECTIONS（分节目录——唯一出处）", () => {
  test("13 分节封闭集：键即 CardShell sectionKey 词表", () => {
    expect(PROPERTY_SECTIONS.map((section) => section.key)).toEqual([
      "basic",
      "widget",
      "dict",
      "default",
      "storage",
      "options",
      "validation",
      "linkage",
      "compute",
      "agg",
      "semantic.role",
      "semantic.sensitive",
      "config",
    ]);
  });

  test("默认展开集 = 基本信息 / 组件 / 数据绑定三节（编辑主链常开）", () => {
    const folds = defaultSectionFolds();
    expect(Object.keys(folds)).toHaveLength(13);
    expect(
      PROPERTY_SECTIONS.filter((section) => folds[section.key] === true).map(
        (section) => section.key,
      ),
    ).toEqual(["basic", "widget", "storage"]);
  });
});

describe("loadSectionFolds（装载：默认集 merge 持久档）", () => {
  test("无持久档 / 无 storage → 默认集", () => {
    expect(loadSectionFolds(fakeStorage())).toEqual(defaultSectionFolds());
    expect(loadSectionFolds(undefined)).toEqual(defaultSectionFolds());
  });

  test("合法档 merge：折叠态覆盖默认值", () => {
    const storage = fakeStorage({
      [PROPERTY_SECTIONS_STORAGE_KEY]: JSON.stringify({ basic: false, validation: true }),
    });
    const folds = loadSectionFolds(storage);
    expect(folds.basic).toBe(false);
    expect(folds.validation).toBe(true);
    expect(folds.widget).toBe(true); // 未触达键保默认
  });

  test("损坏 JSON / 非对象档 → 回默认", () => {
    expect(loadSectionFolds(fakeStorage({ [PROPERTY_SECTIONS_STORAGE_KEY]: "{bad json" }))).toEqual(
      defaultSectionFolds(),
    );
    expect(loadSectionFolds(fakeStorage({ [PROPERTY_SECTIONS_STORAGE_KEY]: "[1,2]" }))).toEqual(
      defaultSectionFolds(),
    );
    expect(loadSectionFolds(fakeStorage({ [PROPERTY_SECTIONS_STORAGE_KEY]: "null" }))).toEqual(
      defaultSectionFolds(),
    );
  });

  test("未知键 / 非布尔值逐条忽略（合法条目保留）", () => {
    const storage = fakeStorage({
      [PROPERTY_SECTIONS_STORAGE_KEY]: JSON.stringify({
        bogus: true,
        validation: "yes",
        linkage: false,
      }),
    });
    const folds = loadSectionFolds(storage);
    expect(folds.linkage).toBe(false);
    expect("bogus" in folds).toBe(false);
    expect(folds.validation).toBe(false); // "yes" 非布尔被忽略 → 默认收起
  });
});

describe("persistSectionFolds（持久化：事件回调内写，容忍失败）", () => {
  test("写入可回读（round-trip）", () => {
    const storage = fakeStorage();
    const folds = { ...defaultSectionFolds(), validation: true };
    persistSectionFolds(folds, storage);
    expect(loadSectionFolds(storage)).toEqual(folds);
  });

  test("配额满 / 访问异常不抛（记忆退化为会话态）", () => {
    expect(() => persistSectionFolds(defaultSectionFolds(), fakeStorage({}, true))).not.toThrow();
    expect(() => persistSectionFolds(defaultSectionFolds(), undefined)).not.toThrow();
  });
});
