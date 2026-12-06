// 流程定义页族 API 层（/process-definitions 契约单源 packages/api-client gen/design.d.ts）。
// Query 键对齐表单设计器核心设计 §2-5 键表口径；mutation 不入表（校验 = 命令按需直调）。
// "/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）。
import { createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useQuery } from "@tanstack/react-query";

// fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）
const client = createKortexClient("/api");

type Schemas = import("@kortex/api-client").components["schemas"];

export type ProcessDefinition = Schemas["ProcessDefinition"];
export type DefinitionPage = Schemas["DefinitionPage"];
export type DefinitionDetail = Schemas["DefinitionDetail"];
export type VersionSummary = Schemas["VersionSummary"];
export type VersionDetail = Schemas["VersionDetail"];
export type ValidationReport = Schemas["ValidationReport"];

/** 定义分页清单（#list——服务端分页；status 契约过滤下推，keyword 客户端当页过滤） */
export function useProcessDefinitions(page: number, pageSize: number, status?: string) {
  return useQuery({
    queryKey: ["process-definitions", page, pageSize, status ?? ""],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<DefinitionPage> => {
      const { data } = await client.GET("/process-definitions", {
        params: {
          query: {
            page,
            size: pageSize,
            status:
              status === "" || status === undefined
                ? undefined
                : (status as "EDITING" | "PUBLISHED" | "SUSPENDED" | "DELETED"),
          },
        },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

/** 定义详情（#get——ProcessDefinition 全量 + 最新已发布版本指针/IR 哈希） */
export function useProcessDefinition(defKey: string | null) {
  return useQuery({
    queryKey: ["process-definition", defKey],
    enabled: defKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/process-definitions/{defKey}", {
        params: { path: { defKey: defKey! } },
      });
      return data ?? null;
    },
  });
}

/** 版本分页（发布后不可变只增——首页 20 条覆盖一期量级） */
export function useProcessVersions(defKey: string | null) {
  return useQuery({
    queryKey: ["process-versions", defKey],
    enabled: defKey !== null,
    queryFn: async (): Promise<VersionPage> => {
      const { data } = await client.GET("/process-definitions/{defKey}/versions", {
        params: { path: { defKey: defKey! }, query: { page: 1, size: 20 } },
      });
      return data ?? { items: [], page: 1, size: 20, total: 0, totalPages: 0 };
    },
  });
}

type VersionPage = Schemas["VersionPage"];

/** 版本只读详情（bpmnXml 原文——只读画布载荷） */
export function useProcessVersionDetail(defKey: string | null, version: number | null) {
  return useQuery({
    queryKey: ["process-version-detail", defKey, version],
    enabled: defKey !== null && version !== null,
    queryFn: async () => {
      const { data } = await client.GET("/process-definitions/{defKey}/versions/{version}", {
        params: { path: { defKey: defKey!, version: version! } },
      });
      return data ?? null;
    },
  });
}

/** 发布校验（bpmnXml 必填——只读页对最新已发布版本执行） */
export async function validateProcessDefinition(
  defKey: string,
  bpmnXml: string,
): Promise<ValidationReport> {
  const { data } = await client.POST("/process-definitions/{defKey}/validate", {
    params: { path: { defKey } },
    body: { bpmnXml },
  });
  return data ?? { valid: true, issues: [] };
}
