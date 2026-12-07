// 发起会话 hook（§2-5-1 第二步 / §2-10 创建向导两步状态机的 hook 收口）：
// 渲染输入三读 queries（design 快照 + /form-meta + /dicts 聚合面——dicts 由渲染器
// createHttpDictLoader 内部消费）+ 幂等键绑会话（进页一次生成，失败原键重试同单
// Q-TC03-04）+ 30s 自动暂存（脏态才落；idle 口径——saveNow 随值重建即重排定时器，
// 停手 30s 落盘；原仓恒周期 + 脏态判微差挂账）+ 草稿 formKey 反查恢复（渲染期身份
// 派生，勿 effect setState）+ 暂存 mutation（POST 无草稿 → PUT CAS；40902 反查合并
// 重试一次）+ 提交 mutation（POST /form-data + Idempotency-Key 头；422 issues 字段级
// 回显支路；成功 = chips 写入 + 草稿清理 + 跳详情占位路由）。
import type { FieldValues, RenderPackage, SubmitPayload } from "@kortex/form-runtime";
import { defaultWidgetMapOf } from "@kortex/form-runtime";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useCallback, useEffect, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { toast } from "@kortex/ui";
import { createKortexClient } from "@kortex/api-client";
import {
  createDraft,
  createOrder,
  deleteDraft,
  getDraft,
  isValidationError,
  listDrafts,
  takeFieldIssues,
  updateDraft,
  type DraftDocument,
  type WoPriority,
} from "../../runtime-client";
import { assembleStartPackage, layoutBlocksOf } from "./use-render-input";
import { readRecents, writeRecent } from "./recent";

const client = createKortexClient("/api");

export const AUTO_SAVE_INTERVAL_MS = 30_000;

interface DraftSession {
  draftId: string;
  versionNo: number;
}

const EMPTY_MAIN: Record<string, unknown> = {};

/** 主表值快照比较（草稿基线脏态判定；值含子表数组等复合体时退化为引用比较——最小实现挂账） */
function sameMain(a: FieldValues, b: Record<string, unknown> | undefined): boolean {
  const left = a ?? {};
  const right = b ?? {};
  const leftKeys = Object.keys(left);
  if (leftKeys.length !== Object.keys(right).length) return false;
  return leftKeys.every((key) => left[key] === right[key]);
}

export interface LaunchSessionOptions {
  formKey: string;
  typeCode?: string;
  typeName?: string;
  /** 草稿页直达指定草稿（缺省 = 按 formKey 反查，仅恰一条时恢复） */
  draftId?: string;
  navigate: (opts: { to: string; params: { businessKey: string } }) => void;
}

export function useLaunchSession(options: LaunchSessionOptions) {
  const { formKey, typeCode, typeName, draftId, navigate } = options;
  const { t } = useTranslation();
  const queryClient = useQueryClient();

  /* ---------- 渲染输入三读（design 快照结构读 + /form-meta；dicts 走渲染器加载器） ---------- */
  const formDef = useQuery({
    queryKey: ["form", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}", { params: { path: { formKey } } });
      return data ?? null;
    },
  });
  const fields = useQuery({
    queryKey: ["form-fields", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/fields", {
        params: { path: { formKey } },
      });
      return data ?? [];
    },
  });
  const layout = useQuery({
    queryKey: ["form-layout", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/layout", {
        params: { path: { formKey } },
      });
      return layoutBlocksOf(data);
    },
  });
  const formMeta = useQuery({
    queryKey: ["form-meta"],
    queryFn: async () => {
      const { data } = await client.GET("/form-meta");
      return data;
    },
  });

  /* ---------- 草稿反查恢复（P2-08：formKey 单条命中 → 详情回填） ---------- */
  const drafts = useQuery({
    queryKey: ["order-drafts", formKey],
    queryFn: () => listDrafts({ formKey, page: 1, size: 5 }),
    retry: false,
  });
  const [localSession, setLocalSession] = useState<DraftSession | null>(null);
  const restoredId =
    localSession !== null
      ? null
      : (draftId ??
        (drafts.data != null && drafts.data.items.length === 1
          ? drafts.data.items[0]!.draftId
          : null));
  const draftDoc = useQuery({
    queryKey: ["order-drafts", restoredId ?? "none"],
    enabled: restoredId !== null,
    queryFn: () => getDraft(restoredId!),
    retry: false,
  });

  const restoredDoc: DraftDocument | undefined = localSession === null ? draftDoc.data : undefined;
  const restoredMain = useMemo(() => mainOf(restoredDoc), [restoredDoc]);
  const restoreSettled = !drafts.isPending && (restoredId === null || !draftDoc.isPending);
  const schemaVersion = formDef.data?.currentVersion;

  /* ---------- 渲染包（草稿到位 → 身份变化 → reset 载入回填值） ---------- */
  const pkg: RenderPackage | null = useMemo(() => {
    if (formDef.data == null || fields.data === undefined || layout.data === undefined) return null;
    return assembleStartPackage({
      formDef: formDef.data,
      rows: fields.data,
      blocks: layout.data,
      draftMain: restoredMain,
      draftSchemaVersion: restoredDoc?.schemaVersion,
    });
  }, [formDef.data, fields.data, layout.data, restoredMain, restoredDoc]);

  /* ---------- 会话单例状态 ---------- */
  // 幂等键绑表单会话：进页一次生成（useState 惰性单例，勿 ref）；失败原键重试同单
  const [sessionKey] = useState(() => genIdempotencyKey());
  const [title, setTitle] = useState("");
  const [priority, setPriority] = useState<WoPriority>("NORMAL");
  const [values, setValues] = useState<FieldValues | null>(null);
  const [dirty, setDirty] = useState(false);
  const [savedAt, setSavedAt] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const baselineMain = useMemo(() => restoredMain ?? EMPTY_MAIN, [restoredMain]);
  const notifyValues = useCallback(
    (next: FieldValues) => {
      setValues(next);
      setDirty(!sameMain(next, baselineMain));
    },
    [baselineMain],
  );

  const session: DraftSession | null = useMemo(
    () =>
      localSession ??
      (draftDoc.data != null
        ? { draftId: draftDoc.data.draftId, versionNo: draftDoc.data.versionNo }
        : null),
    [localSession, draftDoc.data],
  );

  /* ---------- 暂存 mutation（POST 无草稿 → PUT CAS；40902 反查合并重试一次） ---------- */
  const saveDraft = useMutation({
    mutationFn: async (vars: {
      values: FieldValues;
      title: string;
      session: DraftSession | null;
    }) => {
      const payload = { main: vars.values, subtables: [] };
      let current = vars.session;
      for (let attempt = 0; attempt < 2; attempt += 1) {
        try {
          if (current === null) {
            return await createDraft({
              formKey,
              schemaVersion: schemaVersion ?? 0,
              title: vars.title === "" ? undefined : vars.title,
              payload,
            });
          }
          return await updateDraft(current.draftId, {
            formKey,
            schemaVersion: schemaVersion ?? 0,
            title: vars.title === "" ? undefined : vars.title,
            payload,
            versionNo: current.versionNo,
          });
        } catch (err) {
          // CAS 失配 40902 → 反查服务端最新版本合并（取最新 versionNo）重试一次
          if (
            err instanceof Error &&
            "code" in err &&
            (err as { code?: number }).code === 40902 &&
            current !== null
          ) {
            const doc = await getDraft(current.draftId);
            current = { draftId: doc.draftId, versionNo: doc.versionNo };
            continue;
          }
          throw err;
        }
      }
      throw new Error("draft save conflict: retries exhausted");
    },
    onSuccess: (row) => {
      setLocalSession({ draftId: row.draftId, versionNo: row.versionNo });
      setSavedAt(new Date().toLocaleTimeString());
      setDirty(false);
      void queryClient.invalidateQueries({ queryKey: ["order-drafts"] });
    },
  });

  const saveNow = useCallback(async () => {
    if (schemaVersion === undefined) return;
    try {
      await saveDraft.mutateAsync({ values: values ?? {}, title, session });
    } catch (err) {
      toast(t("workbench.launchForm.saveFailed", { message: errText(err) }), "danger");
    }
    // saveNow 身份随值变化重建属预期（自动暂存 effect 以 [armed, saveNow] 为依赖——idle 口径）
  }, [schemaVersion, values, title, session, saveDraft, t]);

  /* ---------- 30s 自动暂存（脏态才落；idle 口径——输入重置周期，停手 30s 落盘；
   * 原仓 = 恒 30s 周期 + 脏态判，微差挂账） ---------- */
  const armed =
    dirty && !submitting && restoreSettled && schemaVersion !== undefined && pkg !== null;
  useEffect(() => {
    if (!armed) return;
    const timer = setInterval(() => {
      void saveNow();
    }, AUTO_SAVE_INTERVAL_MS);
    return () => {
      clearInterval(timer);
    };
  }, [armed, saveNow]);

  /* ---------- 提交（POST /form-data + Idempotency-Key；422 issues 回显；成功收尾三件套） ---------- */
  const submit = useCallback(
    async (
      payload: SubmitPayload,
      helpers: { setFieldErrors: (issues: readonly { field: string; message: string }[]) => void },
    ) => {
      if (submitting) return;
      setSubmitting(true);
      try {
        const result = await createOrder(
          {
            formKey,
            payload: submitWireOf(payload),
            title: title === "" ? undefined : title,
            priority,
          },
          sessionKey,
        );
        // 成功收尾：chips 写入 + 草稿清理 + 跳详情占位（会话与幂等键一并弃置——再发起新会话新键）
        writeRecent({
          typeCode: typeCode ?? "",
          name: typeName ?? typeCode ?? formKey,
          formKey,
        });
        if (session !== null) {
          await deleteDraft(session.draftId).catch(() => undefined);
        }
        void queryClient.invalidateQueries({ queryKey: ["order-drafts"] });
        void queryClient.invalidateQueries({ queryKey: ["order-list"] });
        toast(`${t("workbench.launchForm.submitOk")}：${result.businessKey}`, "success");
        toast(t("workbench.launchForm.submitOkRedirect"), "info");
        navigate({
          to: "/workbench/orders/$businessKey",
          params: { businessKey: result.businessKey },
        });
      } catch (err) {
        if (isValidationError(err)) {
          // 422 = 校验管线 issues 字段级回显（SubmitVerdict Reject 形态）
          helpers.setFieldErrors(takeFieldIssues());
          toast(t("workbench.launchForm.validationFailed"), "danger");
        } else {
          // 5xx / 网络：保留原幂等键（重试同单——幂等回放安全）
          toast(t("workbench.launchForm.submitFailed", { message: errText(err) }), "danger");
        }
      } finally {
        setSubmitting(false);
      }
    },
    [
      submitting,
      formKey,
      title,
      priority,
      sessionKey,
      session,
      typeCode,
      typeName,
      queryClient,
      t,
      navigate,
    ],
  );

  const restored = restoredDoc !== undefined;

  return {
    pkg,
    defaultWidgets: formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined,
    formDefName: formDef.data?.name ?? formKey,
    notPublished: formDef.data != null && formDef.data.status !== "PUBLISHED",
    title,
    setTitle,
    priority,
    setPriority,
    dirty,
    savedAt,
    restored,
    autoSaveArmed: armed,
    savePending: saveDraft.isPending,
    sessionKey,
    notifyValues,
    saveNow,
    submit,
    submitting,
  };
}

/* ---------- 页面级辅助 ---------- */

/** 最近发起前列读取（RecentChips 消费；提交成功写入由本 hook submit 收尾承担） */
export function readRecentLaunches() {
  return readRecents();
}

function genIdempotencyKey(): string {
  return typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `k2-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

/** 草稿文档 → 回填主表值（payload.main 对象守卫提取） */
function mainOf(doc: DraftDocument | undefined): Record<string, unknown> | undefined {
  if (doc === undefined) return undefined;
  if (typeof doc.payload !== "object" || doc.payload === null) return undefined;
  const main = (doc.payload as Record<string, unknown>)["main"];
  return typeof main === "object" && main !== null ? (main as Record<string, unknown>) : undefined;
}

function errText(err: unknown): string {
  if (err instanceof Error) {
    const code = (err as { code?: number }).code;
    return code !== undefined ? `${err.message}（${code}）` : err.message;
  }
  return String(err);
}

type RowOperationFlags = NonNullable<SubmitPayload["rowOperations"]>[string];

/** FE flags 形 → BE op 数组形（parseSubmitPayload 只消费 DELETE/PRIMARY_SWITCH 的行操作语义） */
function rowOperationsWireOf(
  flags: SubmitPayload["rowOperations"],
): Array<{ subtableKey: string; op: string; rowIds: number[] }> {
  if (flags === undefined) return [];
  const ops: Array<{ subtableKey: string; op: string; rowIds: number[] }> = [];
  for (const [subtableKey, flag] of Object.entries(flags) as Array<[string, RowOperationFlags]>) {
    if (flag.deletedRowIds !== undefined && flag.deletedRowIds.length > 0) {
      ops.push({ subtableKey, op: "DELETE", rowIds: flag.deletedRowIds });
    }
    if (flag.primarySwitch === true && flag.rowIds !== undefined && flag.rowIds.length > 0) {
      ops.push({ subtableKey, op: "PRIMARY_SWITCH", rowIds: flag.rowIds });
    }
  }
  return ops;
}

/** SubmitPayload → 后端 payload 线格式（FormDataController.parsePayload 同名同形） */
function submitWireOf(payload: SubmitPayload): Record<string, unknown> {
  const wire: Record<string, unknown> = {
    main: payload.main,
    subtables: payload.subtables.map((sub) => ({ key: sub.key, rows: sub.rows })),
  };
  if (payload.clearedKeys !== undefined && payload.clearedKeys.length > 0) {
    wire["clearedKeys"] = payload.clearedKeys;
  }
  const rowOperations = rowOperationsWireOf(payload.rowOperations);
  if (rowOperations.length > 0) {
    wire["rowOperations"] = rowOperations;
  }
  return wire;
}

export type { DraftSession };
