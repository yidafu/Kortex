// 最近发起 chips 纯函数测试（localStorage 定长去重前列——§2-11-⑫）。
import { beforeEach, describe, expect, it } from "vitest";
import { readRecents, writeRecent, type RecentLaunch } from "./recent";

const entry = (typeCode: string): RecentLaunch => ({
  typeCode,
  name: `类型${typeCode}`,
  formKey: `f-${typeCode}`,
});

beforeEach(() => {
  localStorage.clear();
});

describe("readRecents / writeRecent", () => {
  it("空存储读取恒空数组（解析失败容错）", () => {
    expect(readRecents()).toEqual([]);
    localStorage.setItem("kortex.workbench.launch.recent", "{broken");
    expect(readRecents()).toEqual([]);
  });

  it("写入置顶且按 typeCode 去重", () => {
    writeRecent(entry("60100"));
    writeRecent(entry("20100"));
    writeRecent(entry("60100"));
    const list = readRecents();
    expect(list.map((item) => item.typeCode)).toEqual(["60100", "20100"]);
  });

  it("定长上限 8（先进先出淘汰）", () => {
    for (let index = 0; index < 10; index += 1) {
      writeRecent(entry(`t${index}`));
    }
    const list = readRecents();
    expect(list).toHaveLength(8);
    expect(list[0]!.typeCode).toBe("t9");
    expect(list[7]!.typeCode).toBe("t2");
  });
});
