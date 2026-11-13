/** 测试fixtures：渲染包构造辅助（原仓 fixtures.ts 同位——包内测试共用，不进导出面） */

import type {
  FormBlockDef,
  FormFieldDef,
  LayoutSnapshot,
  LinkageRule,
  RenderPackage,
} from "./contract/schema";

export function fieldOf(partial: Partial<FormFieldDef> & Pick<FormFieldDef, "key">): FormFieldDef {
  const { label, ...rest } = partial;
  return {
    dataType: "string",
    widget: "input",
    ...rest,
    label: label ?? rest.key,
  };
}

export function pkgOf(options?: {
  fields?: FormFieldDef[];
  layout?: LayoutSnapshot;
  blocks?: FormBlockDef[];
  main?: Record<string, unknown>;
  subtables?: RenderPackage["data"]["subtables"];
  linkage?: LinkageRule[];
  editableFields?: string[];
  displayFields?: string[];
  isHandler?: boolean;
  viewMode?: RenderPackage["nodeContext"]["viewMode"];
  rowOperations?: RenderPackage["nodeContext"]["rowOperations"];
  maskPolicy?: RenderPackage["maskPolicy"];
  dictRefs?: RenderPackage["dictRefs"];
  comment?: RenderPackage["nodeContext"]["comment"];
}): RenderPackage {
  const fields = options?.fields ?? [];
  const editable =
    options?.editableFields ??
    (options?.isHandler === false ? [] : fields.map((field) => field.key));
  return {
    bindingRef: { processDefKey: "p1", processVersion: 1, nodeKey: "n1" },
    formRef: { formKey: "f1", formVersion: 1, schemaVersion: 1 },
    nodeContext: {
      viewMode: options?.viewMode ?? "TASK",
      isHandler: options?.isHandler ?? true,
      displayFields: options?.displayFields ?? [],
      editableFields: editable,
      rowOperations: options?.rowOperations,
      comment: options?.comment,
    },
    form: { layout: options?.layout, blocks: options?.blocks, fields },
    data: {
      main: options?.main ?? {},
      subtables: options?.subtables,
    },
    linkage: options?.linkage,
    maskPolicy: options?.maskPolicy,
    dictRefs: options?.dictRefs,
  };
}
