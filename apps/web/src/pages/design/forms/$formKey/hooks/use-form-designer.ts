// 工作台数据管线（§2-2 状态树前两行代码化——serverSchema / 本地编辑态 / dirty / appliedJson 指纹
// 防覆盖；保存 = fieldsToRows 整批替换，载荷不带版本号——服务端 kx_form_def.version_no CAS 权威；
// 绑定改动时顺序双写 fields PUT → bindings PUT，非原子、失败横幅可重试——§2-4 保存编排）。
// 绑定草稿暂存 = state 承载（独立暂存非 fieldConfig 通道，§2-4）；保存走 mutation variables
// 携最新草稿（React Compiler immutability 纪律——事件回调内零 ref.current 写入）。
import { fieldsToRows, rowsToFields, type FormFieldRow } from "@kortex/form-designer";
import type { FormDesignSchema } from "@kortex/form-runtime";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { createKortexClient } from "@kortex/api-client";
import { toast } from "@kortex/ui";

const client = createKortexClient("/api");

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

  const [schema, setSchema] = useState<FormDesignSchema | null>(null);
  const dirtyRef = useRef(false);
  const [dirty, setDirty] = useState(false);
  const appliedJson = useRef<string | null>(null);

  const serverFields = rowsToFields(fields.data ?? []);
  const serverFieldsJson = JSON.stringify(serverFields);

  // appliedJson 指纹双闸（§2-10-2）：远端同值不重挂；dirty 期不覆写本地编辑
  useEffect(() => {
    if (!dirtyRef.current && appliedJson.current !== serverFieldsJson) {
      appliedJson.current = serverFieldsJson;
      setSchema({ fields: serverFields });
    }
  }, [serverFieldsJson, serverFields]);

  const change = useCallback((next: FormDesignSchema) => {
    setSchema(next);
    dirtyRef.current = true;
    setDirty(true);
  }, []);

  // 绑定草稿暂存（storage 卡三分段经 ctx 写入——独立暂存非 fieldConfig 通道，§2-4）。
  // 服务端到达对齐 = 渲染期幂等守卫派生（React 认可惯用法「adjusting state when props change」——
  // effect 内 setState 被 oxlint set-state-in-effect 拒，§2-9 处置表的 effect 变体不可用即此）。
  const serverRows = useMemo(() => bindings.data ?? [], [bindings.data]);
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
    mutationFn: async (vars: { schema: FormDesignSchema; bindings: BindingsStage }) => {
      const rows = fieldsToRows(vars.schema.fields);
      await client.PUT("/forms/{formKey}/fields", { params: { path: { formKey } }, body: rows });
      // 绑定改动顺序双写（非原子——失败横幅可重试；§2-4 保存编排）
      if (vars.bindings.dirty) {
        // 声明行剥除（§7-8 联裁前提案态：主表/容器声明行仅 UI 态存在——后端按 fieldKey 存在性
        // 校验会拒 fieldKey="" 与容器行；重载后由叶子绑定 tableName 推导回显）
        const persistable = vars.bindings.rows.filter(
          (row) => row.fieldKey !== "" && row.columnName !== "",
        );
        await client.PUT("/forms/{formKey}/bindings", {
          params: { path: { formKey } },
          body: { bindings: persistable },
        });
      }
    },
    onSuccess: () => {
      dirtyRef.current = false;
      setDirty(false);
      appliedJson.current = null;
      setBindingsStage((prev) => ({ rows: prev.rows, dirty: false, seeded: prev.seeded }));
      void queryClient.invalidateQueries({ queryKey: ["form-fields", formKey] });
      void queryClient.invalidateQueries({ queryKey: ["form-bindings", formKey] });
    },
    onError: (error) => {
      // 40922 FORM_VERSION_CONFLICT：呈现拒绝 + 重取现态，不自动合并（§2-2 冲突呈现）
      void error;
      toast("保存被拒（冲突或校验不过）——已刷新服务端现态", "danger");
      void queryClient.invalidateQueries({ queryKey: ["form-fields", formKey] });
    },
  });

  /** 脏草稿先落盘（保存/发布/定稿/另存四处同口径——flush 失败即中止本次动作） */
  const flushDraft = useCallback(async () => {
    if (!dirtyRef.current) return;
    await save.mutateAsync({ schema: schema ?? { fields: [] }, bindings: bindingsStage });
  }, [save, schema, bindingsStage]);

  return {
    form: form.data,
    fieldsLoading: fields.isLoading,
    schema,
    serverFields,
    bindings: bindings.data ?? [],
    bindingsDraft: bindingsStage.rows,
    changeBindings,
    dirty,
    saving: save.isPending,
    saveError: save.isError,
    change,
    save: () => {
      if (schema === null) return;
      void save.mutateAsync({ schema, bindings: bindingsStage }).catch(() => undefined);
    },
    flushDraft,
  };
}
