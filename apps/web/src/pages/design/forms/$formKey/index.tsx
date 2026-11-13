// 表单设计器工作台页（FD2 单宿主——§2-5 组件树组合壳；apps = 页面编排，画布/属性卡组件自
// @kortex/form-designer 消费；R14-i 起兼作建模工作台内嵌画布的深链宿主——sessionBar 槽位承载
// 会话上下文条）。写护栏：服务端权威（状态反映矩阵呈现拒绝），前端只呈现不复制状态机。
import { createKortexClient } from "@kortex/api-client";
import { defaultWidgetMapOf, type FormFieldDef, type WidgetMeta } from "@kortex/form-runtime";
import { useBlocker, useParams } from "@tanstack/react-router";
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useEffect, useMemo, useState } from "react";
import type { ReactNode } from "react";
import { Empty } from "@kortex/ui";
import type { FormDesignContext } from "@kortex/form-designer";
import { DesignerMetaBar } from "./components/designer-meta-bar";
import { FinalizeCard } from "./components/finalize-card";
import { ModelingSplit } from "./components/modeling-split";
import { ReadinessCard } from "./components/readiness-card";
import { SemanticMarksCard } from "./components/semantic-marks-card";
import { PreviewDialog } from "./dialogs/preview-dialog";
import { PublishResultDialog } from "./dialogs/publish-result-dialog";
import { SchemaIoDialog } from "./dialogs/schema-io-dialog";
import { VersionDrawer } from "./dialogs/version-drawer";
import { useFormDesigner } from "./hooks/use-form-designer";
import { useFormPageActions } from "./hooks/use-form-page-actions";

const client = createKortexClient("/api");

/** ACTIVE 表列缓存（columnsOf/columnTypeOf 同步读；预取于 tables 装载副作用） */
const columnCache = new Map<string, { columnName: string; pgType: string; nullable: boolean }[]>();

/** 登记列 PG 类型文案（§2-4② 列行呈现位——varchar(64) / decimal(20,6) / timestamptz） */
function pgTypeTextOf(column: {
  columnType: string;
  length?: number | null;
  precision?: number | null;
  scale?: number | null;
}): string {
  const base = column.columnType.toLowerCase();
  if (column.length != null) return `${base}(${column.length})`;
  if (column.precision != null && column.scale != null)
    return `${base}(${column.precision},${column.scale})`;
  if (column.precision != null) return `${base}(${column.precision})`;
  return base;
}

/** 类型相容判定（矩阵唯一出处 modeling.table——允许集命中放行，未命中给禁用原因文案） */
function compatReasonOf(
  dataType: string,
  pgType: string,
  entries: readonly { dataType: string; allowedTypes: readonly string[] }[],
): string | null {
  const entry = entries.find((candidate) => candidate.dataType === dataType);
  if (entry === undefined) return null;
  const base = pgType.split("(")[0]?.toUpperCase() ?? "";
  return entry.allowedTypes.includes(base) ? null : `类型不相容：${dataType} ↔ ${pgType}`;
}

const styles = stylex.create({
  page: { display: "flex", flex: "1 1 0%", flexDirection: "column", minHeight: 0 },
  body: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    padding: 16,
  },
  banner: {
    alignItems: "center",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    padding: "8px 12px",
  },
  bannerDanger: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    color: "var(--kx-danger)",
  },
  bannerWarn: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    color: "var(--kx-warning)",
  },
});

export interface FormDesignerPageProps {
  /** R14-i 会话上下文条槽位（建模工作台画布 tab 嵌入时传入；独立深链不传） */
  sessionBar?: ReactNode;
  /** 嵌入形态显式传键（跨路由嵌入时 useParams 取不到本路由参数——R14-g mount 边界） */
  formKey?: string;
}

export function FormDesignerPage({ sessionBar, formKey: formKeyProp }: FormDesignerPageProps) {
  const params = useParams({ strict: false }) as { formKey?: string };
  const formKey = formKeyProp ?? params.formKey ?? "";
  const designer = useFormDesigner(formKey);
  const { publish, saveAs, finalize } = useFormPageActions(
    formKey,
    designer.schema,
    designer.flushDraft,
  );

  // —— ctx 供给面（FD4 单源 form-meta + 字典目录 + 表注册读面 + 绑定草稿通道——§2-5 键表） ——
  const formMeta = useQuery({
    queryKey: ["form-meta"],
    queryFn: async () => {
      const { data } = await client.GET("/form-meta");
      return data;
    },
  });
  const dictTypes = useQuery({
    queryKey: ["dict-types", "designer"],
    queryFn: async () => {
      const { data } = await client.GET("/dict-types", {
        params: { query: { page: 1, size: 200 } },
      });
      return data?.items ?? [];
    },
  });
  const tables = useQuery({
    queryKey: ["tables"],
    queryFn: async () => {
      const { data } = await client.GET("/tables", { params: { query: { page: 1, size: 200 } } });
      return data?.items ?? [];
    },
  });
  const compat = useQuery({
    queryKey: ["tables-compat-matrix"],
    queryFn: async () => {
      const { data } = await client.GET("/tables/compat-matrix");
      return data;
    },
    staleTime: Number.POSITIVE_INFINITY,
  });

  const ctx: FormDesignContext = useMemo(
    () => ({
      formKey,
      widgets: (formMeta.data?.widgets ?? []) as WidgetMeta[],
      fields: designer.schema?.fields ?? [],
      resolveDictStructure: (dictKey) => {
        const hit = (dictTypes.data ?? []).find((entry) => entry.dictKey === dictKey);
        return hit ? { dictKey: hit.dictKey, structure: hit.structure } : undefined;
      },
      dictKeyOptions: (dictTypes.data ?? []).map((entry) => ({
        value: entry.dictKey,
        label: `${entry.name}（${entry.dictKey}）`,
      })),
      tables: (tables.data ?? [])
        .filter((table) => table.status === "ACTIVE")
        .map((table) => ({
          tableName: table.tableName,
          schemaVersion: table.currentStructureVersion,
          ownerFormKey: table.ownerFormKey ?? null,
          displayName: table.displayName ?? undefined,
        })),
      columnsOf: (tableName) => columnCache.get(tableName) ?? [],
      columnCompatReason: (dataType, pgType) =>
        compatReasonOf(dataType, pgType, compat.data?.entries ?? []),
      bindings: designer.bindingsDraft,
      onBindingChange: designer.changeBindings,
    }),
    [
      formKey,
      formMeta.data,
      dictTypes.data,
      tables.data,
      compat.data,
      designer.schema,
      designer.bindingsDraft,
      designer.changeBindings,
    ],
  );

  // ACTIVE 表列清单预取（columnsOf 同步缓存读——低频管理面整表预取足够；
  // 相容提示唯一出处 = modeling.table 相容矩阵，设计器不自写矩阵——§2-4②）
  useEffect(() => {
    for (const table of tables.data ?? []) {
      if (table.status !== "ACTIVE" || columnCache.has(table.tableName)) continue;
      void client
        .GET("/tables/{tableName}", { params: { path: { tableName: table.tableName } } })
        .then(({ data }) => {
          columnCache.set(
            table.tableName,
            (data?.columns ?? []).map((column) => ({
              columnName: column.columnName,
              pgType: pgTypeTextOf(column),
              nullable: column.nullable,
            })),
          );
        })
        .catch(() => undefined);
    }
  }, [tables.data]);

  // —— 脏守卫（§2-5：useBlocker 站内跳转 + beforeunload 关/刷新 双通道；无自动保存 FD5） ——
  const dirty = designer.dirty;
  useBlocker({
    shouldBlockFn: () => {
      if (!dirty) return false;
      return !window.confirm("有未保存的修改，确定离开？");
    },
    enableBeforeUnload: () => dirty,
  });

  const [dialog, setDialog] = useState<"none" | "preview" | "schemaIo" | "versions">("none");
  const [publishResult, setPublishResult] =
    useState<Parameters<typeof PublishResultDialog>[0]["result"]>(null);
  const emptyContainers = useMemo(() => {
    const keys: string[] = [];
    const walk = (fields: readonly FormFieldDef[]): void => {
      for (const field of fields) {
        if (
          field.dataType === "subtable" &&
          !(field.children ?? []).some((child) => child.dataType !== "subtable")
        ) {
          keys.push(field.key);
        }
        walk(field.children ?? []);
      }
    };
    walk(designer.schema?.fields ?? []);
    return keys;
  }, [designer.schema]);

  // 空表单（直链未命中/已废弃）呈现空态——全部 hook 已先行，条件返回在 hook 之后
  if (designer.form == null) {
    return (
      <div style={{ display: "flex", flex: "1 1 0%", flexDirection: "column", padding: 16 }}>
        {sessionBar}
        <Empty text="表单不存在或已废弃" />
      </div>
    );
  }
  const form = designer.form;

  return (
    <div {...stylex.props(styles.page)}>
      {sessionBar}
      <DesignerMetaBar
        name={form.name}
        formKey={form.formKey}
        status={form.status}
        currentVersion={form.currentVersion}
        bizPrefix={form.bizPrefix ?? null}
        dirty={dirty}
        saving={designer.saving}
        schemaReady={form.schemaReady === true}
        fieldsFinalized={form.fieldsFinalized === true}
        onSave={designer.save}
        onPreview={() => {
          setDialog("preview");
        }}
        onSchemaIo={() => {
          setDialog("schemaIo");
        }}
        onVersions={() => {
          setDialog("versions");
        }}
        onSaveAs={() => {
          saveAs.mutate();
        }}
        onFinalize={() => {
          void finalize(designer.schema);
        }}
        onPublish={() => {
          void publish.mutateAsync().then((result) => {
            setPublishResult(result);
          });
        }}
      />
      {designer.saveError && (
        <div style={{ paddingInline: 16 }}>
          <div {...stylex.props(styles.banner, styles.bannerDanger)}>
            保存失败——服务端现态已刷新，请重试（40922 冲突不自动合并）
          </div>
        </div>
      )}
      {dirty && !designer.saving && (
        <div style={{ paddingInline: 16 }}>
          <div {...stylex.props(styles.banner, styles.bannerWarn)}>有未保存修改——保存后生效</div>
        </div>
      )}
      <div {...stylex.props(styles.body)}>
        {designer.schema === null || designer.fieldsLoading ? (
          <Empty text="…" />
        ) : (
          <ModelingSplit
            schema={designer.schema}
            context={ctx}
            onChange={designer.change}
            defaultWidgets={
              formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined
            }
            columnTypeOf={(tableName, columnName) =>
              columnCache.get(tableName)?.find((column) => column.columnName === columnName)
                ?.pgType ?? null
            }
            asideCards={
              <>
                <SemanticMarksCard fields={designer.schema.fields} />
                <FinalizeCard
                  fieldsFinalized={form.fieldsFinalized === true}
                  emptyCount={emptyContainers.length}
                  onFinalize={() => {
                    void finalize(designer.schema);
                  }}
                />
                <ReadinessCard
                  fields={designer.schema.fields}
                  bindings={designer.bindingsDraft}
                  schemaReady={form.schemaReady === true}
                />
              </>
            }
          />
        )}
      </div>
      {dialog === "preview" && designer.schema !== null && (
        <PreviewDialog
          formKey={formKey}
          formVersion={form.currentVersion}
          schema={designer.schema}
          onClose={() => {
            setDialog("none");
          }}
        />
      )}
      {dialog === "schemaIo" && (
        <SchemaIoDialog
          formKey={formKey}
          onClose={() => {
            setDialog("none");
          }}
        />
      )}
      {dialog === "versions" && (
        <VersionDrawer
          formKey={formKey}
          onClose={() => {
            setDialog("none");
          }}
        />
      )}
      <PublishResultDialog
        result={publishResult}
        onClose={() => {
          setPublishResult(null);
        }}
      />
    </div>
  );
}
