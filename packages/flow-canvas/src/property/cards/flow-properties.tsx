// 画布属性轨·连线侧（bpmn:SequenceFlow 条件卡 + bpmn:ExclusiveGateway 出线概览卡）。
// 与节点属性卡分文件落位：property-panel.tsx 承分派与既有节点卡，扩展卡按族分文件
//（同级 basic / advanced / service-task / process）保持单文件行数预算；本文件只提供两张连线侧卡。
//
// 口径三条：
// 1. 条件与默认流是**标准 BPMN 面**（sequenceFlow@conditionExpression /
//    exclusiveGateway@default），写通道 = @kortex/bpmn flow-conditions（updateProperties
//    命令栈）——不是 kortex 扩展族，故不走 writeKortexExtension；
// 2. **表达式单栈**（D2 裁定：条件求值只在服务端 QuickJS）：浏览器不实现第二套 UEL 语法、不求值真假，本地只卡
//    `${...}` 包裹形态；完整语法在服务端 V4——defKey 与 validate 端口在场时条件提交后过一次服务端 dry-run，
//    只取本连线的 V4 issue 内联显示（发布档始终是权威终闸）；
// 3. 默认流**写面唯一**在本卡（切「默认分支」= 设 default + 摘条件）：同一属性两处写面必分叉，
//    故排他网关卡只给只读出线概览 + 定位。
import {
  applyFlowBranchKind,
  declarationIndexOf,
  exportXml,
  flowSource,
  isDefaultFlow,
  isExclusiveGateway,
  outgoingFlows,
  readDefaultFlowId,
  readFlowCondition,
  readFlowName,
  resolveFlowTarget,
  writeFlowCondition,
  writeFlowName,
  type FlowBranchKind,
  type FlowElementLike,
  type Modeler,
} from "@kortex/bpmn";
import { Button, FieldHint, Input, Segmented, Tag, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import type { FlowCanvasApi } from "../../contract/api";

/** 事件总线最小面（命令栈修订订阅） */
interface EventBusPort {
  on(event: string, callback: () => void): void;
  off(event: string, callback: () => void): void;
}

interface SelectionPort {
  select(element: FlowElementLike): void;
}

interface CanvasPort {
  scrollToElement(element: FlowElementLike): void;
}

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
  row: {
    alignItems: "center",
    display: "flex",
    gap: 6,
  },
  rowMain: {
    flex: 1,
    minWidth: 0,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  rowTitle: { fontSize: 12 },
  rowCond: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 11 },
});

/** 条件包裹形态（本地唯一校验位——`${` 起且有闭合 `}`；语义/完整语法归服务端 V4） */
function conditionShapeValid(raw: string): boolean {
  const value = raw.trim();
  return value.startsWith("${") && value.includes("}");
}

/**
 * 命令栈修订订阅：属性写经命令栈落模型，但父组件（画布）只把 dirty 位置真——布尔不变即
 * 不重渲染，卡内派生视图（分支形态 / 出线标记）会停在旧值。卡自订阅 commandStack.changed
 * 强制重渲染（事件源驱动 setState，非 effect 同步兜底）。
 */
function useCommandStackRevision(modeler: Modeler): number {
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    const eventBus = modeler.get<EventBusPort>("eventBus", true);
    const bump = () => setRevision((prev) => prev + 1);
    eventBus.on("commandStack.changed", bump);
    return () => {
      eventBus.off("commandStack.changed", bump);
    };
  }, [modeler]);
  return revision;
}

/** 服务端 V4 dry-run 结论（按连线归属——换选中图元不得串结论） */
interface ServerIssue {
  flowId: string;
  text: string;
}

/**
 * 连线卡外壳：两件事都关乎「换选中 / 命令落地」的生命周期——
 * 1. 命令栈每动一次即以新 key 重挂内层：本地草稿（名称 / 条件）随画布侧外部变更（撤销、
 *    别处设默认流）重取模型值，不把陈旧正文留在输入框；重挂只发生在命令落地时（= blur 提交
 *    之后），打字过程无命令、不打断输入；
 * 2. 服务端 dry-run 结论挂外壳（内层重挂会丢 state，结论必须活过一次重挂）。
 */
export function SequenceFlowCard({
  modeler,
  element,
  defKey,
  api,
}: {
  modeler: Modeler;
  element: FlowElementLike;
  /** 定义键在场 = 条件提交后过一次服务端 V4 dry-run；缺省只留本地形态校验 */
  defKey?: string;
  /** 条件校验端口（缺省只留本地形态校验） */
  api?: FlowCanvasApi;
}) {
  const revision = useCommandStackRevision(modeler);
  const [serverIssue, setServerIssue] = useState<ServerIssue | null>(null);
  // dry-run 响应序号（连续提交只认最后一次——慢响应不得回写陈旧结论）
  const checkSeq = useRef(0);

  /**
   * 服务端 V4 dry-run：过 validate 端口只取本连线的 V4 issue（V4_LANGUAGE / V4_CONDITION_SYNTAX，
   * fieldKey = 连线 id）。端口缺省 / 未送达 / 草稿整体解析失败（423/42304）静默降级——画布是编辑权威，
   * 编辑不被远端可用性打断；发布档仍逐条拦（语法权威在服务端单栈求值面，浏览器不另立一套）。
   */
  const checkSyntax = async (flowId: string, body: string) => {
    const seq = ++checkSeq.current;
    const validate = api?.validate;
    if (defKey === undefined || body === "" || validate === undefined) {
      setServerIssue(null);
      return;
    }
    try {
      const report = await validate({ defKey, bpmnXml: await exportXml(modeler) });
      if (seq !== checkSeq.current) return;
      const issue = report.issues.find(
        (item) => item.checkId.startsWith("V4") && item.fieldKey === flowId,
      );
      setServerIssue(
        issue === undefined ? null : { flowId, text: `${issue.checkId}：${issue.message}` },
      );
    } catch {
      if (seq === checkSeq.current) setServerIssue(null);
    }
  };

  const flow = resolveFlowTarget(element);
  return (
    <SequenceFlowCardBody
      key={`${flow.id}:${revision}`}
      modeler={modeler}
      element={flow}
      serverIssue={serverIssue?.flowId === flow.id ? serverIssue.text : null}
      onConditionCommitted={(flowId, body) => {
        void checkSyntax(flowId, body);
      }}
    />
  );
}

/**
 * 连线卡内层：名称 + 分支形态（条件/默认）+ 条件正文。
 * 文本类一律本地草稿 + blur 提交（逐键写会污染撤销栈，同节点卡口径）；分支形态与源节点类型
 * 是派生态，每次渲染从 businessObject 重取。
 */
function SequenceFlowCardBody({
  modeler,
  element,
  serverIssue,
  onConditionCommitted,
}: {
  modeler: Modeler;
  element: FlowElementLike;
  serverIssue: string | null;
  onConditionCommitted: (flowId: string, body: string) => void;
}) {
  const { t } = useTranslation();
  // 点连线名选中的是外部 label（businessObject 共享但写属性只标脏 label）→ 归一到连线本体
  const flow = resolveFlowTarget(element);
  const source = flowSource(flow);
  const exclusiveSource = source !== undefined && isExclusiveGateway(source);
  const parallelSource = source?.businessObject.$type === "bpmn:ParallelGateway";
  const isDefault =
    source !== undefined && isDefaultFlow(source.businessObject, flow.businessObject);

  const [name, setName] = useState(readFlowName(flow.businessObject));
  const [condition, setCondition] = useState(readFlowCondition(flow.businessObject));
  const [shapeInvalid, setShapeInvalid] = useState(false);

  const commitName = () => {
    const next = name.trim();
    if (next === readFlowName(flow.businessObject)) return;
    writeFlowName(modeler, flow, next);
  };

  const commitCondition = () => {
    const body = condition.trim();
    if (body !== "" && !conditionShapeValid(body)) {
      setShapeInvalid(true);
      return;
    }
    setShapeInvalid(false);
    if (body === readFlowCondition(flow.businessObject)) return;
    writeFlowCondition(modeler, flow, body);
    onConditionCommitted(flow.id, body);
  };

  const switchKind = (next: FlowBranchKind) => {
    if (next === (isDefault ? "default" : "condition")) return;
    // 写通道自带互斥收尾（设默认 = 设 default + 摘条件；回条件分支 = 摘 default）；
    // 命令落地 → 外壳 key 变 → 内层重挂，草稿自动跟随模型，本地不补写（no-op 时不清用户输入）
    applyFlowBranchKind(modeler, flow, next);
  };

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelFlowCondition")}</span>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelFlowName")}</span>
        <Input
          value={name}
          onChange={setName}
          size="sm"
          ariaLabel={t("flowForms.panelFlowName")}
          onBlur={commitName}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelFlowBranch")}</span>
        <Segmented<FlowBranchKind>
          size="sm"
          value={isDefault ? "default" : "condition"}
          onChange={switchKind}
          options={[
            { value: "condition", label: t("flowForms.panelFlowBranchCondition") },
            {
              value: "default",
              label: t("flowForms.panelFlowBranchDefault"),
              disabled: !exclusiveSource,
            },
          ]}
          ariaLabel={t("flowForms.panelFlowBranch")}
        />
        {source === undefined && <FieldHint>{t("flowForms.panelFlowNoSource")}</FieldHint>}
        {source !== undefined && !exclusiveSource && !parallelSource && (
          <FieldHint>{t("flowForms.panelFlowNonGatewayHint")}</FieldHint>
        )}
        {parallelSource && <FieldHint>{t("flowForms.panelFlowParallelHint")}</FieldHint>}
        {exclusiveSource &&
          (isDefault ? (
            <FieldHint>{t("flowForms.panelFlowDefaultHint")}</FieldHint>
          ) : (
            <FieldHint>{t("flowForms.panelGatewayHint")}</FieldHint>
          ))}
        {!exclusiveSource && <FieldHint>{t("flowForms.panelFlowBranchDefaultDisabled")}</FieldHint>}
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <Textarea
          value={condition}
          onChange={setCondition}
          mono
          rows={3}
          invalid={shapeInvalid}
          disabled={isDefault}
          ariaLabel={t("flowForms.panelFlowCondition")}
          onBlur={commitCondition}
        />
        {shapeInvalid && (
          <FieldHint tone="danger">{t("flowForms.panelFlowConditionInvalid")}</FieldHint>
        )}
        {serverIssue !== null && <FieldHint tone="danger">{serverIssue}</FieldHint>}
        <FieldHint>{t("flowForms.panelFlowConditionHint")}</FieldHint>
        <FieldHint>{t("flowForms.panelFlowConditionSample")}</FieldHint>
      </div>
    </div>
  );
}

/**
 * 排他网关卡（只读概览）：出线按**声明序**列出（= 引擎求值序，画布上看不见），标出默认流与
 * 缺条件的非默认出边——发布档 V1_GATEWAY_CONDITION_MISSING 的画布前置可见位。
 * 不提供「设为默认」：默认流写面唯一在连线卡（见文件头口径 3）。
 */
export function GatewayOutgoingCard({
  modeler,
  element,
}: {
  modeler: Modeler;
  element: FlowElementLike;
}) {
  const { t } = useTranslation();
  // 只读卡：无本地草稿，订阅命令栈重渲染即足以让出线列表 / 缺条件标记跟着画布走
  useCommandStackRevision(modeler);
  const gateway = resolveFlowTarget(element);
  const defaultId = readDefaultFlowId(gateway.businessObject);
  // 排序键 = flowElements 声明序（= 引擎取首个为真的序，画布上看不见）；行号 = 本网关内第几条求值
  const flows = [...outgoingFlows(gateway)].sort(
    (left, right) => declarationIndexOf(left) - declarationIndexOf(right),
  );

  const locate = (flow: FlowElementLike) => {
    modeler.get<SelectionPort>("selection", true).select(flow);
    modeler.get<CanvasPort>("canvas", true).scrollToElement(flow);
  };

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelGatewayOutgoing")}</span>
      {flows.length === 0 && <FieldHint>{t("flowForms.panelGatewayOutgoingEmpty")}</FieldHint>}
      {flows.map((flow, index) => {
        const condition = readFlowCondition(flow.businessObject);
        const label = readFlowName(flow.businessObject);
        const isDefaultRow = flow.businessObject.id === defaultId;
        return (
          <div key={flow.id} {...stylex.props(styles.row)}>
            <span {...stylex.props(styles.rowMain)}>
              <span {...stylex.props(styles.rowTitle)}>{label === "" ? flow.id : label}</span>
              {/* 条件正文（缺条件的标记走右侧 Tag，正文位不重复标） */}
              {condition !== "" && <span {...stylex.props(styles.rowCond)}> {condition}</span>}
            </span>
            {isDefaultRow && <Tag tone="success">{t("flowForms.panelGatewayDefaultFlow")}</Tag>}
            {!isDefaultRow && condition === "" && (
              <Tag tone="danger">{t("flowForms.panelGatewayMissingCondition")}</Tag>
            )}
            <span {...stylex.props(styles.label)}>
              {t("flowForms.panelGatewayOrder", { order: index + 1 })}
            </span>
            <Button size="sm" variant="ghost" onClick={() => locate(flow)}>
              {t("flowForms.panelGatewayLocate")}
            </Button>
          </div>
        );
      })}
      <FieldHint>{t("flowForms.panelGatewayHint")}</FieldHint>
    </div>
  );
}
