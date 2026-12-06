// 分派规则详情页（/admin/dispatch/rules/$id——概览页签：基本信息 / 触发条件 / 分派步骤 /
// 入参声明，只读渲染；已发布版本不可修改 = 详情无编辑器，调整走「复制为草稿」（编辑器面随
// 分派域批次）。页头动作 = 发布/停用/恢复启用/复制（随状态机可用性——§7.3）。
import type { dispatchComponents } from "@kortex/api-client";
import {
  Button,
  Dialog,
  Empty,
  KeyCap,
  Panel,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useParams } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useDispatchRule, useDispatchRuleMutations, errText, type DispatchRule } from "./api";
import { CopyRuleDialog } from "./copy-dialog";
import { RuleEditor } from "./editor";
import {
  detailStyles,
  ruleStatusLabel,
  ruleStatusTone,
  ConditionNodeView,
  RuleDetailHeader,
  RuleDetailTabs,
  formatValue,
  type ConditionNode,
} from "./rule-shared";
import { ensureDispatchRulesStrings } from "./strings";

type RuleInputVar = dispatchComponents["schemas"]["RuleInputVar"];

const localStyles = stylex.create({
  stack: { alignItems: "stretch", display: "flex", flexDirection: "column", gap: 12 },
  readonlyNote: { color: "var(--kx-fg-muted)", fontSize: 12, marginBottom: 12 },
  errorRow: { color: "var(--kx-danger)", fontSize: 12.5 },
  dialogActions: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
  },
});

export function DispatchRuleDetailPage() {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const id = useRuleId();
  const ruleQuery = useDispatchRule(id);

  if (ruleQuery.isPending) {
    return (
      <div {...stylex.props(detailStyles.page)}>
        <span {...stylex.props(detailStyles.muted)}>{t("dispatchRules.common.loading")}</span>
      </div>
    );
  }
  if (ruleQuery.isError || ruleQuery.data === undefined) {
    return (
      <div {...stylex.props(detailStyles.page)}>
        <Empty text={t("dispatchRules.common.notFound")} />
        {ruleQuery.isError && (
          <div role="alert" {...stylex.props(localStyles.errorRow)}>
            {errText(ruleQuery.error)}
          </div>
        )}
      </div>
    );
  }
  return <RuleOverview rule={ruleQuery.data} />;
}

/** useParams 宽松读取（路由未挂——C1 接线后语义不变；测试挂载同形） */
function useRuleId(): number | null {
  const params = useParams({ strict: false }) as Record<string, string | undefined>;
  const id = Number(params.id);
  return Number.isFinite(id) && id > 0 ? id : null;
}

function RuleOverview({ rule }: { rule: DispatchRule }) {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const { publish, disable, enable } = useDispatchRuleMutations();
  const [confirmKind, setConfirmKind] = useState<"publish" | "disable" | null>(null);
  const [copyOpen, setCopyOpen] = useState(false);
  const [actionError, setActionError] = useState("");
  // 草稿编辑态（已发布/停用不可修改 40935——编辑器仅草稿态开放；调整已发布版本走「复制为草稿」）
  const [editing, setEditing] = useState(false);

  const isDraft = rule.status === "DRAFT";
  const isPublished = rule.status === "PUBLISHED";
  const isDisabled = rule.status === "DISABLED";

  const doPublish = (): void => {
    setActionError("");
    publish.mutate(rule.id, {
      onSuccess: (next) => {
        toast(t("dispatchRules.detail.publishOk", { version: next.version }), "success");
        setConfirmKind(null);
      },
      onError: (err) => {
        setActionError(errText(err));
        setConfirmKind(null);
      },
    });
  };
  const doDisable = (): void => {
    setActionError("");
    disable.mutate(rule.id, {
      onSuccess: (result) => {
        toast(t("dispatchRules.detail.disableOk", { hint: result.impactHint }), "success");
        setConfirmKind(null);
      },
      onError: (err) => {
        setActionError(errText(err));
        setConfirmKind(null);
      },
    });
  };
  const doEnable = (): void => {
    setActionError("");
    enable.mutate(rule.id, {
      onSuccess: () => {
        toast(t("dispatchRules.detail.enableOk"), "success");
      },
      onError: (err) => {
        setActionError(errText(err));
      },
    });
  };

  return (
    <div {...stylex.props(detailStyles.page)}>
      <RuleDetailHeader
        rule={rule}
        actions={
          <div {...stylex.props(detailStyles.actions)}>
            {!editing && isDraft && (
              <Button variant="primary" onClick={() => setEditing(true)}>
                {t("dispatchRules.common.edit")}
              </Button>
            )}
            {!editing && isDraft && (
              <Button
                variant="secondary"
                disabled={publish.isPending}
                onClick={() => setConfirmKind("publish")}
              >
                {t("dispatchRules.detail.publish")}
              </Button>
            )}
            {!editing && isPublished && (
              <Button
                variant="secondary"
                disabled={disable.isPending}
                onClick={() => setConfirmKind("disable")}
              >
                {t("dispatchRules.detail.disable")}
              </Button>
            )}
            {!editing && isDisabled && (
              <Button variant="secondary" disabled={enable.isPending} onClick={doEnable}>
                {t("dispatchRules.detail.enable")}
              </Button>
            )}
            {!editing && (
              <Button variant="secondary" onClick={() => setCopyOpen(true)}>
                {t("dispatchRules.detail.copy")}
              </Button>
            )}
          </div>
        }
      />
      <RuleDetailTabs active="overview" ruleId={rule.id} />
      {!editing && (isPublished || isDisabled) && (
        <div {...stylex.props(localStyles.readonlyNote)}>
          {t("dispatchRules.detail.draftReadonly")}
        </div>
      )}
      {editing ? (
        <RuleEditor
          rule={rule}
          onCancel={() => {
            setEditing(false);
          }}
          onSaved={() => {
            setEditing(false);
          }}
        />
      ) : (
        <div {...stylex.props(localStyles.stack)}>
          <BasicInfoCard rule={rule} />
          <ConditionCard rule={rule} />
          <StepsCard rule={rule} />
          <InputVarsCard inputVars={rule.inputVars ?? []} />
        </div>
      )}
      {actionError !== "" && (
        <div role="alert" {...stylex.props(localStyles.errorRow)}>
          {actionError}
        </div>
      )}
      {confirmKind === "publish" && (
        <Dialog
          open
          title={t("dispatchRules.detail.publishTitle")}
          width={440}
          onOpenChange={(open) => {
            if (!open) setConfirmKind(null);
          }}
          footer={
            <div {...stylex.props(localStyles.dialogActions)}>
              <Button variant="secondary" onClick={() => setConfirmKind(null)}>
                {t("dispatchRules.common.cancel")}
              </Button>
              <Button variant="primary" disabled={publish.isPending} onClick={doPublish}>
                {t("dispatchRules.common.confirm")}
              </Button>
            </div>
          }
        >
          {t("dispatchRules.detail.publishConfirm", { version: rule.version })}
        </Dialog>
      )}
      {confirmKind === "disable" && (
        <Dialog
          open
          title={t("dispatchRules.detail.disableTitle")}
          width={440}
          onOpenChange={(open) => {
            if (!open) setConfirmKind(null);
          }}
          footer={
            <div {...stylex.props(localStyles.dialogActions)}>
              <Button variant="secondary" onClick={() => setConfirmKind(null)}>
                {t("dispatchRules.common.cancel")}
              </Button>
              <Button variant="danger" disabled={disable.isPending} onClick={doDisable}>
                {t("dispatchRules.common.confirm")}
              </Button>
            </div>
          }
        >
          {t("dispatchRules.detail.disableConfirm")}
        </Dialog>
      )}
      {copyOpen && <CopyRuleDialog rule={rule} onClose={() => setCopyOpen(false)} />}
    </div>
  );
}

function BasicInfoCard({ rule }: { rule: DispatchRule }) {
  const { t } = useTranslation();
  ensureDispatchRulesStrings();
  const cells: { label: string; value: ReactNode }[] = [
    { label: t("dispatchRules.list.colKey"), value: <KeyCap>{rule.ruleKey}</KeyCap> },
    {
      label: t("dispatchRules.list.colVersion"),
      value: `v${rule.version}（versionNo ${rule.versionNo}）`,
    },
    {
      label: t("dispatchRules.list.colStatus"),
      value: (
        <Tag tone={ruleStatusTone(rule.status)} dot>
          {ruleStatusLabel(rule.status)}
        </Tag>
      ),
    },
    {
      label: t("dispatchRules.detail.geoListKeys"),
      value: (rule.geoListKeys ?? []).length > 0 ? rule.geoListKeys!.join(" · ") : "—",
    },
    { label: t("dispatchRules.detail.effectiveFrom"), value: fmtDateTime(rule.effectiveFrom) },
    { label: t("dispatchRules.detail.effectiveTo"), value: fmtDateTime(rule.effectiveTo) },
    { label: t("dispatchRules.detail.createBy"), value: rule.createBy ?? "—" },
    { label: t("dispatchRules.detail.createTime"), value: fmtDateTime(rule.createTime) },
    { label: t("dispatchRules.detail.updateBy"), value: rule.updateBy ?? "—" },
    { label: t("dispatchRules.detail.updateTime"), value: fmtDateTime(rule.updateTime) },
  ];
  return (
    <Panel title={t("dispatchRules.detail.basicTitle")}>
      <div {...stylex.props(detailStyles.kvGrid)}>
        {cells.map((cell) => (
          <div key={cell.label} {...stylex.props(detailStyles.kvItem)}>
            <span {...stylex.props(detailStyles.kvLabel)}>{cell.label}</span>
            <span {...stylex.props(detailStyles.kvValue)}>{cell.value}</span>
          </div>
        ))}
      </div>
    </Panel>
  );
}

function fmtDateTime(value: string | null | undefined): string {
  if (value === null || value === undefined || value === "") return "—";
  return value.slice(0, 16).replace("T", " ");
}

function ConditionCard({ rule }: { rule: DispatchRule }) {
  const { t } = useTranslation();
  ensureDispatchRulesStrings();
  const script = rule.conditionScript;
  const condition = rule.condition as unknown as ConditionNode | null;
  return (
    <Panel title={t("dispatchRules.detail.conditionTitle")}>
      {script !== null && script !== undefined && script !== "" ? (
        <div>
          <div {...stylex.props(detailStyles.kvLabel)}>
            {t("dispatchRules.detail.conditionScriptLabel")}
          </div>
          <pre {...stylex.props(detailStyles.scriptBlock)}>{script}</pre>
        </div>
      ) : condition !== null && condition !== undefined ? (
        <ConditionNodeView node={condition} />
      ) : (
        <span {...stylex.props(detailStyles.muted)}>{t("dispatchRules.detail.conditionNone")}</span>
      )}
    </Panel>
  );
}

function StepsCard({ rule }: { rule: DispatchRule }) {
  const { t } = useTranslation();
  ensureDispatchRulesStrings();
  return (
    <Panel title={t("dispatchRules.detail.stepsTitle")}>
      <div {...stylex.props(localStyles.stack)}>
        {rule.steps.map((step, index) => {
          const opLabel =
            step.op === "REPLACE"
              ? t("dispatchRules.detail.opREPLACE")
              : step.op === "UNION"
                ? t("dispatchRules.detail.opUNION")
                : t("dispatchRules.detail.opINTERSECT");
          return (
            <div key={index} {...stylex.props(detailStyles.stepCard)}>
              <div {...stylex.props(detailStyles.stepHead)}>
                <span>{t("dispatchRules.detail.stepNo", { step: index + 1 })}</span>
                <KeyCap>{step.dispatcher}</KeyCap>
                <Tag tone="primary">{opLabel}</Tag>
                {step.runIf !== undefined && step.runIf !== "ALWAYS" ? (
                  <Tag tone="warning">{t("dispatchRules.detail.runIfONLY_IF_EMPTY")}</Tag>
                ) : (
                  <span {...stylex.props(detailStyles.muted)}>
                    {t("dispatchRules.detail.runIfALWAYS")}
                  </span>
                )}
              </div>
              <ConfigValues config={step.config} />
            </div>
          );
        })}
      </div>
    </Panel>
  );
}

/** 步骤静态配置结构化展示（逐键 label: value——不裸 dump JSON） */
function ConfigValues({ config }: { config: Record<string, unknown> }) {
  const entries = Object.entries(config);
  if (entries.length === 0) return null;
  return (
    <div {...stylex.props(detailStyles.kvGrid)}>
      {entries.map(([key, value]) => (
        <div key={key} {...stylex.props(detailStyles.kvItem)}>
          <span {...stylex.props(detailStyles.kvLabel, detailStyles.mono)}>{key}</span>
          <span {...stylex.props(detailStyles.kvValue, detailStyles.mono)}>
            {formatValue(value)}
          </span>
        </div>
      ))}
    </div>
  );
}

function InputVarsCard({ inputVars }: { inputVars: RuleInputVar[] }) {
  const { t } = useTranslation();
  ensureDispatchRulesStrings();
  if (inputVars.length === 0) {
    return (
      <Panel title={t("dispatchRules.detail.inputVarsTitle")}>
        <Empty text={t("dispatchRules.detail.inputVarsEmpty")} />
      </Panel>
    );
  }
  return (
    <Panel title={t("dispatchRules.detail.inputVarsTitle")}>
      <Table>
        <THead>
          <Tr>
            <Th>{t("dispatchRules.detail.colVarKey")}</Th>
            <Th>{t("dispatchRules.detail.colVarName")}</Th>
            <Th>{t("dispatchRules.detail.colDataType")}</Th>
            <Th>{t("dispatchRules.detail.colRequired")}</Th>
            <Th>{t("dispatchRules.detail.colDefault")}</Th>
          </Tr>
        </THead>
        <TBody>
          {inputVars.map((decl) => (
            <Tr key={decl.varKey}>
              <Td mono>{decl.varKey}</Td>
              <Td>{decl.name}</Td>
              <Td>
                <Tag tone="violet">{decl.dataType}</Tag>
              </Td>
              <Td>
                {decl.required
                  ? t("dispatchRules.detail.requiredYes")
                  : t("dispatchRules.detail.requiredNo")}
              </Td>
              <Td mono>{decl.defaultValue ?? "—"}</Td>
            </Tr>
          ))}
        </TBody>
      </Table>
    </Panel>
  );
}
