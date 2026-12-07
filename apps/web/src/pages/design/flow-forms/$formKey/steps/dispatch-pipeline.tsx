import {
  Button,
  IconButton,
  LinkButton,
  ListRow,
  Panel,
  Select,
  Switch,
  Tag,
  Textarea,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useDispatcherCatalog } from "../../../../admin/dispatch/dispatchers/api";
import { ConfigSchemaForm } from "../../../../admin/dispatch/shared/config-schema-form";
import type { WorkOrderDispatchSpec } from "../../api";
import {
  DISPATCH_OP_KEYS,
  DISPATCH_RUNIF_KEYS,
  FALLBACK_CHAIN_KEYS,
  MULTI_PERSON_STRATEGY_KEYS,
} from "../../session";

const styles = stylex.create({
  stepCard: {
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 8,
    padding: 10,
  },
  stepCardActive: {
    borderColor: "var(--kx-primary)",
    boxShadow: "0 0 0 1px var(--kx-primary)",
  },
  stepHead: { alignItems: "center", display: "flex", gap: 8 },
  stepSelects: {
    display: "grid",
    gap: 8,
    gridTemplateColumns: "minmax(0, 1.7fr) minmax(0, 1fr) minmax(0, 1fr)",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "minmax(0, 1.4fr) minmax(0, 1fr) minmax(0, 1fr)",
    },
  },
  field: { display: "flex", flexDirection: "column", gap: 3, minWidth: 0 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  stepActions: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4, marginLeft: "auto" },
  configRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  configChip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 4,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    padding: "1px 6px",
  },
  configArea: {
    borderTop: "1px solid var(--kx-border)",
    paddingTop: 10,
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  grid2: { display: "grid", gap: 12, gridTemplateColumns: "minmax(0, 1fr) minmax(0, 1fr)" },
  chipRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  code: { fontFamily: "var(--kx-font-mono)", fontSize: 11.5 },
});

type Step = WorkOrderDispatchSpec["steps"][number];

/** 分派器键归一（spec 大写下划线词表 → 运行期小写连字符——后端 NodeDispatchDsl.normalizeDispatcher
 * 同语义词表对齐；目录 typeKey / configSchema 查询键 = 归一形，存量大写 spec 直配在此归一口径显示） */
function normalizeDispatcherKey(raw: string): string {
  return raw.trim().toLowerCase().replace(/_/g, "-");
}

/** 步骤 config 归一为对象（契约 required object；缺位/非对象形态防御回落空对象——表单只读写对象） */
function asConfig(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};
}

export function normalizeDispatchSpec<T extends WorkOrderDispatchSpec>(view: T): T {
  return {
    ...view,
    steps: view.steps.map((step) => ({
      ...step,
      dispatcher: normalizeDispatcherKey(step.dispatcher),
      config: asConfig(step.config),
    })),
  };
}

function summaryOf(config: Record<string, unknown>): [string, string][] {
  return Object.entries(config)
    .slice(0, 3)
    .map(([key, value]) => {
      const text =
        typeof value === "string"
          ? value
          : typeof value === "number" || typeof value === "boolean"
            ? String(value)
            : Array.isArray(value)
              ? `[${value.length}]`
              : "{…}";
      return [key, text];
    });
}

/** 「添加分派步骤」缺省分派器 = 产品缺省选择（可选集恒来自目录；该键停用/缺席时回落目录首个启用项） */
const DEFAULT_STEP_DISPATCHER = "org";

export function DispatchPipeline({
  spec,
  scopeKey,
  title,
  activeIndex,
  setActiveStep,
  patchSpec,
  conditionValue,
  onConditionChange,
  enabled,
  onToggle,
  emptyHint,
  conditionNote,
}: {
  spec: WorkOrderDispatchSpec;
  scopeKey?: string;
  title: string;
  activeIndex: number;
  setActiveStep: (index: number) => void;
  patchSpec: (patch: (spec: WorkOrderDispatchSpec) => Partial<WorkOrderDispatchSpec>) => void;
  conditionValue: string;
  onConditionChange: (value: string) => void;
  enabled?: boolean;
  onToggle?: (checked: boolean) => void;
  emptyHint: string;
  conditionNote: string;
}) {
  const { t } = useTranslation();
  const catalog = useDispatcherCatalog();
  const catalogItems = catalog.data ?? [];
  const enabledItems = catalogItems.filter((item) => item.enabled);

  /** 分派器下拉选项 = 目录启用项（现选中项已停用时保留在场——可辨可换）；目录未就绪 = 仅现值占位 */
  const dispatcherOptionsFor = (current: string) => {
    const pool = enabledItems.some((item) => item.typeKey === current)
      ? enabledItems
      : [...enabledItems, ...catalogItems.filter((item) => item.typeKey === current)];
    return pool.length === 0
      ? [{ value: current, label: current }]
      : pool.map((item) => ({ value: item.typeKey, label: item.title }));
  };

  const patchStep = (index: number, patch: Partial<Step>) => {
    patchSpec((view) => ({
      steps: view.steps.map((step, i) => (i === index ? { ...step, ...patch } : step)),
    }));
  };

  const removeStep = (index: number) => {
    patchSpec((view) => ({ steps: view.steps.filter((_, i) => i !== index) }));
    setActiveStep(Math.max(0, index - 1));
  };

  const moveStep = (index: number, delta: number) => {
    const target = index + delta;
    if (target < 0 || target >= spec.steps.length) return;
    patchSpec((view) => {
      const steps = [...view.steps];
      const moved = steps.splice(index, 1)[0];
      if (moved === undefined) return {};
      steps.splice(target, 0, moved);
      return { steps };
    });
    setActiveStep(target);
  };

  const addStep = () => {
    const dispatcher =
      enabledItems.find((item) => item.typeKey === DEFAULT_STEP_DISPATCHER)?.typeKey ??
      enabledItems[0]?.typeKey ??
      DEFAULT_STEP_DISPATCHER;
    patchSpec((view) => ({
      steps: [...view.steps, { dispatcher, op: "REPLACE", runIf: "ALWAYS", config: {} }],
    }));
    setActiveStep(spec.steps.length);
  };

  return (
    <>
      <Panel
        title={title}
        hint={scopeKey}
        actions={
          enabled !== undefined &&
          onToggle && (
            <div {...stylex.props(styles.stepHead)}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Enabled")}</span>
              <Switch
                checked={enabled}
                onChange={(checked) => {
                  onToggle(checked);
                }}
                ariaLabel={t("flowForms.s6Enabled")}
              />
            </div>
          )
        }
      >
        {spec.steps.length === 0 ? (
          <div {...stylex.props(styles.muted)}>{emptyHint}</div>
        ) : (
          spec.steps.map((step, index) => {
            const isActive = index === activeIndex;
            const summary = summaryOf(step.config);
            return (
              <div
                key={`${step.dispatcher}-${index}`}
                {...stylex.props(styles.stepCard, isActive && styles.stepCardActive)}
              >
                <div {...stylex.props(styles.stepHead)}>
                  <ListRow
                    variant="chip"
                    selected={isActive}
                    style={{ flexShrink: 0 }}
                    onClick={() => {
                      setActiveStep(index);
                    }}
                  >
                    {t("flowForms.s6StepN", { n: index + 1 })}
                  </ListRow>
                  <div {...stylex.props(styles.stepActions)}>
                    <IconButton
                      variant="secondary"
                      size="sm"
                      aria-label={t("flowForms.s6MoveUp")}
                      onClick={() => moveStep(index, -1)}
                    >
                      ↑
                    </IconButton>
                    <IconButton
                      variant="secondary"
                      size="sm"
                      aria-label={t("flowForms.s6MoveDown")}
                      onClick={() => moveStep(index, 1)}
                    >
                      ↓
                    </IconButton>
                    <IconButton
                      variant="secondary"
                      size="sm"
                      aria-label={t("flowForms.s6Delete")}
                      onClick={() => removeStep(index)}
                    >
                      ✕
                    </IconButton>
                  </div>
                </div>
                <div {...stylex.props(styles.stepSelects)}>
                  <div {...stylex.props(styles.field)}>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Dispatcher")}</span>
                    <Select
                      value={step.dispatcher}
                      // 换分派器 = 换参数表：config 清空重填（与分派规则编辑器同口径）
                      onChange={(value) => {
                        patchStep(index, { dispatcher: value, config: {} });
                      }}
                      ariaLabel={t("flowForms.s6Dispatcher")}
                      size="sm"
                      options={dispatcherOptionsFor(step.dispatcher)}
                    />
                  </div>
                  <div {...stylex.props(styles.field)}>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Merge")}</span>
                    <Select
                      value={step.op}
                      onChange={(value) => {
                        patchStep(index, { op: value });
                      }}
                      ariaLabel={t("flowForms.s6Merge")}
                      size="sm"
                      options={DISPATCH_OP_KEYS.map((key) => ({
                        value: key,
                        label: t(`flowForms.op${key.charAt(0)}${key.slice(1).toLowerCase()}`),
                      }))}
                    />
                  </div>
                  <div {...stylex.props(styles.field)}>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6RunWhen")}</span>
                    <Select
                      value={step.runIf}
                      onChange={(value) => {
                        patchStep(index, { runIf: value });
                      }}
                      ariaLabel={t("flowForms.s6RunWhen")}
                      size="sm"
                      options={DISPATCH_RUNIF_KEYS.map((key) => ({
                        value: key,
                        label: t(
                          key === "ALWAYS" ? "flowForms.runIfAlways" : "flowForms.runIfOnlyIfEmpty",
                        ),
                      }))}
                    />
                  </div>
                </div>
                <div {...stylex.props(styles.configRow)}>
                  {summary.length === 0 ? (
                    <span {...stylex.props(styles.muted)}>{t("flowForms.s6ConfigEmpty")}</span>
                  ) : (
                    summary.map(([key, value]) => (
                      <span key={key} {...stylex.props(styles.configChip)}>
                        {key}: {value}
                      </span>
                    ))
                  )}
                  <LinkButton
                    onClick={() => {
                      setActiveStep(index);
                    }}
                  >
                    {isActive ? t("flowForms.s6ConfigEditing") : t("flowForms.s6EditConfig")}
                  </LinkButton>
                </div>
                {isActive && (
                  // key = 节点:下标:分派器——任一变更即重挂（参数表本地态随新步骤/新定义重播种）
                  <div
                    key={`${scopeKey}:${index}:${step.dispatcher}`}
                    {...stylex.props(styles.configArea)}
                  >
                    <ConfigSchemaForm
                      compact
                      typeKey={step.dispatcher}
                      config={step.config}
                      onChange={(next) => patchStep(index, { config: next })}
                    />
                  </div>
                )}
              </div>
            );
          })
        )}
        <div>
          <Button size="sm" onClick={() => addStep()}>
            ＋ {t("flowForms.s6AddStep")}
          </Button>
        </div>
      </Panel>
      <div {...stylex.props(styles.grid2)}>
        <Panel title={t("flowForms.s6Strategy")} hint={t("flowForms.s6StrategyHint")}>
          <div {...stylex.props(styles.field)}>
            <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6MultiStrategy")}</span>
            <Select
              value={spec.multiPersonStrategy ?? ""}
              onChange={(value) => {
                patchSpec(() => ({ multiPersonStrategy: value === "" ? null : value }));
              }}
              ariaLabel={t("flowForms.s6MultiStrategy")}
              size="sm"
              options={[
                { value: "", label: t("flowForms.strategyNone") },
                ...MULTI_PERSON_STRATEGY_KEYS.map((key) => ({
                  value: key,
                  label: t(`flowForms.strategy${key}`),
                })),
              ]}
            />
          </div>
          <div {...stylex.props(styles.field)}>
            <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Fallback")}</span>
            <div {...stylex.props(styles.chipRow)}>
              {(spec.fallbackChain ?? []).map((key, index) => (
                <Tag key={key} tone="muted">
                  <span {...stylex.props(styles.code)}>{index + 1}</span>
                  {t(`flowForms.fallback${key}`)}
                  <IconButton
                    variant="ghost"
                    size="xs"
                    aria-label={`${t("flowForms.s6Delete")} ${key}`}
                    onClick={() => {
                      patchSpec((view) => ({
                        fallbackChain: (view.fallbackChain ?? []).filter((k) => k !== key),
                      }));
                    }}
                  >
                    ×
                  </IconButton>
                </Tag>
              ))}
              {FALLBACK_CHAIN_KEYS.filter((key) => !(spec.fallbackChain ?? []).includes(key)).map(
                (key) => (
                  <LinkButton
                    key={key}
                    onClick={() => {
                      patchSpec((view) => ({
                        fallbackChain: [...(view.fallbackChain ?? []), key],
                      }));
                    }}
                  >
                    ＋ {t(`flowForms.fallback${key}`)}
                  </LinkButton>
                ),
              )}
            </div>
            <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6FallbackHint")}</span>
          </div>
        </Panel>
        <Panel title={t("flowForms.s6Condition")} hint={t("flowForms.s6ConditionHint")}>
          <Textarea
            value={conditionValue}
            onChange={(value) => {
              onConditionChange(value);
            }}
            mono
            rows={5}
            ariaLabel={t("flowForms.s6Condition")}
            placeholder="priority >= 3"
          />
          <div {...stylex.props(styles.muted)}>{conditionNote}</div>
        </Panel>
      </div>
    </>
  );
}
