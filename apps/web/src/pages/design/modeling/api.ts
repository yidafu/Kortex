// 建模工作台 API 层（Query 键对齐表单设计器核心设计 §2-5 键表；mutation 不入表——本页只读会话解析，
// 写动作深链到各自管线页面）。"/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）。
import { createKortexClient } from "@kortex/api-client";
import { useQuery } from "@tanstack/react-query";

const client = createKortexClient("/api");

export type WoTypeNode = import("@kortex/api-client").components["schemas"]["WoTypeNode"];
export type WoTypeBoundForm = import("@kortex/api-client").components["schemas"]["WoTypeBoundForm"];
export type FormDef = import("@kortex/api-client").components["schemas"]["FormDef"];
export type FormFieldRow = import("@kortex/api-client").components["schemas"]["FormFieldRow"];
export type FormFieldBinding =
  import("@kortex/api-client").components["schemas"]["FormFieldBinding"];

export function useWoTypeTree() {
  return useQuery({
    queryKey: ["wo-type-tree"],
    queryFn: async () => {
      const { data } = await client.GET("/wo-types/tree", { params: { query: { scope: "full" } } });
      return data ?? [];
    },
  });
}

export function useWoTypeBoundForm(typeCode: string | null) {
  return useQuery({
    queryKey: ["wo-type-form", typeCode],
    enabled: typeCode !== null,
    queryFn: async () => {
      const { data } = await client.GET("/wo-types/{typeCode}/form", {
        params: { path: { typeCode: typeCode! } },
      });
      return data ?? null;
    },
  });
}

export function useFormDef(formKey: string | null) {
  return useQuery({
    queryKey: ["form", formKey],
    enabled: formKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}", {
        params: { path: { formKey: formKey! } },
      });
      return data ?? null;
    },
  });
}

export function useFormFields(formKey: string | null) {
  return useQuery({
    queryKey: ["form-fields", formKey],
    enabled: formKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/fields", {
        params: { path: { formKey: formKey! } },
      });
      return data ?? [];
    },
  });
}

export function useFormBindings(formKey: string | null) {
  return useQuery({
    queryKey: ["form-bindings", formKey],
    enabled: formKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/bindings", {
        params: { path: { formKey: formKey! } },
      });
      return data ?? [];
    },
  });
}

/** 树中定位类型节点 + 祖先链（面包屑树位） */
export function locateType(
  tree: readonly WoTypeNode[],
  typeCode: string,
): { node: WoTypeNode; ancestors: WoTypeNode[] } | null {
  const walk = (
    nodes: readonly WoTypeNode[],
    trail: WoTypeNode[],
  ): { node: WoTypeNode; ancestors: WoTypeNode[] } | null => {
    for (const node of nodes) {
      if (node.typeCode === typeCode) return { node, ancestors: trail };
      const hit = walk(node.children ?? [], [...trail, node]);
      if (hit !== null) return hit;
    }
    return null;
  };
  return walk(tree, []);
}
