// 画布属性面板·节点扩展卡（会签 / 超时动作 / 消息规则 / 分派参数）。
// 四族都是 kortex: 节点级扩展（挂 userTask 的 extensionElements），写通道统一
// writeKortexExtension / removeKortexExtension（modeling.updateProperties 命令栈，不直改 businessObject）。
// 文本类本地草稿 + blur 提交；开关 / 分段即改即写。空值语义 = 整卡摘除扩展，引擎缺省接管。
import {
  readKortexExtension,
  removeKortexExtension,
  writeKortexExtension,
  type FlowBusinessObject,
  type FlowElementLike,
  type KortexExtensionElement,
  type Modeler,
} from "@kortex/bpmn";
import { Button, Checkbox, FieldHint, Input, Segmented, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { attrOf, hasBlankCsvSegment, splitCsv } from "./flow-canvas-panel-utils";

const styles = stylex.create({
  card: {
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 0",
  },
  cardTitle: { fontSize: 12, fontWeight: 600 },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
  checks: { display: "flex", flexDirection: "column", gap: 4 },
});

/** 节点级 businessObject 最小扩展面（标准 MI 容器 + kortex 扩展族） */
interface NodeBusinessObject extends FlowBusinessObject {
  loopCharacteristics?: { isSequential?: boolean } | undefined;
}

const APPROVAL_POLICIES = ["ALL", "ANY", "M_OF_N"] as const;
type ApprovalPolicyValue = (typeof APPROVAL_POLICIES)[number];

const TIMEOUT_ACTIONS = [
  { value: "REMIND", labelKey: "panelTimeoutRemind" },
  { value: "AUTO_APPROVE", labelKey: "panelTimeoutAutoApprove" },
  { value: "AUTO_REJECT", labelKey: "panelTimeoutAutoReject" },
  { value: "URGE", labelKey: "panelTimeoutUrge" },
  { value: "ESCALATE", labelKey: "panelTimeoutEscalate" },
  { value: "TRANSFER", labelKey: "panelTimeoutTransfer" },
] as const;

function PropertyCard({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{title}</span>
      {children}
    </div>
  );
}

/** 扩展元素正文（kortex:dispatch 以元素文本承载 DSL，moddle isBody 属性名 = body） */
function extensionBody(ext: KortexExtensionElement | undefined): string {
  const value = ext?.body;
  return typeof value === "string" ? value : "";
}

/**
 * 会签策略卡（kortex:approval —— policy ALL|ANY|M_OF_N，m 仅 M_OF_N 携带且 ≥1）。
 * 引擎按 MI 判定会签：无 multiInstanceLoopCharacteristics 的节点写 approval 是死配置
 * （toApproval 以 node.mi 为前置），故非 MI 节点只给提示 + 清除出口，不开放写面。
 */
export function ApprovalCard({ modeler, element }: { modeler: Modeler; element: FlowElementLike }) {
  const { t } = useTranslation();
  const businessObject = element.businessObject as NodeBusinessObject;
  const ext = readKortexExtension(businessObject, "kortex:Approval");
  const mi = businessObject.loopCharacteristics;
  const [policy, setPolicy] = useState<ApprovalPolicyValue>(() => {
    const raw = attrOf(ext, "policy");
    return raw === "ANY" || raw === "M_OF_N" ? raw : "ALL";
  });
  const [m, setM] = useState(attrOf(ext, "m"));
  const [mInvalid, setMInvalid] = useState(false);
  const [cleared, setCleared] = useState(false);

  const commit = (next: { policy: ApprovalPolicyValue; m: string }) => {
    if (next.policy === "ALL") {
      if (readKortexExtension(businessObject, "kortex:Approval") !== undefined) {
        removeKortexExtension(modeler, element, "kortex:Approval");
      }
      return;
    }
    if (next.policy === "M_OF_N") {
      const parsed = Number(next.m.trim());
      if (next.m.trim() === "" || !Number.isInteger(parsed) || parsed < 1) {
        setMInvalid(true);
        return;
      }
      setMInvalid(false);
      writeKortexExtension(modeler, element, "kortex:Approval", {
        policy: "M_OF_N",
        m: parsed,
      });
      return;
    }
    setMInvalid(false);
    writeKortexExtension(modeler, element, "kortex:Approval", { policy: "ANY" });
  };

  if (mi === undefined) {
    return (
      <PropertyCard title={t("flowForms.panelApproval")}>
        <FieldHint tone="danger">{t("flowForms.panelApprovalNoMi")}</FieldHint>
        {ext !== undefined && !cleared && (
          <Button
            size="sm"
            variant="ghost"
            onClick={() => {
              removeKortexExtension(modeler, element, "kortex:Approval");
              setCleared(true);
            }}
          >
            {t("flowForms.panelApprovalClear")}
          </Button>
        )}
      </PropertyCard>
    );
  }

  return (
    <PropertyCard title={t("flowForms.panelApproval")}>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelApprovalPolicy")}</span>
        <Segmented<ApprovalPolicyValue>
          size="sm"
          value={policy}
          ariaLabel={t("flowForms.panelApprovalPolicy")}
          onChange={(next) => {
            setPolicy(next);
            commit({ policy: next, m });
          }}
          options={[
            { value: "ALL", label: t("flowForms.panelApprovalAll") },
            { value: "ANY", label: t("flowForms.panelApprovalAny") },
            { value: "M_OF_N", label: t("flowForms.panelApprovalMOfN") },
          ]}
        />
      </div>
      {policy === "M_OF_N" && (
        <div {...stylex.props(styles.fieldCol)}>
          <span {...stylex.props(styles.label)}>{t("flowForms.panelApprovalM")}</span>
          <Input
            value={m}
            onChange={setM}
            mono
            invalid={mInvalid}
            ariaLabel={t("flowForms.panelApprovalM")}
            onBlur={() => commit({ policy, m })}
          />
          {mInvalid && <FieldHint tone="danger">{t("flowForms.panelApprovalInvalidM")}</FieldHint>}
          <FieldHint>{t("flowForms.panelApprovalMHint")}</FieldHint>
        </div>
      )}
    </PropertyCard>
  );
}

/**
 * 超时动作卡（kortex:timeoutAction@actions —— 六值 CSV：引擎内三值 ∪ 跨域三键）。
 * 顺序 MI 只允许 REMIND（V5_SEQUENTIAL_MI_TIMEOUT），其余动作在本卡停用。
 */
export function TimeoutActionCard({
  modeler,
  element,
}: {
  modeler: Modeler;
  element: FlowElementLike;
}) {
  const { t } = useTranslation();
  const businessObject = element.businessObject as NodeBusinessObject;
  const ext = readKortexExtension(businessObject, "kortex:TimeoutAction");
  const sequential = businessObject.loopCharacteristics?.isSequential === true;
  const [selected, setSelected] = useState<string[]>(() =>
    splitCsv(attrOf(ext, "actions")).filter((value) => value !== ""),
  );

  const commit = (next: string[]) => {
    const ordered = TIMEOUT_ACTIONS.map((action) => action.value).filter((value) =>
      next.includes(value),
    );
    if (ordered.length === 0) {
      if (readKortexExtension(businessObject, "kortex:TimeoutAction") !== undefined) {
        removeKortexExtension(modeler, element, "kortex:TimeoutAction");
      }
      return;
    }
    writeKortexExtension(modeler, element, "kortex:TimeoutAction", {
      actions: ordered.join(","),
    });
  };

  const toggle = (value: string, checked: boolean) => {
    const next = checked ? [...selected, value] : selected.filter((item) => item !== value);
    setSelected(next);
    commit(next);
  };

  return (
    <PropertyCard title={t("flowForms.panelTimeout")}>
      <div {...stylex.props(styles.checks)}>
        {TIMEOUT_ACTIONS.map((action) => (
          <Checkbox
            key={action.value}
            checked={selected.includes(action.value)}
            label={t(`flowForms.${action.labelKey}`)}
            // 顺序 MI 只允许 REMIND：已勾的非法动作仍可取消（清理存量死配置），未勾的不可新增
            disabled={sequential && action.value !== "REMIND" && !selected.includes(action.value)}
            onChange={(checked) => toggle(action.value, checked)}
          />
        ))}
      </div>
      {sequential && <FieldHint tone="danger">{t("flowForms.panelTimeoutSequential")}</FieldHint>}
      <FieldHint>{t("flowForms.panelTimeoutHint")}</FieldHint>
    </PropertyCard>
  );
}

/** 消息规则卡（kortex:messageRuleKeys@keys —— CSV；空段发布期会被拦，本地即时报） */
export function MessageRuleKeysCard({
  modeler,
  element,
}: {
  modeler: Modeler;
  element: FlowElementLike;
}) {
  const { t } = useTranslation();
  const businessObject = element.businessObject;
  const ext = readKortexExtension(businessObject, "kortex:MessageRuleKeys");
  const [keys, setKeys] = useState(attrOf(ext, "keys"));
  const invalid = keys.trim() !== "" && hasBlankCsvSegment(keys);

  const commit = () => {
    const next = keys.trim();
    if (invalid) return;
    if (next === "") {
      if (readKortexExtension(businessObject, "kortex:MessageRuleKeys") !== undefined) {
        removeKortexExtension(modeler, element, "kortex:MessageRuleKeys");
      }
      return;
    }
    if (next === attrOf(readKortexExtension(businessObject, "kortex:MessageRuleKeys"), "keys")) {
      return;
    }
    writeKortexExtension(modeler, element, "kortex:MessageRuleKeys", { keys: next });
  };

  return (
    <PropertyCard title={t("flowForms.panelMessageRules")}>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelMessageKeys")}</span>
        <Input
          value={keys}
          onChange={setKeys}
          mono
          invalid={invalid}
          ariaLabel={t("flowForms.panelMessageKeys")}
          onBlur={commit}
        />
        {invalid && <FieldHint tone="danger">{t("flowForms.panelMessageKeysInvalid")}</FieldHint>}
        <FieldHint>{t("flowForms.panelMessageKeysHint")}</FieldHint>
      </div>
    </PropertyCard>
  );
}

/**
 * 分派参数卡（kortex:dispatch —— 元素文本 = 分派 DSL JSON 原文）。
 * 画布只校 JSON 形态（解析失败即拦提交）；DSL 语义归发布期分派域编译。
 */
export function DispatchCard({ modeler, element }: { modeler: Modeler; element: FlowElementLike }) {
  const { t } = useTranslation();
  const businessObject = element.businessObject;
  const ext = readKortexExtension(businessObject, "kortex:Dispatch");
  const [body, setBody] = useState(extensionBody(ext));
  const [invalid, setInvalid] = useState(false);

  const commit = () => {
    const next = body.trim();
    if (next === "") {
      setInvalid(false);
      if (readKortexExtension(businessObject, "kortex:Dispatch") !== undefined) {
        removeKortexExtension(modeler, element, "kortex:Dispatch");
      }
      return;
    }
    try {
      JSON.parse(next);
    } catch {
      setInvalid(true);
      return;
    }
    setInvalid(false);
    if (next === extensionBody(readKortexExtension(businessObject, "kortex:Dispatch"))) return;
    writeKortexExtension(modeler, element, "kortex:Dispatch", { body: next });
  };

  return (
    <PropertyCard title={t("flowForms.panelDispatch")}>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelDispatchBody")}</span>
        <Textarea
          value={body}
          onChange={setBody}
          rows={5}
          mono
          invalid={invalid}
          ariaLabel={t("flowForms.panelDispatchBody")}
          onBlur={commit}
        />
        {invalid && <FieldHint tone="danger">{t("flowForms.panelDispatchInvalid")}</FieldHint>}
        <FieldHint>{t("flowForms.panelDispatchHint")}</FieldHint>
      </div>
    </PropertyCard>
  );
}
