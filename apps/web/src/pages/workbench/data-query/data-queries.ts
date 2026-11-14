// 数据查询 Query 组合（§4-1 键族：["data-tables"] / ["data-schema", table] /
// ["data-rows", table, applied, page]——applied/page 变更自然换键不主动失效）。
// 表清单走 design 客户端 /tables（kx_table_registry 清单读面）；schema / rows 走
// runtime 门面（runtime-client）。
import type { components } from "@kortex/api-client";
import { createKortexClient } from "@kortex/api-client";
import { useQuery, keepPreviousData } from "@tanstack/react-query";
import { getTableSchema, queryTableRows, type DataRowCondition } from "../runtime-client";

const designClient = createKortexClient("/api");

type TableEntry = components["schemas"]["TableEntry"];

/** 表族树投影（MAIN 根 + 从表 / 关联 / 自管挂载组；parentTable 精确挂载待 schema
 *  parentTable 数据回路——TableEntry 无 parent 列，一期按 role 分组最小形态，挂账） */
export interface TableTreeModel {
  mains: TableEntry[];
  children: TableEntry[];
}

export function buildTableTree(entries: readonly TableEntry[]): TableTreeModel {
  return {
    mains: entries.filter((entry) => entry.role === "MAIN"),
    children: entries.filter((entry) => entry.role !== "MAIN"),
  };
}

export function useDataTableList() {
  return useQuery({
    queryKey: ["data-tables"],
    queryFn: async () => {
      const { data } = await designClient.GET("/tables", {
        params: { query: { page: 1, size: 200 } },
      });
      return data?.items ?? [];
    },
    retry: false,
    staleTime: 60_000,
  });
}

export function useDataSchema(tableName: string | null) {
  return useQuery({
    queryKey: ["data-schema", tableName],
    enabled: tableName !== null,
    queryFn: () => getTableSchema(tableName!),
    retry: false,
    staleTime: 60_000,
  });
}

export function useDataRows(options: {
  tableName: string | null;
  applied: readonly DataRowCondition[];
  page: number;
  pageSize: number;
}) {
  const { tableName, applied, page, pageSize } = options;
  return useQuery({
    // applied 数组身份稳定（apply 事件快照）——同 applied 同页不重取
    queryKey: ["data-rows", tableName, applied, page],
    enabled: tableName !== null,
    queryFn: () =>
      queryTableRows(tableName!, page, pageSize, {
        ...(applied.length > 0 ? { conditions: [...applied] } : {}),
      }),
    placeholderData: keepPreviousData,
    retry: false,
  });
}
