// 分派规则草稿编辑器（详情页「编辑」态内嵌——PUT /dispatch-rules/{id}，versionNo 乐观锁 40902；
// 已发布不可修改 40935 = 编辑器仅 DRAFT 态开放，调整已发布版本走「复制为草稿」）。
// 组合管道（D22/D47）：步骤按序应集 acc = op(acc, S)——首步禁 INTERSECT（42255 客户端预检镜像）、
// op 选项 = 目录 supportedOps、分派器停用/未注册保存即拒（40435）。步骤配置控件 = configSchema
// x-* 注解驱动的共享表单 shared/config-schema-form（流程表单步⑥ 节点分派同一单源）；
// 空值 = 删键 = 运行时读投影同名变量（双通道取参语义）。
import { ApiError, type dispatchComponents } from "@kortex/api-client";
import {
  Button,
  FieldHint,
  Input,
  Panel,
  Segmented,
  Select,
  Switch,
  Textarea,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import type { CatalogItem } from "../dispatchers/model";
import { ConfigKeySetInput, ConfigSchemaForm } from "../shared/config-schema-form";
import {
  errText,
  useRegionListsForPick,
  useDispatchRuleMutations,
  useDispatchersForPick,
  type DispatchRule,
} from "./api";
import {
  ConditionNodeView,
  detailStyles,
  leafOpKeys,
  type ConditionLeafOp,
  type ConditionNode,
} from "./rule-shared";
import { ensureDispatchRulesStrings } from "./strings";

type DispatchStep = dispatchComponents["schemas"]["DispatchStep"];
type StepRunIf = dispatchComponents["schemas"]["StepRunIf"];
type RuleInputVar = dispatchComponents["schemas"]["RuleInputVar"];
type DispatchRuleUpsert = dispatchComponents["schemas"]["DispatchRuleUpsert"];

type StepOpValue = DispatchStep["op"];
type RunIfValue = StepRunIf;

const CONDITION_GROUP_OPS = ["AND", "OR"] as const;
type CondGroupOp = (typeof CONDITION_GROUP_OPS)[number];

interface StepDraft {
  dispatcher: string;
  config: Record<string, unknown>;
  op: StepOpValue;
  runIf: RunIfValue;
}

interface VarDraft {
  varKey: string;
  name: string;
  dataType: RuleInputVar["dataType"];
  dictKey: string;
  required: boolean;
  defaultValue: string;
  description: string;
}

/** 结构化条件叶子草稿（originalValue 保形——未触碰的值原样回写，避免 number/array 静默变形） */
interface LeafDraft {
  var: string;
  op: ConditionLeafOp;
  valueText: string;
  originalValue: unknown;
}

type CondMode = "none" | "structured" | "script";

const styles = stylex.create({
  stack: { alignItems: "stretch", display: "flex", flexDirection: "column", gap: 12 },
  hintRow: { color: "var(--kx-fg-muted)", fontSize: 12, lineHeight: 1.55 },
  formRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  formRowTight: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 4 },
  fieldLabel: { color: "var(--kx-fg-muted)", display: "block", fontSize: 12, marginBottom: 4 },
  labelInline: { color: "var(--kx-fg-muted)", fontSize: 12 },
  errorRow: {
    backgroundColor: "color-mix(in srgb, var(--kx-danger) 8%, transparent)",
    borderRadius: 8,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  actions: { alignItems: "center", display: "flex", gap: 8, justifyContent: "flex-end" },
  condLeafRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  condVar: { flex: "0 0 220px", minWidth: 0 },
  condOp: { flex: "0 0 140px" },
  condValue: { flex: "1 1 220px", minWidth: 180 },
  varsScroll: { minWidth: 0, overflowX: "auto" },
  varsGrid: { display: "flex", flexDirection: "column", gap: 6, minWidth: 980 },
  varsHead: {
    color: "var(--kx-fg-muted)",
    display: "grid",
    fontSize: 12,
    gap: 8,
    gridTemplateColumns: "160px 150px 110px 140px 64px 110px minmax(0,1fr) 32px",
  },
  varsRow: {
    alignItems: "center",
    display: "grid",
    gap: 8,
    gridTemplateColumns: "160px 150px 110px 140px 64px 110px minmax(0,1fr) 32px",
  },
  stepGrid: {
    alignItems: "center",
    display: "grid",
    gap: 8,
    gridTemplateColumns: "64px minmax(200px, 1.2fr) 150px 170px auto",
    "@media (max-width: 1023px)": { gridTemplateColumns: "64px minmax(0, 1fr)" },
  },
  removeCell: { display: "flex", justifyContent: "flex-end" },
});

const opLabelKey: Record<StepOpValue, string> = {
  REPLACE: "opREPLACE",
  UNION: "opUNION",
  INTERSECT: "opINTERSECT",
};

const runIfLabelKey: Record<RunIfValue, string> = {
  ALWAYS: "runIfALWAYS",
  ONLY_IF_EMPTY: "runIfONLY_IF_EMPTY",
};

const isGroupOp = (op: string): op is "AND" | "OR" | "NOT" =>
  op === "AND" || op === "OR" || op === "NOT";

/* ---------- 条件树初值化（平铺可编辑 / 深层锁定保形） ---------- */

function isLeafNode(node: ConditionNode): boolean {
  return !isGroupOp(node.op);
}

function initCondition(rule: DispatchRule): {
  mode: CondMode;
  group: CondGroupOp;
  leaves: LeafDraft[];
  deepOriginal: ConditionNode | null;
  script: string;
} {
  const script = rule.conditionScript ?? "";
  if (script !== "") {
    return { mode: "script", group: "AND", leaves: [], deepOriginal: null, script };
  }
  const cond = rule.condition as unknown as ConditionNode | null | undefined;
  if (cond === null || cond === undefined) {
    return { mode: "none", group: "AND", leaves: [], deepOriginal: null, script: "" };
  }
  if ((cond.op === "AND" || cond.op === "OR") && cond.children.every(isLeafNode)) {
    return {
      mode: "structured",
      group: cond.op,
      leaves: cond.children.map((child) => leafToDraft(child)),
      deepOriginal: null,
      script: "",
    };
  }
  // 深层树（嵌套组 / NOT）——图形编辑不支持，保存原样保留
  return { mode: "structured", group: "AND", leaves: [], deepOriginal: cond, script: "" };
}

function leafToDraft(node: ConditionNode): LeafDraft {
  const leaf = node as Extract<ConditionNode, { op: ConditionLeafOp }>;
  return {
    var: leaf.var,
    op: leaf.op,
    valueText: valueToText(leaf.value),
    originalValue: leaf.value,
  };
}

function valueToText(value: unknown): string {
  if (value === undefined || value === null) return "";
  if (Array.isArray(value)) return value.map((item) => valueToText(item)).join(", ");
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}

function leafFromDraft(leaf: LeafDraft): unknown {
  const untouched = valueToText(leaf.originalValue) === leaf.valueText;
  if (leaf.op === "in") {
    if (untouched && Array.isArray(leaf.originalValue)) return leaf.originalValue;
    return leaf.valueText
      .split(/[,，]/)
      .map((part) => part.trim())
      .filter((part) => part !== "");
  }
  return untouched ? leaf.originalValue : leaf.valueText;
}

/* ---------- 步骤/入参初值化 ---------- */

function initSteps(rule: DispatchRule): StepDraft[] {
  return rule.steps.map((step) => ({
    dispatcher: step.dispatcher,
    config: { ...(step.config ?? {}) },
    op: step.op,
    runIf: (step.runIf ?? "ALWAYS") as RunIfValue,
  }));
}

function initVars(rule: DispatchRule): VarDraft[] {
  return (rule.inputVars ?? []).map((v) => ({
    varKey: v.varKey,
    name: v.name,
    dataType: v.dataType,
    dictKey: v.dictKey ?? "",
    required: v.required === true,
    defaultValue: v.defaultValue ?? "",
    description: v.description ?? "",
  }));
}

function keySetOf(value: unknown): string[] {
  if (Array.isArray(value)) return value.map((item) => String(item));
  if (value === undefined || value === null || value === "") return [];
  return [String(value)];
}

/* ---------- 主编辑器 ---------- */

export function RuleEditor({
  rule,
  onCancel,
  onSaved,
}: {
  rule: DispatchRule;
  onCancel: () => void;
  onSaved: () => void;
}) {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const { update } = useDispatchRuleMutations();
  const catalog = useDispatchersForPick(true);
  const regionLists = useRegionListsForPick(true);

  const initial = initCondition(rule);
  const [name, setName] = useState(rule.name);
  const [steps, setSteps] = useState<StepDraft[]>(() => initSteps(rule));
  const [vars, setVars] = useState<VarDraft[]>(() => initVars(rule));
  const [condMode, setCondMode] = useState<CondMode>(initial.mode);
  const [condGroup, setCondGroup] = useState<CondGroupOp>(initial.group);
  const [leaves, setLeaves] = useState<LeafDraft[]>(initial.leaves);
  const [deepOriginal, setDeepOriginal] = useState<ConditionNode | null>(initial.deepOriginal);
  const [scriptText, setScriptText] = useState(initial.script);
  const [geoKeys, setGeoKeys] = useState<string[]>(keySetOf(rule.geoListKeys));
  const [pendingType, setPendingType] = useState("");
  const [error, setError] = useState("");

  const catalogItems = catalog.data ?? [];
  const enabledItems = catalogItems.filter((item) => item.enabled);
  const regionListsEnabled = (regionLists.data ?? []).filter((list) => list.status === "ENABLED");

  const patchStep = (index: number, patch: Partial<StepDraft>): void => {
    setSteps((prev) => prev.map((step, i) => (i === index ? { ...step, ...patch } : step)));
  };
  const moveStep = (index: number, dir: -1 | 1): void => {
    setSteps((prev) => {
      const target = index + dir;
      if (target < 0 || target >= prev.length) return prev;
      const next = [...prev];
      const moved = next[index]!;
      next.splice(index, 1);
      next.splice(target, 0, moved);
      return next;
    });
  };
  const removeStep = (index: number): void => {
    setSteps((prev) => prev.filter((_, i) => i !== index));
  };
  const addStep = (): void => {
    const item = enabledItems.find((candidate) => candidate.typeKey === pendingType);
    if (item === undefined) return;
    setSteps((prev) => [
      ...prev,
      {
        dispatcher: item.typeKey,
        config: {},
        op: (item.supportedOps[0] ?? "REPLACE") as StepOpValue,
        runIf: "ALWAYS",
      },
    ]);
    setPendingType("");
  };

  const save = (): void => {
    if (name.trim() === "") {
      setError(t("dispatchRules.editor.nameRequired"));
      return;
    }
    if (steps.length === 0) {
      setError(t("dispatchRules.editor.stepsEmpty"));
      return;
    }
    if (steps[0]!.op === "INTERSECT") {
      setError(t("dispatchRules.editor.firstStepIntersect"));
      return;
    }
    if (catalog.data !== undefined) {
      const broken = steps.find((step) => {
        const item = catalogItems.find((candidate) => candidate.typeKey === step.dispatcher);
        return item === undefined || !item.enabled;
      });
      if (broken !== undefined) {
        setError(`${broken.dispatcher}：${t("dispatchRules.editor.dispatcherUnavailable")}`);
        return;
      }
    }
    if (condMode === "structured" && deepOriginal === null && leaves.length === 0) {
      setError(t("dispatchRules.editor.condLeafRequired"));
      return;
    }
    if (condMode === "script" && scriptText.trim() === "") {
      setError(t("dispatchRules.editor.scriptRequired"));
      return;
    }
    if (vars.some((v) => v.varKey.trim() === "")) {
      setError(t("dispatchRules.editor.varKeyRequired"));
      return;
    }
    const dupes = vars
      .map((v) => v.varKey.trim())
      .filter((key, index, all) => all.indexOf(key) !== index);
    if (dupes.length > 0) {
      setError(t("dispatchRules.editor.varKeyDup", { keys: [...new Set(dupes)].join(" / ") }));
      return;
    }
    const missingDesc = vars.filter((v) => v.required && v.description.trim() === "");
    if (missingDesc.length > 0) {
      setError(
        t("dispatchRules.editor.requiredNeedsDesc", {
          keys: missingDesc.map((v) => v.varKey).join(" / "),
        }),
      );
      return;
    }

    const body: DispatchRuleUpsert = {
      name: name.trim(),
      steps: steps.map((step) => ({
        dispatcher: step.dispatcher,
        config: step.config,
        op: step.op,
        ...(step.runIf === "ONLY_IF_EMPTY" ? { runIf: step.runIf } : {}),
      })),
      inputVars: vars.map((v) => ({
        varKey: v.varKey.trim(),
        name: v.name.trim(),
        dataType: v.dataType,
        ...(v.dictKey.trim() === "" ? {} : { dictKey: v.dictKey.trim() }),
        required: v.required,
        ...(v.defaultValue.trim() === "" ? {} : { defaultValue: v.defaultValue.trim() }),
        ...(v.description.trim() === "" ? {} : { description: v.description.trim() }),
      })),
      conditionScript: null,
      geoListKeys: geoKeys.length === 0 ? null : geoKeys,
      versionNo: rule.versionNo,
    };
    if (condMode === "none") {
      body.condition = null;
    } else if (condMode === "script") {
      body.condition = null;
      body.conditionScript = scriptText;
    } else if (deepOriginal !== null) {
      body.condition = deepOriginal;
    } else {
      body.condition = {
        op: condGroup,
        children: leaves.map((leaf) => ({
          op: leaf.op,
          var: leaf.var,
          value: leafFromDraft(leaf),
        })),
      };
    }

    setError("");
    update.mutate(
      { id: rule.id, body },
      {
        onSuccess: () => {
          toast(t("dispatchRules.editor.saved"), "success");
          onSaved();
        },
        onError: (err) => {
          setError(
            err instanceof ApiError && err.code === 40902
              ? t("dispatchRules.editor.conflict")
              : errText(err),
          );
        },
      },
    );
  };

  const condOpOptions = Object.entries(leafOpKeys).map(([op, key]) => ({
    value: op,
    label: t(`dispatchRules.detail.${key}`),
  }));

  return (
    <div {...stylex.props(styles.stack)}>
      <Panel title={t("dispatchRules.editor.nameLabel")}>
        <Input
          value={name}
          onChange={setName}
          ariaLabel={t("dispatchRules.editor.nameLabel")}
          placeholder={t("dispatchRules.editor.nameLabel")}
        />
      </Panel>

      <Panel title={t("dispatchRules.editor.condModeLabel")}>
        <div {...stylex.props(styles.stack)}>
          <Segmented<CondMode>
            value={condMode}
            onChange={(mode) => {
              setCondMode(mode);
              setError("");
            }}
            options={[
              { value: "none", label: t("dispatchRules.editor.condModeNone") },
              { value: "structured", label: t("dispatchRules.editor.condModeStructured") },
              { value: "script", label: t("dispatchRules.editor.condModeScript") },
            ]}
            ariaLabel={t("dispatchRules.editor.condModeLabel")}
          />
          {condMode === "none" && (
            <span {...stylex.props(detailStyles.muted)}>
              {t("dispatchRules.detail.conditionNone")}
            </span>
          )}
          {condMode === "structured" && deepOriginal !== null && (
            <div {...stylex.props(styles.stack)}>
              <div {...stylex.props(styles.hintRow)}>{t("dispatchRules.editor.condDeepLock")}</div>
              <div>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    setDeepOriginal(null);
                    setLeaves([]);
                    setCondGroup("AND");
                  }}
                >
                  {t("dispatchRules.editor.condReset")}
                </Button>
              </div>
              <ConditionNodeView node={deepOriginal} />
            </div>
          )}
          {condMode === "structured" && deepOriginal === null && (
            <div {...stylex.props(styles.stack)}>
              <div {...stylex.props(styles.formRow)}>
                <span {...stylex.props(styles.labelInline)}>
                  {t("dispatchRules.editor.condGroupLabel")}
                </span>
                <Select
                  value={condGroup}
                  onChange={(value) => setCondGroup(value as CondGroupOp)}
                  options={CONDITION_GROUP_OPS.map((op) => ({
                    value: op,
                    label:
                      op === "AND"
                        ? t("dispatchRules.editor.condGroupAll")
                        : t("dispatchRules.editor.condGroupAny"),
                  }))}
                  ariaLabel={t("dispatchRules.editor.condGroupLabel")}
                  width={220}
                />
              </div>
              {leaves.map((leaf, index) => (
                <div key={index} {...stylex.props(styles.condLeafRow)}>
                  <div {...stylex.props(styles.condVar)}>
                    <Input
                      value={leaf.var}
                      onChange={(value) =>
                        setLeaves((prev) =>
                          prev.map((item, i) => (i === index ? { ...item, var: value } : item)),
                        )
                      }
                      ariaLabel={`${t("dispatchRules.editor.condVarLabel")} ${index + 1}`}
                      placeholder={t("dispatchRules.editor.condVarPlaceholder")}
                      mono
                    />
                  </div>
                  <div {...stylex.props(styles.condOp)}>
                    <Select
                      value={leaf.op}
                      onChange={(value) =>
                        setLeaves((prev) =>
                          prev.map((item, i) =>
                            i === index ? { ...item, op: value as ConditionLeafOp } : item,
                          ),
                        )
                      }
                      options={condOpOptions}
                      ariaLabel={`${t("dispatchRules.editor.condOpLabel")} ${index + 1}`}
                    />
                  </div>
                  <div {...stylex.props(styles.condValue)}>
                    <Input
                      value={leaf.valueText}
                      onChange={(value) =>
                        setLeaves((prev) =>
                          prev.map((item, i) =>
                            i === index ? { ...item, valueText: value } : item,
                          ),
                        )
                      }
                      ariaLabel={`${t("dispatchRules.editor.condValueLabel")} ${index + 1}`}
                      placeholder={t("dispatchRules.editor.condValuePlaceholder")}
                      mono
                    />
                  </div>
                  <Button
                    size="sm"
                    variant="secondary"
                    onClick={() => setLeaves((prev) => prev.filter((_, i) => i !== index))}
                  >
                    {t("dispatchRules.editor.removeStep")}
                  </Button>
                </div>
              ))}
              <div>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() =>
                    setLeaves((prev) => [
                      ...prev,
                      { var: "", op: "eq", valueText: "", originalValue: undefined },
                    ])
                  }
                >
                  {t("dispatchRules.editor.condAddLeaf")}
                </Button>
              </div>
            </div>
          )}
          {condMode === "script" && (
            <div {...stylex.props(styles.stack)}>
              <Textarea
                value={scriptText}
                onChange={setScriptText}
                rows={6}
                mono
                ariaLabel={t("dispatchRules.editor.condModeScript")}
                placeholder={t("dispatchRules.editor.scriptPlaceholder")}
              />
              <FieldHint>{t("dispatchRules.detail.conditionScriptLabel")}</FieldHint>
            </div>
          )}
        </div>
      </Panel>

      <Panel title={t("dispatchRules.editor.stepsTitle")}>
        <div {...stylex.props(styles.stack)}>
          <FieldHint>{t("dispatchRules.editor.stepsHint")}</FieldHint>
          {steps.map((step, index) => (
            <StepCard
              key={index}
              step={step}
              index={index}
              count={steps.length}
              catalogItems={catalogItems}
              onPatch={(patch) => patchStep(index, patch)}
              onRemove={() => removeStep(index)}
              onMove={(dir) => moveStep(index, dir)}
            />
          ))}
          <div {...stylex.props(styles.formRow)}>
            <Select
              value={pendingType}
              onChange={setPendingType}
              options={enabledItems.map((item) => ({
                value: item.typeKey,
                label: `${item.title} · ${item.typeKey}`,
              }))}
              placeholder={t("dispatchRules.editor.addStepPick")}
              ariaLabel={t("dispatchRules.editor.addStepPick")}
              width={280}
            />
            <Button size="sm" variant="primary" disabled={pendingType === ""} onClick={addStep}>
              {t("dispatchRules.editor.addStep")}
            </Button>
          </div>
        </div>
      </Panel>

      <Panel title={t("dispatchRules.editor.varsTitle")}>
        <div {...stylex.props(styles.stack)}>
          <FieldHint>{t("dispatchRules.editor.varsHint")}</FieldHint>
          {vars.length > 0 && (
            <div {...stylex.props(styles.varsScroll)}>
              <div {...stylex.props(styles.varsGrid)}>
                <div {...stylex.props(styles.varsHead)}>
                  <span>varKey</span>
                  <span>{t("dispatchRules.detail.colVarName")}</span>
                  <span>{t("dispatchRules.detail.colDataType")}</span>
                  <span>dictKey</span>
                  <span>{t("dispatchRules.detail.colRequired")}</span>
                  <span>{t("dispatchRules.detail.colDefault")}</span>
                  <span>{t("dispatchRules.editor.varDescPlaceholder")}</span>
                  <span />
                </div>
                {vars.map((v, index) => (
                  <div key={index} {...stylex.props(styles.varsRow)}>
                    <Input
                      value={v.varKey}
                      onChange={(value) =>
                        setVars((prev) =>
                          prev.map((item, i) => (i === index ? { ...item, varKey: value } : item)),
                        )
                      }
                      ariaLabel={`varKey ${index + 1}`}
                      placeholder={t("dispatchRules.editor.varKeyPlaceholder")}
                      mono
                    />
                    <Input
                      value={v.name}
                      onChange={(value) =>
                        setVars((prev) =>
                          prev.map((item, i) => (i === index ? { ...item, name: value } : item)),
                        )
                      }
                      ariaLabel={`${t("dispatchRules.detail.colVarName")} ${index + 1}`}
                      placeholder={t("dispatchRules.editor.varNamePlaceholder")}
                    />
                    <Select
                      value={v.dataType}
                      onChange={(value) =>
                        setVars((prev) =>
                          prev.map((item, i) =>
                            i === index
                              ? { ...item, dataType: value as VarDraft["dataType"] }
                              : item,
                          ),
                        )
                      }
                      options={(
                        [
                          "TEXT",
                          "NUMBER",
                          "BOOLEAN",
                          "DATE",
                          "DATETIME",
                          "DICT",
                          "REGION",
                          "COORD",
                          "PERSON",
                          "ORG",
                        ] as const
                      ).map((dataType) => ({
                        value: dataType,
                        label: t(`dispatchRules.editor.dataType_${dataType}`),
                      }))}
                      ariaLabel={`${t("dispatchRules.detail.colDataType")} ${index + 1}`}
                    />
                    <Input
                      value={v.dictKey}
                      onChange={(value) =>
                        setVars((prev) =>
                          prev.map((item, i) => (i === index ? { ...item, dictKey: value } : item)),
                        )
                      }
                      ariaLabel={`dictKey ${index + 1}`}
                      placeholder={t("dispatchRules.editor.dictKeyPlaceholder")}
                      mono
                    />
                    <Switch
                      checked={v.required}
                      onChange={(next) =>
                        setVars((prev) =>
                          prev.map((item, i) => (i === index ? { ...item, required: next } : item)),
                        )
                      }
                      ariaLabel={`${t("dispatchRules.detail.colRequired")} ${index + 1}`}
                    />
                    <Input
                      value={v.defaultValue}
                      onChange={(value) =>
                        setVars((prev) =>
                          prev.map((item, i) =>
                            i === index ? { ...item, defaultValue: value } : item,
                          ),
                        )
                      }
                      ariaLabel={`${t("dispatchRules.detail.colDefault")} ${index + 1}`}
                      placeholder={t("dispatchRules.editor.varDefaultPlaceholder")}
                      mono
                    />
                    <Input
                      value={v.description}
                      onChange={(value) =>
                        setVars((prev) =>
                          prev.map((item, i) =>
                            i === index ? { ...item, description: value } : item,
                          ),
                        )
                      }
                      ariaLabel={`${t("dispatchRules.editor.varDescPlaceholder")} ${index + 1}`}
                      placeholder={t("dispatchRules.editor.varDescPlaceholder")}
                    />
                    <div {...stylex.props(styles.removeCell)}>
                      <Button
                        size="sm"
                        variant="secondary"
                        onClick={() => setVars((prev) => prev.filter((_, i) => i !== index))}
                      >
                        {t("dispatchRules.editor.removeStep")}
                      </Button>
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
          <div>
            <Button
              size="sm"
              variant="secondary"
              onClick={() =>
                setVars((prev) => [
                  ...prev,
                  {
                    varKey: "",
                    name: "",
                    dataType: "TEXT",
                    dictKey: "",
                    required: false,
                    defaultValue: "",
                    description: "",
                  },
                ])
              }
            >
              {t("dispatchRules.editor.addVar")}
            </Button>
          </div>
        </div>
      </Panel>

      <Panel title={t("dispatchRules.editor.geoTitle")}>
        <div {...stylex.props(styles.stack)}>
          <FieldHint>{t("dispatchRules.editor.geoHint")}</FieldHint>
          <ConfigKeySetInput
            value={geoKeys}
            onSet={(next) => setGeoKeys(keySetOf(next))}
            suggestions={regionListsEnabled}
            ariaLabel={t("dispatchRules.editor.geoTitle")}
            placeholder="region-list keys"
          />
        </div>
      </Panel>

      {error !== "" && (
        <div role="alert" {...stylex.props(styles.errorRow)}>
          {error}
        </div>
      )}
      <div {...stylex.props(styles.actions)}>
        <Button variant="secondary" onClick={onCancel}>
          {t("dispatchRules.common.cancel")}
        </Button>
        <Button variant="primary" disabled={update.isPending} onClick={save}>
          {t("dispatchRules.editor.save")}
        </Button>
      </div>
    </div>
  );
}

/* ---------- 步骤卡片（分派器 + op + runIf + configSchema 驱动配置） ---------- */

function StepCard({
  step,
  index,
  count,
  catalogItems,
  onPatch,
  onRemove,
  onMove,
}: {
  step: StepDraft;
  index: number;
  count: number;
  catalogItems: CatalogItem[];
  onPatch: (patch: Partial<StepDraft>) => void;
  onRemove: () => void;
  onMove: (dir: -1 | 1) => void;
}) {
  const { t } = useTranslation();
  const item = catalogItems.find((candidate) => candidate.typeKey === step.dispatcher);
  const enabledOptions = catalogItems.filter((candidate) => candidate.enabled);
  const options = item !== undefined && !item.enabled ? [...enabledOptions, item] : enabledOptions;
  const opOptions = (item?.supportedOps ?? (["REPLACE", "UNION", "INTERSECT"] as StepOpValue[]))
    // 首步禁 INTERSECT（42255）——选项面直接收掉，保存预检兜底
    .filter((op) => index > 0 || op !== "INTERSECT")
    .map((op) => ({ value: op, label: t(`dispatchRules.detail.${opLabelKey[op]}`) }));

  return (
    <div {...stylex.props(detailStyles.stepCard)}>
      <div {...stylex.props(styles.stepGrid)}>
        <span>{t("dispatchRules.detail.stepNo", { step: index + 1 })}</span>
        <Select
          value={step.dispatcher}
          onChange={(value) => {
            const next = catalogItems.find((candidate) => candidate.typeKey === value);
            onPatch({
              dispatcher: value,
              config: {},
              op: (next?.supportedOps[0] ?? "REPLACE") as StepOpValue,
            });
          }}
          options={options.map((candidate) => ({
            value: candidate.typeKey,
            label: `${candidate.title} · ${candidate.typeKey}`,
          }))}
          ariaLabel={`${t("dispatchRules.detail.stepDispatcher")} ${index + 1}`}
        />
        <Select
          value={step.op}
          onChange={(value) => onPatch({ op: value as StepOpValue })}
          options={opOptions}
          ariaLabel={`${t("dispatchRules.detail.stepOp")} ${index + 1}`}
        />
        <Select
          value={step.runIf}
          onChange={(value) => onPatch({ runIf: value as RunIfValue })}
          options={(Object.keys(runIfLabelKey) as RunIfValue[]).map((runIf) => ({
            value: runIf,
            label: t(`dispatchRules.detail.${runIfLabelKey[runIf]}`),
          }))}
          ariaLabel={`${t("dispatchRules.detail.stepRunIf")} ${index + 1}`}
        />
        <div {...stylex.props(styles.formRowTight)}>
          <Button size="sm" variant="secondary" disabled={index === 0} onClick={() => onMove(-1)}>
            {t("dispatchRules.editor.moveUp")}
          </Button>
          <Button
            size="sm"
            variant="secondary"
            disabled={index === count - 1}
            onClick={() => onMove(1)}
          >
            {t("dispatchRules.editor.moveDown")}
          </Button>
          <Button size="sm" variant="secondary" onClick={onRemove}>
            {t("dispatchRules.editor.removeStep")}
          </Button>
        </div>
      </div>
      {step.dispatcher !== "" && <StepConfig step={step} onPatch={onPatch} />}
    </div>
  );
}

function StepConfig({
  step,
  onPatch,
}: {
  step: StepDraft;
  onPatch: (patch: Partial<StepDraft>) => void;
}) {
  return (
    // key = 分派器键：换型即整块 remount（NumberField 本地态随新 schema 重播种）
    <div key={step.dispatcher}>
      <ConfigSchemaForm
        typeKey={step.dispatcher}
        config={step.config}
        onChange={(next) => onPatch({ config: next })}
      />
    </div>
  );
}
