/**
 * storage 卡 = 绑定编辑器（R6 §4.10.2 前端面；权威 = 表单设计器核心设计 §2-4，
 * 原 property-storage-card.tsx 149 行「列属性采集」废止换轨——物理类型调色板 / 可空 /
 * 列默认值 / 列注释四字段全数不迁移，fieldConfig.column 键位不进 K2 载荷）。
 * 三分段：① 选表段（TableSeedCatalog 预置 + 注册中心 ACTIVE 表；共表守门 = 他族占用
 * 禁选 + 原因标注——前端引导不替代后端 422 闸；换表 = 草稿期整卡重绑）；
 * ② 绑定段（逐叶子字段列选择器 + 类型相容提示〔矩阵唯一出处 = modeling.table，经
 * ctx.columnCompatReason 注入〕+ 未绑定标红 + 完备性计数）；
 * ③ 拓扑段（subtable 容器 = 表组拓扑声明位：选子表即声明 FORM_SUB 成员 + 父子边，
 * 主表选表即隐式 FORM_MAIN；组内已占位表排除）；
 * ④ 发布配置段（PublishConfigView slaKey/escalationKey 声明位——C4 S2 并入；数据源 =
 * 宿主注入的管理页资产清单 ctx.slaOptions / ctx.escalationOptions，草稿态独立暂存
 * ctx.publishConfigDraft，publish 请求体随宿主下发）。
 * 绑定态独立暂存（ctx.bindings / ctx.onBindingChange），非 fieldConfig 通道。
 * 声明行约定（§7-8 契约联裁前提案形态）：主表声明 = fieldKey "" + columnName ""；
 * 子表容器声明 = 容器 fieldKey + columnName ""；叶子列绑定 = 叶子 fieldKey + 具体 column。
 */

import { Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import type { FormFieldDef } from "@kortex/form-runtime";
import type { FieldPath, FieldRow } from "../../model/field-tree";
import {
  bindingCompleteness,
  leafFields,
  tableOccupiedByOther,
  type FieldBinding,
} from "../../model/binding";
import { propertyCardStyles } from "../../shared/styles";
import {
  CardHint,
  CardShell,
  type PropertyCardProps,
  type StorageColumnEntry,
  type StorageTableEntry,
} from "../property-card";

/** 表组拓扑容器位（subtable 容器字段——FORM_SUB 声明点） */
interface ContainerNode {
  path: FieldPath;
  /** 展示键（孙表容器点分路径） */
  displayKey: string;
  fieldKey: string;
}

const styles = stylex.create({
  segmentTitle: {
    color: "var(--kx-fg)",
    fontSize: 12,
    fontWeight: 600,
    marginBottom: 8,
    marginTop: 4,
  },
  bindRow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 6,
    marginBottom: 6,
    minWidth: 0,
  },
  bindKey: {
    color: "var(--kx-fg-muted)",
    flex: "none",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    width: 132,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  bindSelect: { flex: 1, minWidth: 0 },
});

/** 收集 subtable 容器位（子表 + 孙表递归——拓扑段声明行集） */
function containersOf(fields: readonly FormFieldDef[]): ContainerNode[] {
  const out: ContainerNode[] = [];
  const walk = (items: readonly FormFieldDef[], prefix: string, indices: FieldPath): void => {
    items.forEach((field, index) => {
      if (field.dataType !== "subtable") return;
      const path: FieldPath = [...indices, index];
      const displayKey = prefix === "" ? field.key : `${prefix}.${field.key}`;
      out.push({ path, displayKey, fieldKey: field.key });
      walk(field.children ?? [], displayKey, path);
    });
  };
  walk(fields, "", []);
  return out;
}

/** 容器直下与嵌套内的叶子行（换子表时列绑定失效集） */
function leavesUnder(rows: readonly FieldRow[], containerPath: FieldPath): FieldRow[] {
  return rows.filter(
    (row) =>
      row.path.length > containerPath.length &&
      containerPath.every((value, index) => row.path[index] === value),
  );
}

function tableOptionLabel(entry: StorageTableEntry, formKey: string): string {
  const name =
    entry.displayName !== undefined && entry.displayName !== ""
      ? entry.displayName
      : entry.tableName;
  const occupied = tableOccupiedByOther(entry.ownerFormKey, formKey) ? " · 他族占用" : "";
  return `${name}（${entry.tableName} · v${entry.schemaVersion}）${occupied}`;
}

export function StorageCard({ field, context }: PropertyCardProps): ReactNode {
  // storage 卡仅主表（根级）字段提供绑定编辑（子表容器的选表在拓扑段、列绑定在绑定段）
  if (field.dataType === "subtable") return null;
  if (context.bindings === undefined || context.onBindingChange === undefined) {
    return (
      <CardShell title="数据绑定" sectionKey="storage">
        <CardHint>绑定数据未接入（FormDesignContext.bindings 未供给）——绑定编辑器不可用。</CardHint>
      </CardShell>
    );
  }
  const bindings = context.bindings;
  const tables = context.tables ?? [];
  const leaves = leafFields(context.fields);
  const mainLeafKeys = new Set(
    leaves.filter((row) => row.path.length === 1).map((row) => row.field.key),
  );
  // 主表声明行约定：fieldKey = "" + columnName = ""（表单级表声明——与容器声明行同族提案形态）；
  // 兼容回落 = 首个主表叶子绑定指向的表（存量直接绑列未落声明行的草稿）
  const mainTable =
    bindings.find((binding) => binding.fieldKey === "" && binding.columnName === "")?.tableName ??
    bindings.find((binding) => binding.columnName !== "" && mainLeafKeys.has(binding.fieldKey))
      ?.tableName ??
    null;
  const containers = containersOf(context.fields);
  // 组内已占位表集合：声明行 + 叶子绑定 tableName 并集（重载后声明行缺席——从叶子推导）
  const usedTableNames = new Set(bindings.map((binding) => binding.tableName));
  const { unbound } = bindingCompleteness(context.fields, bindings);

  const writeBindings = (next: readonly FieldBinding[]): void => {
    context.onBindingChange?.([...next]);
  };

  /* ---------- ① 选表段 ---------- */
  const tableOptions = tables.map((entry) => ({
    value: entry.tableName,
    label: tableOptionLabel(entry, context.formKey),
    disabled: tableOccupiedByOther(entry.ownerFormKey, context.formKey),
  }));
  // 选表即落声明行；换表 = 草稿期整卡重绑：已绑字段集解绑重选（含子表声明与列绑定，§2-4①）
  const changeMainTable = (next: string): void => {
    if (next === "" || next === mainTable) return;
    writeBindings([{ fieldKey: "", tableName: next, columnName: "" }]);
  };

  /* ---------- ② 绑定段 ---------- */
  const columnsOf = (tableName: string | null): readonly StorageColumnEntry[] =>
    tableName !== null ? (context.columnsOf?.(tableName) ?? []) : [];
  const setColumn = (row: FieldRow, tableName: string, columnName: string): void => {
    const others = bindings.filter((binding) => binding.fieldKey !== row.field.key);
    if (columnName === "") {
      writeBindings(others);
      return;
    }
    writeBindings([...others, { fieldKey: row.field.key, tableName, columnName }]);
  };
  const columnOptions = (tableName: string | null, row: FieldRow) =>
    columnsOf(tableName).map((column) => {
      const reason = context.columnCompatReason?.(row.field.dataType, column.pgType) ?? null;
      return {
        value: column.columnName,
        label: `${column.columnName}（${column.pgType}${column.nullable ? "" : "，NOT NULL"}）`,
        disabled: reason !== null,
        // 不相容原因进 label 尾注（原生 select 无 tooltip 位——矩阵原因随选项文案呈现）
        title: reason ?? undefined,
      };
    });

  /* ---------- ③ 拓扑段 ---------- */
  const containerTableOf = (container: ContainerNode): string | null => {
    const declared = bindings.find(
      (binding) => binding.fieldKey === container.fieldKey && binding.columnName === "",
    )?.tableName;
    if (declared !== undefined) return declared;
    // 重载推导：容器下首个有绑定叶子的 tableName（§7-8 声明行仅 UI 态——PUT 边界剥除后由此回显）
    const leafKeys = new Set(leavesUnder(leaves, container.path).map((row) => row.field.key));
    return bindings.find((binding) => leafKeys.has(binding.fieldKey))?.tableName ?? null;
  };
  const changeContainerTable = (container: ContainerNode, next: string): void => {
    const droppedLeafKeys = new Set(
      leavesUnder(leaves, container.path).map((row) => row.field.key),
    );
    const kept = bindings.filter(
      (binding) =>
        binding.fieldKey !== container.fieldKey && !droppedLeafKeys.has(binding.fieldKey),
    );
    if (next === "") {
      writeBindings(kept);
      return;
    }
    // 选子表即声明 FORM_SUB 成员 + 父子边；列绑定失效重选（表换列换）
    writeBindings([...kept, { fieldKey: container.fieldKey, tableName: next, columnName: "" }]);
  };
  const containerOptions = (current: string | null) =>
    tables
      .filter(
        (entry) =>
          entry.tableName === current ||
          (!usedTableNames.has(entry.tableName) &&
            entry.tableName !== mainTable &&
            !tableOccupiedByOther(entry.ownerFormKey, context.formKey)),
      )
      .map((entry) => ({
        value: entry.tableName,
        label: tableOptionLabel(entry, context.formKey),
        disabled: false,
      }));

  // 折叠头摘要（§2-10 分节折叠）：本字段列绑定回显 表.列 · PG 类型；未绑定红字自证——
  // 绑定完备性由就绪条/发布校验权威，此处只呈现本字段
  const ownBinding = bindings.find(
    (binding) => binding.fieldKey === field.key && binding.columnName !== "",
  );
  const ownPgType =
    ownBinding !== undefined
      ? context
          .columnsOf?.(ownBinding.tableName)
          ?.find((column) => column.columnName === ownBinding.columnName)?.pgType
      : undefined;
  const boundSummary =
    ownBinding !== undefined
      ? `${ownBinding.tableName}.${ownBinding.columnName}${
          ownPgType !== undefined ? ` · ${ownPgType}` : ""
        }`
      : null;

  return (
    <CardShell
      title="数据绑定"
      sectionKey="storage"
      summary={boundSummary ?? "未绑定"}
      summaryTone={boundSummary === null ? "danger" : undefined}
    >
      {/* ---------- ① 选表段 ---------- */}
      <div {...stylex.props(styles.segmentTitle)}>① 选表</div>
      {tables.length === 0 ? (
        <CardHint>暂无可绑定表——请先在表建模器完成建表并通过审核通道（R6 表结构先行）。</CardHint>
      ) : (
        <>
          <Select
            value={mainTable ?? ""}
            onChange={changeMainTable}
            ariaLabel="主表"
            placeholder="未选择主表"
            options={tableOptions}
          />
          <CardHint>
            一表单族一表组：他族占用表禁选；本族历史版本同表为「续用」正常态。换表将整卡重绑
            （已绑字段集解绑重选）。
          </CardHint>
        </>
      )}

      {/* ---------- ② 绑定段 ---------- */}
      <div {...stylex.props(styles.segmentTitle)}>② 列绑定</div>
      {unbound.length > 0 && (
        <div {...stylex.props(propertyCardStyles.row)}>
          <Tag tone="danger" dot>
            {`未绑定 ${unbound.length} 个叶子字段`}
          </Tag>
        </div>
      )}
      {mainTable === null ? (
        <CardHint>先在选表段选择主表，再逐字段绑定列。</CardHint>
      ) : (
        leaves.map((row) => {
          const rowTable =
            bindings.find((binding) => binding.fieldKey === row.field.key)?.tableName ??
            (row.path.length === 1 ? mainTable : null);
          const binding = bindings.find((binding) => binding.fieldKey === row.field.key);
          return (
            <div key={row.displayKey} {...stylex.props(styles.bindRow)}>
              <span {...stylex.props(styles.bindKey)}>{row.displayKey}</span>
              <div {...stylex.props(styles.bindSelect)}>
                <Select
                  value={binding?.columnName ?? ""}
                  onChange={(next) => {
                    if (rowTable === null) return;
                    setColumn(row, rowTable, next);
                  }}
                  ariaLabel={`列绑定 ${row.displayKey}`}
                  placeholder="未绑定"
                  disabled={rowTable === null}
                  invalid={binding === undefined}
                  options={columnOptions(rowTable, row)}
                />
              </div>
              {binding === undefined && <Tag tone="danger">未绑定</Tag>}
            </div>
          );
        })
      )}

      {/* ---------- ③ 拓扑段 ---------- */}
      {containers.length > 0 && (
        <>
          <div {...stylex.props(styles.segmentTitle)}>③ 表组拓扑</div>
          {containers.map((container) => {
            const current = containerTableOf(container);
            return (
              <div key={container.displayKey} {...stylex.props(styles.bindRow)}>
                <span {...stylex.props(styles.bindKey)}>{container.displayKey}</span>
                <div {...stylex.props(styles.bindSelect)}>
                  <Select
                    value={current ?? ""}
                    onChange={(next) => changeContainerTable(container, next)}
                    ariaLabel={`子表绑定 ${container.displayKey}`}
                    placeholder="未选择子表"
                    options={containerOptions(current)}
                  />
                </div>
              </div>
            );
          })}
          <CardHint>
            选子表即声明表组成员与父子边（FORM_MAIN / FORM_SUB）；组内已占位表排除， ORDER
            根恒平台资产不可绑定。ASSOC / MANAGED 声明面归表建模管理页。
          </CardHint>
        </>
      )}

      {/* ---------- ④ 发布配置段（PublishConfigView slaKey/escalationKey 声明位——C4 S2 并入；
          数据源 = 宿主注入的管理页资产清单，包内零 HTTP——FormDesignContext 纪律） ---------- */}
      {context.publishConfigDraft === undefined ||
      context.onPublishConfigDraftChange === undefined ? (
        <CardHint>
          {
            "发布配置未接入（FormDesignContext.publishConfigDraft 未供给）——SLA/升级链发布声明编辑随宿主装配开放。"
          }
        </CardHint>
      ) : (
        <>
          <div {...stylex.props(styles.segmentTitle)}>④ 发布配置</div>
          <div {...stylex.props(styles.bindRow)}>
            <span {...stylex.props(styles.bindKey)}>SLA 策略</span>
            <div {...stylex.props(styles.bindSelect)}>
              <Select
                value={context.publishConfigDraft.slaKey ?? ""}
                onChange={(next) => {
                  context.onPublishConfigDraftChange?.({
                    ...context.publishConfigDraft!,
                    slaKey: next === "" ? null : next,
                  });
                }}
                ariaLabel="发布绑定 SLA 策略"
                placeholder="未绑定"
                options={(context.slaOptions ?? []).map((option) => ({
                  value: option.value,
                  label: option.label,
                }))}
              />
            </div>
          </div>
          <div {...stylex.props(styles.bindRow)}>
            <span {...stylex.props(styles.bindKey)}>升级链</span>
            <div {...stylex.props(styles.bindSelect)}>
              <Select
                value={context.publishConfigDraft.escalationKey ?? ""}
                onChange={(next) => {
                  context.onPublishConfigDraftChange?.({
                    ...context.publishConfigDraft!,
                    escalationKey: next === "" ? null : next,
                  });
                }}
                ariaLabel="发布绑定升级链"
                placeholder="未绑定"
                options={(context.escalationOptions ?? []).map((option) => ({
                  value: option.value,
                  label: option.label,
                }))}
              />
            </div>
          </div>
          <div {...stylex.props(styles.bindRow)}>
            <span {...stylex.props(styles.bindKey)}>办结闸（审核）</span>
            <div {...stylex.props(styles.bindSelect)}>
              <Select
                value={context.publishConfigDraft.completionGateKey ?? ""}
                onChange={(next) => {
                  context.onPublishConfigDraftChange?.({
                    ...context.publishConfigDraft!,
                    completionGateKey: next === "" ? null : next,
                  });
                }}
                ariaLabel="发布绑定办结闸审批模板"
                placeholder="未声明"
                options={(context.approvalTemplateOptions ?? []).map((option) => ({
                  value: option.value,
                  label: option.label,
                }))}
              />
            </div>
          </div>
          <CardHint>
            发布时声明锁定（publishConfig 随 publish 请求体落库——Check15 键存在性校验）； 清单源 =
            SLA 管理页资产（含停用标注）。办结闸 = COMPLETION 闸位审批模板（§4.11.13——办结申报
            改道审批，通过后办结 / 驳回退回处理中；清单源 = 已发布流程定义）。
          </CardHint>
        </>
      )}
    </CardShell>
  );
}
