// 设计器动作状态矩阵（FormStatus 三态 × 定稿标记的唯一判定点）：
// 前端不复制后端状态机——这里只决定「按钮可不可点 / 画布是否只读」，真正的拒绝仍由服务端权威。
// DISABLED = 只读（画布 inert + 写动作全禁，仅留 启用/预览/版本/另存/导入导出）；
// 已定稿 = 仅锁「定稿」按钮并提示再保存会重置标记（后端 save 语义即如此，不锁画布）。

export interface DesignerActionMatrix {
  readonly readOnly: boolean;
  readonly canSave: boolean;
  readonly canPreview: boolean;
  readonly canSchemaIo: boolean;
  readonly canVersions: boolean;
  readonly canSaveAs: boolean;
  readonly canFinalize: boolean;
  readonly canPublish: boolean;
  readonly canDisable: boolean;
  readonly canEnable: boolean;
}

export function designerActionMatrix(
  status: string,
  fieldsFinalized: boolean,
): DesignerActionMatrix {
  const disabled = status === "DISABLED";
  const published = status === "PUBLISHED";
  const writable = !disabled;
  return {
    readOnly: disabled,
    canSave: writable,
    canPreview: true,
    canSchemaIo: true,
    canVersions: true,
    canSaveAs: true,
    canFinalize: writable && !fieldsFinalized,
    canPublish: writable,
    canDisable: published,
    canEnable: disabled,
  };
}
