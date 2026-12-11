// 画布属性面板（选中图元驱动）。基本属性卡（名称 / 文档 / 只读 ID）对所有图元常挂；
// 节点侧 = kortex: 扩展卡：表单绑定 / 办理人 / 会签 / 超时动作 / 消息规则 / 操作开关 / 分派参数
// （后四族见 flow-canvas-advanced-properties.tsx，服务任务见 flow-canvas-service-task-properties.tsx，
// 无选中 = process 根元素 → 流程配置卡见 flow-canvas-process-properties.tsx）；
// 连线侧 = 条件卡 + 排他网关出线卡（见 flow-canvas-flow-properties.tsx，本文件只留分派）。
// 扩展写通道统一走 writeKortexExtension（modeling.updateProperties——extension-write 注：
// 不直改 businessObject）；文本输入本地草稿 + blur 提交（避免逐键命令污染撤销栈），
// 开关 / 分段即改即写（提交态显式传参——state 异步不依赖）。空值语义 = 整卡摘除扩展、
// 引擎缺省接管（办理人四键空 = 未指定；操作缺省 = 双开 + JUMP + 空白名单可驳至任意
// 已经过节点）。
import {
  readKortexExtension,
  removeKortexExtension,
  resolveFlowTarget,
  writeKortexExtension,
  type FlowElementLike,
  type Modeler,
} from "@kortex/bpmn";
import { Input, Segmented, Switch } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import type { FlowCanvasApi } from "./api";
import { GatewayOutgoingCard, SequenceFlowCard } from "./flow-canvas-flow-properties";
import { BasicPropertiesCard } from "./flow-canvas-basic-properties";
import {
  ApprovalCard,
  DispatchCard,
  MessageRuleKeysCard,
  TimeoutActionCard,
} from "./flow-canvas-advanced-properties";
import { ServiceTaskCard } from "./flow-canvas-service-task-properties";
import { FlowConfigCard } from "./flow-canvas-process-properties";
import { attrOf, compact } from "./flow-canvas-panel-utils";

/**
 * 选中图元最小面（diagram-js shape / connection / 外部 label 共用）：businessObject 同时承
 * kortex 扩展族与标准 BPMN 条件族，两套助手共读同一实例。
 */
export type SelectedShape = FlowElementLike;

const styles = stylex.create({
  card: {
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 0",
  },
  cardTitle: { fontSize: 12, fontWeight: 600 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 11, lineHeight: 1.5 },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
  switchRow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    justifyContent: "space-between",
  },
});

type ExtensionCarrier = Parameters<typeof readKortexExtension>[0];

/** 画布服务最小面（import 完成前 getRootElement 可能是 implicit root——无 businessObject） */
interface CanvasPort {
  getRootElement(): SelectedShape | null | undefined;
}

/** 事件总线最小面（导入完成修订——process 级卡片随根元素整体替换重挂） */
interface EventBusPort {
  on(event: string, callback: () => void): void;
  off(event: string, callback: () => void): void;
}

/**
 * 选中图元驱动分派：基本属性卡（名称 / 文档 / 只读 ID）对所有图元常挂；节点侧再按族挂
 * kortex: 扩展卡；无选中 = process 根元素 → 基本属性 + 流程配置卡（撤回 / 转办可见性）。
 */
export function FlowPropertiesPanel({
  modeler,
  element,
  defKey,
  api,
}: {
  modeler: Modeler;
  element: SelectedShape | null;
  /** 定义键（连线卡服务端 V4 dry-run 用；缺省只留本地形态校验） */
  defKey?: string;
  /** 条件校验端口（缺省只留本地形态校验） */
  api?: FlowCanvasApi;
}) {
  const { t } = useTranslation();
  // import 前 canvas 无根元素，import 后根元素对象整体替换——订阅 import.done 驱动重取
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    const eventBus = modeler.get<EventBusPort>("eventBus", true);
    const bump = () => setRevision((prev) => prev + 1);
    eventBus.on("import.done", bump);
    return () => {
      eventBus.off("import.done", bump);
    };
  }, [modeler]);

  if (element === null) {
    const root = modeler.get<CanvasPort>("canvas", true).getRootElement();
    if (root?.businessObject === undefined) {
      return <span {...stylex.props(styles.hint)}>{t("flowForms.s4CanvasLoading")}</span>;
    }
    return (
      <div key={`process:${root.businessObject.id ?? "root"}:${revision}`}>
        <BasicPropertiesCard modeler={modeler} element={root} />
        <FlowConfigCard modeler={modeler} element={root} />
      </div>
    );
  }

  // 点连线名选中的是外部标签图元（与连线共享 businessObject，但写属性只标脏标签）→ 先归一
  const target = resolveFlowTarget(element);
  const boType = target.businessObject.$type;
  const isStart = boType === "bpmn:StartEvent";
  const isUserTask = boType === "bpmn:UserTask";
  const isFlow = boType === "bpmn:SequenceFlow";
  const isGateway = boType === "bpmn:ExclusiveGateway";
  const isServiceTask = boType === "bpmn:ServiceTask";
  return (
    <div>
      <BasicPropertiesCard
        key={`${target.id}:basic`}
        modeler={modeler}
        element={target}
        nameEditable={!isFlow}
      />
      {isFlow && (
        <SequenceFlowCard
          key={`${target.id}:cond`}
          modeler={modeler}
          element={target}
          defKey={defKey}
          api={api}
        />
      )}
      {isGateway && (
        <GatewayOutgoingCard key={`${target.id}:gw`} modeler={modeler} element={target} />
      )}
      {isStart && <FormBindingCard key={`${target.id}:fb`} modeler={modeler} element={target} />}
      {isUserTask && (
        <>
          <FormBindingCard key={`${target.id}:fb`} modeler={modeler} element={target} />
          <AssigneeCard key={`${target.id}:as`} modeler={modeler} element={target} />
          <ApprovalCard key={`${target.id}:ap`} modeler={modeler} element={target} />
          <TimeoutActionCard key={`${target.id}:to`} modeler={modeler} element={target} />
          <MessageRuleKeysCard key={`${target.id}:msg`} modeler={modeler} element={target} />
          <OperationsCard key={`${target.id}:op`} modeler={modeler} element={target} />
          <DispatchCard key={`${target.id}:dp`} modeler={modeler} element={target} />
        </>
      )}
      {isServiceTask && (
        <ServiceTaskCard key={`${target.id}:svc`} modeler={modeler} element={target} />
      )}
    </div>
  );
}

/** 表单绑定卡（kortex:formBinding——Start/UserTask；V2：发起节点必须绑发起表单） */
function FormBindingCard({ modeler, element }: { modeler: Modeler; element: SelectedShape }) {
  const { t } = useTranslation();
  const ext = readKortexExtension(element.businessObject as ExtensionCarrier, "kortex:FormBinding");
  const [formKey, setFormKey] = useState(attrOf(ext, "formKey"));
  const [policy, setPolicy] = useState<"FOLLOW_LATEST" | "FIXED">(
    attrOf(ext, "versionPolicy") === "FIXED" ? "FIXED" : "FOLLOW_LATEST",
  );
  const [fixedVersion, setFixedVersion] = useState(attrOf(ext, "fixedVersion"));
  const [blocks, setBlocks] = useState(attrOf(ext, "blocks"));
  const [editableBlocks, setEditableBlocks] = useState(attrOf(ext, "editableBlocks"));

  const commit = (next: {
    formKey: string;
    policy: "FOLLOW_LATEST" | "FIXED";
    fixedVersion: string;
    blocks: string;
    editableBlocks: string;
  }) => {
    if (
      next.formKey.trim() === "" &&
      next.blocks.trim() === "" &&
      next.editableBlocks.trim() === ""
    ) {
      removeKortexExtension(modeler, element, "kortex:FormBinding");
      return;
    }
    writeKortexExtension(
      modeler,
      element,
      "kortex:FormBinding",
      compact({
        formKey: next.formKey.trim(),
        versionPolicy: next.policy,
        fixedVersion:
          next.policy === "FIXED" && next.fixedVersion.trim() !== ""
            ? Number(next.fixedVersion.trim())
            : "",
        blocks: next.blocks.trim(),
        editableBlocks: next.editableBlocks.trim(),
      }),
    );
  };

  const snapshot = (overrides?: Partial<Parameters<typeof commit>[0]>) => ({
    formKey,
    policy,
    fixedVersion,
    blocks,
    editableBlocks,
    ...overrides,
  });

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelFormBinding")}</span>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelFormKey")}</span>
        <Input
          value={formKey}
          onChange={setFormKey}
          mono
          ariaLabel={t("flowForms.panelFormKey")}
          onBlur={() => commit(snapshot())}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelVersionPolicy")}</span>
        <Segmented<"FOLLOW_LATEST" | "FIXED">
          value={policy}
          onChange={(next) => {
            setPolicy(next);
            commit(snapshot({ policy: next }));
          }}
          options={[
            { value: "FOLLOW_LATEST", label: t("flowForms.panelPolicyFollow") },
            { value: "FIXED", label: t("flowForms.panelPolicyFixed") },
          ]}
          ariaLabel={t("flowForms.panelVersionPolicy")}
        />
      </div>
      {policy === "FIXED" && (
        <div {...stylex.props(styles.fieldCol)}>
          <span {...stylex.props(styles.label)}>{t("flowForms.panelFixedVersion")}</span>
          <Input
            value={fixedVersion}
            onChange={setFixedVersion}
            mono
            ariaLabel={t("flowForms.panelFixedVersion")}
            onBlur={() => commit(snapshot())}
          />
        </div>
      )}
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelBlocks")}</span>
        <Input
          value={blocks}
          onChange={setBlocks}
          mono
          ariaLabel={t("flowForms.panelBlocks")}
          onBlur={() => commit(snapshot())}
        />
        <span {...stylex.props(styles.hint)}>{t("flowForms.panelBlocksHint")}</span>
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelEditableBlocks")}</span>
        <Input
          value={editableBlocks}
          onChange={setEditableBlocks}
          mono
          ariaLabel={t("flowForms.panelEditableBlocks")}
          onBlur={() => commit(snapshot())}
        />
      </div>
    </div>
  );
}

/** 办理人卡（kortex:assignee——四键；引擎优先序 ruleKey > fixedUsers > role > expression） */
function AssigneeCard({ modeler, element }: { modeler: Modeler; element: SelectedShape }) {
  const { t } = useTranslation();
  const ext = readKortexExtension(element.businessObject as ExtensionCarrier, "kortex:Assignee");
  const [fixedUsers, setFixedUsers] = useState(attrOf(ext, "fixedUsers"));
  const [ruleKey, setRuleKey] = useState(attrOf(ext, "ruleKey"));
  const [role, setRole] = useState(attrOf(ext, "role"));
  const [expression, setExpression] = useState(attrOf(ext, "expression"));

  const commit = (next: {
    fixedUsers: string;
    ruleKey: string;
    role: string;
    expression: string;
  }) => {
    if (
      next.fixedUsers.trim() === "" &&
      next.ruleKey.trim() === "" &&
      next.role.trim() === "" &&
      next.expression.trim() === ""
    ) {
      removeKortexExtension(modeler, element, "kortex:Assignee");
      return;
    }
    writeKortexExtension(
      modeler,
      element,
      "kortex:Assignee",
      compact({
        fixedUsers: next.fixedUsers.trim(),
        ruleKey: next.ruleKey.trim(),
        role: next.role.trim(),
        expression: next.expression.trim(),
      }),
    );
  };

  const snapshot = (overrides?: Partial<Parameters<typeof commit>[0]>) => ({
    fixedUsers,
    ruleKey,
    role,
    expression,
    ...overrides,
  });

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelAssignee")}</span>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelFixedUsers")}</span>
        <Input
          value={fixedUsers}
          onChange={setFixedUsers}
          mono
          ariaLabel={t("flowForms.panelFixedUsers")}
          onBlur={() => commit(snapshot())}
        />
        <span {...stylex.props(styles.hint)}>{t("flowForms.panelAssigneeHint")}</span>
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelRuleKey")}</span>
        <Input
          value={ruleKey}
          onChange={setRuleKey}
          mono
          ariaLabel={t("flowForms.panelRuleKey")}
          onBlur={() => commit(snapshot())}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelRole")}</span>
        <Input
          value={role}
          onChange={setRole}
          mono
          ariaLabel={t("flowForms.panelRole")}
          onBlur={() => commit(snapshot())}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelExpression")}</span>
        <Input
          value={expression}
          onChange={setExpression}
          mono
          ariaLabel={t("flowForms.panelExpression")}
          onBlur={() => commit(snapshot())}
        />
      </div>
    </div>
  );
}

/** 操作开关卡（kortex:operations——缺省双开 + JUMP + 空白名单；全缺省态 = 摘除扩展） */
function OperationsCard({ modeler, element }: { modeler: Modeler; element: SelectedShape }) {
  const { t } = useTranslation();
  const ext = readKortexExtension(element.businessObject as ExtensionCarrier, "kortex:Operations");
  const [rejectEnabled, setRejectEnabled] = useState(attrOf(ext, "rejectEnabled") !== "false");
  const [transferEnabled, setTransferEnabled] = useState(
    attrOf(ext, "transferEnabled") !== "false",
  );
  const [rejectMode, setRejectMode] = useState<"JUMP" | "TERMINATE">(
    attrOf(ext, "rejectMode") === "TERMINATE" ? "TERMINATE" : "JUMP",
  );
  const [rejectToNodes, setRejectToNodes] = useState(attrOf(ext, "rejectToNodes"));

  const commit = (next: {
    rejectEnabled: boolean;
    transferEnabled: boolean;
    rejectMode: "JUMP" | "TERMINATE";
    rejectToNodes: string;
  }) => {
    if (
      next.rejectEnabled &&
      next.transferEnabled &&
      next.rejectMode === "JUMP" &&
      next.rejectToNodes.trim() === ""
    ) {
      removeKortexExtension(modeler, element, "kortex:Operations");
      return;
    }
    writeKortexExtension(modeler, element, "kortex:Operations", {
      rejectEnabled: next.rejectEnabled,
      transferEnabled: next.transferEnabled,
      rejectMode: next.rejectMode,
      rejectToNodes: next.rejectToNodes.trim(),
    });
  };

  const snapshot = (overrides?: Partial<Parameters<typeof commit>[0]>) => ({
    rejectEnabled,
    transferEnabled,
    rejectMode,
    rejectToNodes,
    ...overrides,
  });

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelOperations")}</span>
      <div {...stylex.props(styles.switchRow)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelRejectEnabled")}</span>
        <Switch
          checked={rejectEnabled}
          ariaLabel={t("flowForms.panelRejectEnabled")}
          onChange={(next) => {
            setRejectEnabled(next);
            commit(snapshot({ rejectEnabled: next }));
          }}
        />
      </div>
      <div {...stylex.props(styles.switchRow)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelTransferEnabled")}</span>
        <Switch
          checked={transferEnabled}
          ariaLabel={t("flowForms.panelTransferEnabled")}
          onChange={(next) => {
            setTransferEnabled(next);
            commit(snapshot({ transferEnabled: next }));
          }}
        />
      </div>
      {rejectEnabled && (
        <>
          <div {...stylex.props(styles.fieldCol)}>
            <span {...stylex.props(styles.label)}>{t("flowForms.panelRejectMode")}</span>
            <Segmented<"JUMP" | "TERMINATE">
              value={rejectMode}
              onChange={(next) => {
                setRejectMode(next);
                commit(snapshot({ rejectMode: next }));
              }}
              options={[
                { value: "JUMP", label: t("flowForms.panelRejectJump") },
                { value: "TERMINATE", label: t("flowForms.panelRejectTerminate") },
              ]}
              ariaLabel={t("flowForms.panelRejectMode")}
            />
          </div>
          <div {...stylex.props(styles.fieldCol)}>
            <span {...stylex.props(styles.label)}>{t("flowForms.panelRejectToNodes")}</span>
            <Input
              value={rejectToNodes}
              onChange={setRejectToNodes}
              mono
              ariaLabel={t("flowForms.panelRejectToNodes")}
              onBlur={() => commit(snapshot())}
            />
            <span {...stylex.props(styles.hint)}>{t("flowForms.panelRejectToNodesHint")}</span>
          </div>
        </>
      )}
    </div>
  );
}
