import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import type { SchemaPlanStatus, TableStatus } from "./wire-types";

// 状态徽章（表清单 / 建模画布 / 方案面三页共用；StyleX 纪律——样式块与本文件使用点同文件字面量，
// 跨文件仅可导出组件不可导出 create 产物）。

const styles = stylex.create({
  chip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    display: "inline-flex",
    fontSize: 12,
    padding: "2px 8px",
    whiteSpace: "nowrap",
  },
  chipSuccess: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
    color: "var(--kx-success)",
  },
  chipDanger: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    color: "var(--kx-danger)",
  },
  chipWarning: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    color: "var(--kx-warning)",
  },
  chipPrimary: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    color: "var(--kx-primary)",
  },
  chipViolet: {
    backgroundColor: "var(--kx-violet-soft)",
    borderColor: "color-mix(in srgb, var(--kx-violet) 30%, transparent)",
    color: "var(--kx-violet)",
  },
});

export function StatusChip({ status }: { status: TableStatus }) {
  const { t } = useTranslation();
  const label =
    status === "DRAFT"
      ? t("tables.statusDraft")
      : status === "ACTIVE"
        ? t("tables.statusActive")
        : t("tables.statusArchived");
  const tone =
    status === "ACTIVE"
      ? styles.chipSuccess
      : status === "DRAFT"
        ? styles.chipWarning
        : styles.chip;
  return <span {...stylex.props(styles.chip, tone)}>{label}</span>;
}

export function PlanStatusChip({ status }: { status: SchemaPlanStatus }) {
  const { t } = useTranslation();
  const label =
    status === "PENDING_REVIEW"
      ? t("tables.planPending")
      : status === "APPROVED"
        ? t("tables.planApproved")
        : status === "EXECUTING"
          ? t("tables.planExecuting")
          : status === "SUCCESS"
            ? t("tables.planSuccess")
            : status === "FAILED"
              ? t("tables.planFailed")
              : status === "REJECTED"
                ? t("tables.planRejected")
                : t("tables.planNoChange");
  const tone =
    status === "SUCCESS"
      ? styles.chipSuccess
      : status === "FAILED"
        ? styles.chipDanger
        : status === "PENDING_REVIEW" || status === "EXECUTING"
          ? styles.chipWarning
          : status === "APPROVED"
            ? styles.chipPrimary
            : styles.chip;
  return <span {...stylex.props(styles.chip, tone)}>{label}</span>;
}
