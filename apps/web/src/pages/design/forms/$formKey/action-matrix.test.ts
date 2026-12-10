// 动作状态矩阵单测：三态 × 定稿标记 → 按钮可用性 / 画布只读（唯一判定点，页面与元条共用）。
import { describe, expect, test } from "vitest";
import { designerActionMatrix } from "./action-matrix";

describe("designerActionMatrix（设计器动作门禁）", () => {
  test("DRAFT 未定稿：全写动作开放，无启停", () => {
    expect(designerActionMatrix("DRAFT", false)).toEqual({
      readOnly: false,
      canSave: true,
      canPreview: true,
      canSchemaIo: true,
      canVersions: true,
      canSaveAs: true,
      canFinalize: true,
      canPublish: true,
      canDisable: false,
      canEnable: false,
    });
  });

  test("PUBLISHED：可保存下一版草稿、可停用；已定稿则定稿按钮置灰", () => {
    const open = designerActionMatrix("PUBLISHED", false);
    expect(open.canSave).toBe(true);
    expect(open.canPublish).toBe(true);
    expect(open.canDisable).toBe(true);
    expect(open.canEnable).toBe(false);
    expect(open.canFinalize).toBe(true);

    const finalized = designerActionMatrix("PUBLISHED", true);
    expect(finalized.canFinalize).toBe(false);
    expect(finalized.readOnly).toBe(false);
  });

  test("DISABLED：只读 + 仅启用可写；保存/发布/定稿全禁", () => {
    const matrix = designerActionMatrix("DISABLED", false);
    expect(matrix).toMatchObject({
      readOnly: true,
      canSave: false,
      canPublish: false,
      canFinalize: false,
      canDisable: false,
      canEnable: true,
      canPreview: true,
      canSchemaIo: true,
      canVersions: true,
      canSaveAs: true,
    });
  });
});
