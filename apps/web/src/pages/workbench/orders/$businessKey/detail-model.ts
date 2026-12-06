// 工单详情页纯函数模型（WB5——§4-1 详情聚合段投影 / 渲染包回落装配；组件侧只消费，
// 单测直测本文件——工单工作台读面核心设计 §2-4-1 装配表的 FE 镜像）。
import { rowsToFields } from "@kortex/form-designer";
import type {
  FormBlockDef,
  FormDesignSchema,
  RenderPackage,
  SubtableData,
} from "@kortex/form-runtime";
import type { TagTone } from "@kortex/ui";
import type {
  DeadlineMark as ServerDeadlineMark,
  DeadlineSegment,
  FlowSegment,
  WorkOrderStatus,
} from "../../runtime-client";
import { layoutBlocksOf, leafPaths, wireRowsToModelRows } from "../new/use-render-input";

/* ---------- order 段：状态 Tag 词表色映射（工单六态封闭集，一一对应） ---------- */

const STATUS_TONE: Record<WorkOrderStatus, TagTone> = {
  PENDING_APPROVAL: "violet",
  PENDING_DISPATCH: "warning",
  PENDING_ACCEPT: "primary",
  PROCESSING: "primary",
  CLOSED: "muted",
  CANCELLED: "muted",
};

export function statusToneOf(status: WorkOrderStatus): TagTone {
  return STATUS_TONE[status];
}

/** 状态中文词（workbench.orders.statusXXX 既有键——缺键回落原码，BE 不内嵌中文纪律） */
export function statusWordOf(
  t: (key: string) => string,
  status: WorkOrderStatus | undefined,
): string {
  if (status === undefined) return "";
  const word = t(`workbench.orders.status${status}`);
  return word.startsWith("workbench.orders.status") ? status : word;
}

/* ---------- 列表 deadlineMark（wire 词表 = EXTENSION_PENDING/URGED/OVERDUE/NONE 四值；
 * UI 规范 §6 的 ON_TIME→success 档在 wire 枚举中不存在——按时态 = mark 缺省/NONE 不渲染） ---------- */

const LIST_MARK_TONE: Record<ServerDeadlineMark, TagTone> = {
  URGED: "warning",
  OVERDUE: "danger",
  EXTENSION_PENDING: "violet",
  NONE: "muted",
};

export function listMarkToneOf(mark: ServerDeadlineMark): TagTone {
  return LIST_MARK_TONE[mark];
}

/** 列表 mark 中文词（NONE 不渲染由消费位守卫） */
export function listMarkWordOf(t: (key: string) => string, mark: ServerDeadlineMark): string {
  return t(`workbench.orders.mark${mark}`);
}

/* ---------- deadline 段：mark 四态客户端合成 ---------- */

/**
 * 详情段无服务端 mark 字段（DeadlineMark 只在列表 / 摘要富化下发）——按 §2-4-1 合成语义
 * 做详情侧镜像：EXTENSION_PENDING（在途延期存在性，优先级最高）＞ OVERDUE（SLA 结论）＞
 * URGED（SLA 升级标记）＞ NONE。降级态（degraded）只作标注不改判定权（主表 deadline_at
 * 已过与否由 SLA 域 / 列表富化权威，详情页不重复判钟）。
 */
export type DeadlineMark = "EXTENSION_PENDING" | "URGED" | "OVERDUE" | "NONE";

const MARK_TONE: Record<DeadlineMark, TagTone> = {
  EXTENSION_PENDING: "violet",
  URGED: "warning",
  OVERDUE: "danger",
  NONE: "muted",
};

export function deadlineMarkOf(deadline: DeadlineSegment | undefined): DeadlineMark {
  if (deadline?.pendingExtension != null) return "EXTENSION_PENDING";
  if (deadline?.sla?.conclusion === "OVERDUE") return "OVERDUE";
  if (deadline?.sla?.escalated === true) return "URGED";
  return "NONE";
}

export function markToneOf(mark: DeadlineMark): TagTone {
  return MARK_TONE[mark];
}

/* ---------- 时刻 / 词表投影 ---------- */

/** date-time → `YYYY-MM-DD HH:mm`（本地串截断——initiated-dialog 同款口径） */
export function fmtTime(value: string | undefined | null): string | undefined {
  return value !== undefined && value !== null && value !== ""
    ? value.slice(0, 16).replace("T", " ")
    : undefined;
}

/* ---------- formData 段：业务数据键值行 ---------- */

export interface KvRow {
  key: string;
  value: string;
  /** 复合值（JSON.stringify 折叠展示——title 悬浮取全文） */
  collapsed: boolean;
}

/** 业务数据树 → 键值行（跳过空值 null/undefined/""；对象 / 数组 JSON.stringify 折叠） */
export function kvRowsOf(tree: Record<string, unknown> | null | undefined): KvRow[] {
  if (tree === null || tree === undefined) return [];
  const rows: KvRow[] = [];
  for (const [key, value] of Object.entries(tree)) {
    if (value === null || value === undefined || value === "") continue;
    if (typeof value === "object") {
      rows.push({ key, value: JSON.stringify(value), collapsed: true });
    } else {
      rows.push({ key, value: String(value), collapsed: false });
    }
  }
  return rows;
}

/* ---------- renderPackage 段：回落装配（结构段未下发 → 快照三读） ---------- */

/**
 * 表单数据树（E3 readTree 形——主表字段顶层键 + 子表容器键数组）→ 渲染包 data 段。
 * 子表容器 = 数组值的顶层键（行对象过滤非 object 项；primaryRowId 详情树不携带恒 null）。
 */
export function treeToData(tree: Record<string, unknown> | null | undefined): {
  main: Record<string, unknown>;
  subtables: SubtableData[];
} {
  const main: Record<string, unknown> = {};
  const subtables: SubtableData[] = [];
  if (tree !== null && tree !== undefined) {
    for (const [key, value] of Object.entries(tree)) {
      if (Array.isArray(value)) {
        subtables.push({
          key,
          primaryRowId: null,
          rows: value.filter(
            (row): row is Record<string, unknown> => row !== null && typeof row === "object",
          ),
        });
      } else {
        main[key] = value;
      }
    }
  }
  return { main, subtables };
}

/**
 * HISTORY 只读渲染包回落装配（renderPackage.form 结构段未下发时的快照三读组装——
 * 手法同 assembleStartPackage；视角差位：viewMode = HISTORY 恒只读 + editableFields = ∅）。
 */
export function assembleHistoryPackage(options: {
  formDef: { formKey: string; currentVersion: number };
  rows: readonly unknown[];
  layout?: unknown;
  main: Record<string, unknown>;
  subtables?: SubtableData[];
}): RenderPackage | null {
  const fields = rowsToFields(wireRowsToModelRows(options.rows));
  if (fields.length === 0) return null;
  const blocks: FormBlockDef[] = layoutBlocksOf(options.layout);
  const form: FormDesignSchema = {
    fields,
    ...(blocks.length > 0 ? { blocks } : {}),
  };
  return {
    bindingRef: { processDefKey: "workbench-detail", processVersion: 0, nodeKey: "detail" },
    formRef: {
      formKey: options.formDef.formKey,
      formVersion: options.formDef.currentVersion,
      schemaVersion: 0,
    },
    nodeContext: {
      viewMode: "HISTORY",
      isHandler: false,
      displayFields: leafPaths(fields),
      editableFields: [],
    },
    form,
    data: {
      main: options.main,
      ...(options.subtables !== undefined && options.subtables.length > 0
        ? { subtables: options.subtables }
        : {}),
    },
  };
}

/* ---------- flow 段 ---------- */

/** 流程段可呈现判定（null / 缺 hasFlow / hasFlow=false 三态走空态卡——§2-4-1 段省略语义） */
export function flowPresentable(flow: FlowSegment | null | undefined): boolean {
  return flow != null && flow.hasFlow === true;
}
