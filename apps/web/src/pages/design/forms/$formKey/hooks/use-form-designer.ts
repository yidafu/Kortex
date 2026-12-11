// 工作台数据管线（状态树前两行代码化——serverSchema / 本地编辑态 / dirty / appliedJson 指纹
// 防覆盖；保存 = 单次 PUT /forms/{formKey}/draft：fields 整批 + 块目录变更时的合并 layout +
// 当前绑定全量（含主表/容器声明行），服务端单事务 + 单次 kx_form_def.version_no CAS——
// 任一面失败整批回滚，不再出现「字段已存、布局未存」的中间态）。
// 绑定草稿暂存 = state 承载（独立暂存非 fieldConfig 通道）；保存走 mutation variables
// 携最新草稿（React Compiler immutability 纪律——事件回调内零 ref.current 写入）。
import {
  applyFieldSpans,
  fieldsToRows,
  fieldSpansOf,
  filterDeprecatedRows,
  pruneBindings,
  rowsToFields,
  type FormFieldRow,
} from "@kortex/form-designer";
import type { FormDesignSchema } from "@kortex/form-runtime";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ApiError, createKortexClient } from "@kortex/api-client";
import { toast } from "@kortex/ui";
import { layoutBlocksOf, layoutFieldSpansOf } from "../../../../../lib/designer-preview";

const client = createKortexClient("/api");

/**
 * 读侧字段组装：GET /forms/{formKey}/fields 返回**含废弃行**（键永不复用，服务端
 * includeDeprecated=true），设计器只呈现存活行。漏掉这层过滤会让「删除字段 → 保存」
 * 在刷新后把废弃行按活字段重新挂回画布，且再次保存撞服务端「已废弃字段键不可复用」。
 */
export function toDesignerFields(rows: readonly FormFieldRow[]): FormDesignSchema["fields"] {
  return rowsToFields(filterDeprecatedRows(rows));
}

/** 保存失败呈现面（ApiError 的 42201 字段级明细不再被吞——逐字段可点击定位） */
export interface SaveFailureIssue {
  field: string;
  message: string;
}

export interface SaveFailure {
  message: string;
  issues: readonly SaveFailureIssue[];
}

export function saveFailureOf(error: unknown): SaveFailure {
  if (error instanceof ApiError) {
    if (error.code === 40922) {
      return {
        message: "保存冲突：表单已被他人修改，请刷新后重试（不自动合并）",
        issues: [],
      };
    }
    return {
      message: `保存失败（${error.code}）：${error.message}`,
      issues: error.issues.map((issue) => ({ field: issue.field, message: issue.message })),
    };
  }
  return {
    message: `保存失败：${error instanceof Error ? error.message : String(error)}`,
    issues: [],
  };
}

/** 绑定行（design.yaml FormFieldBinding 同构——apps 层独立读写，storage 卡经 ctx 消费） */
export interface FormBindingRow {
  fieldKey: string;
  tableName: string;
  columnName: string;
}

/** 绑定草稿暂存（rows = 现值；dirty = 改动未落盘；seeded = 所对齐的服务端行集身份） */
interface BindingsStage {
  rows: FormBindingRow[];
  dirty: boolean;
  seeded: FormBindingRow[];
}

export function useFormDesigner(formKey: string) {
  const queryClient = useQueryClient();
  const form = useQuery({
    queryKey: ["form", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}", { params: { path: { formKey } } });
      return data ?? null;
    },
  });
  const fields = useQuery({
    queryKey: ["form-fields", formKey],
    queryFn: async (): Promise<FormFieldRow[]> => {
      const { data } = await client.GET("/forms/{formKey}/fields", {
        params: { path: { formKey } },
      });
      return (data ?? []) as FormFieldRow[];
    },
  });
  const bindings = useQuery({
    queryKey: ["form-bindings", formKey],
    queryFn: async (): Promise<FormBindingRow[]> => {
      const { data } = await client.GET("/forms/{formKey}/bindings", {
        params: { path: { formKey } },
      });
      return (data ?? []) as FormBindingRow[];
    },
  });
  // 块目录（R13 C7：layout 行 blocks 段——设计器画布分节 + 发布校验 Check13 权威）
  const layout = useQuery({
    queryKey: ["form-layout", formKey],
    queryFn: async (): Promise<Record<string, unknown>> => {
      const { data } = await client.GET("/forms/{formKey}/layout", {
        params: { path: { formKey } },
      });
      return data ?? {};
    },
  });

  const [schema, setSchema] = useState<FormDesignSchema | null>(null);
  const dirtyRef = useRef(false);
  const [dirty, setDirty] = useState(false);
  const appliedJson = useRef<string | null>(null);

  // 块列数 / 字段跨列随 layout 树到达：列数进 blocks，span 合并回字段树（不在字段行里持久化）
  const serverSpans = useMemo(() => layoutFieldSpansOf(layout.data), [layout.data]);
  const serverFields = useMemo(
    () => applyFieldSpans(toDesignerFields(fields.data ?? []), serverSpans),
    [fields.data, serverSpans],
  );
  const serverBlocks = useMemo(() => layoutBlocksOf(layout.data), [layout.data]);
  const serverSchemaJson = JSON.stringify({ fields: serverFields, blocks: serverBlocks });

  // appliedJson 指纹双闸：远端同值不重挂；dirty 期不覆写本地编辑（指纹含块目录）
  useEffect(() => {
    if (!dirtyRef.current && appliedJson.current !== serverSchemaJson) {
      appliedJson.current = serverSchemaJson;
      setSchema({ fields: serverFields, blocks: serverBlocks });
    }
  }, [serverSchemaJson, serverFields, serverBlocks]);

  const change = useCallback((next: FormDesignSchema) => {
    setSchema(next);
    dirtyRef.current = true;
    setDirty(true);
  }, []);

  // 绑定草稿暂存（storage 卡三分段经 ctx 写入——独立暂存非 fieldConfig 通道）。
  // 服务端到达对齐 = 渲染期幂等守卫派生（React 认可惯用法「adjusting state when props change」——
  // effect 内 setState 被 oxlint set-state-in-effect 拒，处置表的 effect 变体不可用即此）。
  // 读侧同样裁剪（删字段/容器后服务端可能残留悬空行；fields 未就绪时不裁，避免把未加载态清空）
  const serverRows = useMemo(
    () =>
      fields.isSuccess ? pruneBindings(serverFields, bindings.data ?? []) : (bindings.data ?? []),
    [fields.isSuccess, serverFields, bindings.data],
  );
  const [bindingsStage, setBindingsStage] = useState<BindingsStage>({
    rows: serverRows,
    dirty: false,
    seeded: serverRows,
  });
  if (!bindingsStage.dirty && bindingsStage.seeded !== serverRows) {
    setBindingsStage({ rows: serverRows, dirty: false, seeded: serverRows });
  }
  const changeBindings = useCallback((next: FormBindingRow[]) => {
    setBindingsStage((prev) => ({ rows: next, dirty: true, seeded: prev.seeded }));
    dirtyRef.current = true;
    setDirty(true);
  }, []);

  const save = useMutation({
    mutationFn: async (vars: {
      schema: FormDesignSchema;
      bindings: readonly FormBindingRow[];
      serverLayoutJson: string;
      layoutRaw: Record<string, unknown> | null;
      bindingsReady: boolean;
    }) => {
      const body: {
        fields: FormFieldRow[];
        layout?: Record<string, unknown>;
        bindings?: FormBindingRow[];
      } = { fields: fieldsToRows(vars.schema.fields) };
      // 块目录 / 跨列变更才写 layout：并入读回现值，避免整树替换把其它布局键清掉（JSON 同值跳过）
      const spans = fieldSpansOf(vars.schema.fields);
      if (
        vars.layoutRaw !== null &&
        JSON.stringify({ blocks: vars.schema.blocks ?? [], spans }) !== vars.serverLayoutJson
      ) {
        body.layout = {
          ...vars.layoutRaw,
          blocks: vars.schema.blocks ?? [],
          fieldSpans: spans,
        };
      }
      // 绑定全量上送（含声明行）：保证首次选表声明落库，并顺带清掉删字段后的悬空行。
      // 未加载时省略（undefined）——绝不能拿空数组把服务端绑定清空。
      if (vars.bindingsReady) {
        body.bindings = pruneBindings(vars.schema.fields, vars.bindings);
      }
      await client.PUT("/forms/{formKey}/draft", { params: { path: { formKey } }, body });
    },
    onSuccess: () => {
      dirtyRef.current = false;
      setDirty(false);
      appliedJson.current = null;
      setBindingsStage((prev) => ({ rows: prev.rows, dirty: false, seeded: prev.seeded }));
      void queryClient.invalidateQueries({ queryKey: ["form", formKey] });
      void queryClient.invalidateQueries({ queryKey: ["form-fields", formKey] });
      void queryClient.invalidateQueries({ queryKey: ["form-layout", formKey] });
      void queryClient.invalidateQueries({ queryKey: ["form-bindings", formKey] });
    },
    onError: (error) => {
      // 40922 / 42201 分别呈现（冲突不自动合并；字段级明细进横幅可点击定位）
      toast(saveFailureOf(error).message, "danger");
      void queryClient.invalidateQueries({ queryKey: ["form-fields", formKey] });
      void queryClient.invalidateQueries({ queryKey: ["form-layout", formKey] });
      void queryClient.invalidateQueries({ queryKey: ["form-bindings", formKey] });
    },
  });

  /** 脏草稿先落盘（保存/发布/定稿/另存四处同口径——flush 失败即中止本次动作） */
  const flushDraft = useCallback(async () => {
    if (!dirtyRef.current) return;
    await save.mutateAsync({
      schema: schema ?? { fields: [] },
      bindings: bindingsStage.rows,
      serverLayoutJson: JSON.stringify({ blocks: serverBlocks, spans: serverSpans }),
      layoutRaw: layout.data ?? null,
      bindingsReady: bindings.data !== undefined,
    });
  }, [save, schema, bindingsStage, serverBlocks, serverSpans, layout.data, bindings.data]);

  return {
    form: form.data,
    fieldsLoading: fields.isLoading,
    schema,
    serverFields,
    serverBlocks,
    bindings: bindings.data ?? [],
    bindingsDraft: bindingsStage.rows,
    changeBindings,
    dirty,
    saving: save.isPending,
    saveFailure: save.error === null ? null : saveFailureOf(save.error),
    change,
    save: () => {
      if (schema === null) return;
      void save
        .mutateAsync({
          schema,
          bindings: bindingsStage.rows,
          serverLayoutJson: JSON.stringify({ blocks: serverBlocks, spans: serverSpans }),
          layoutRaw: layout.data ?? null,
          bindingsReady: bindings.data !== undefined,
        })
        .catch(() => undefined);
    },
    flushDraft,
  };
}
