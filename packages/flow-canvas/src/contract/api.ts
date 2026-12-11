// 流程画布的后端契约端口（组件唯一外部依赖面）：
// 保存草稿 / 发布 / 可选的服务端条件校验。传输层（端点路径、幂等头、契约错误类型）留在宿主，
// 组件只认这里的入参/出参与「抛出的错误可带数字 code」这一条错误约定——画布因此可脱离
// api-client 与查询缓存独立测试与复用。
export interface FlowDraftSaveInput {
  /** 流程定义键 */
  defKey: string;
  /** 画布当前态 XML（bpmn-js 原生产物） */
  bpmnXml: string;
  /** 乐观锁期望值（首存 0；失配由宿主映射为带 code 的错误，画布按 40980 出冲突提示） */
  draftVersionNo: number;
}

export interface FlowDraftSaveResult {
  /** 下一次保存的 CAS 期望值；缺省 null = 宿主未回传（画布保留本会话游标） */
  draftVersionNo: number | null;
}

export interface FlowCanvasIssue {
  checkId: string;
  level: "ERROR" | "WARN" | string;
  /** 流程域复用 = BPMN 节点/连线键（XML 级问题可能缺省） */
  fieldKey?: string | null;
  message: string;
}

export interface FlowPublishInput {
  defKey: string;
  bpmnXml: string;
  /** 幂等键（由画布生成——发布是写操作，重放须返回首结果） */
  idempotencyKey: string;
}

export interface FlowPublishResult {
  published: boolean;
  version: number | null;
  issues: readonly FlowCanvasIssue[];
}

export interface FlowValidateInput {
  defKey: string;
  bpmnXml: string;
}

export interface FlowValidateResult {
  issues: readonly FlowCanvasIssue[];
}

export interface FlowCanvasApi {
  saveDraft(input: FlowDraftSaveInput): Promise<FlowDraftSaveResult>;
  publish(input: FlowPublishInput): Promise<FlowPublishResult>;
  /** 服务端 V4 dry-run（缺省 = 只做本地 `${…}` 形态校验；缺省不阻断编辑） */
  validate?(input: FlowValidateInput): Promise<FlowValidateResult>;
}

/** 契约错误码读取（宿主抛出的错误带数字 code 即按业务码分支——画布不依赖具体错误类型） */
export function flowErrorCode(err: unknown): number | null {
  if (typeof err !== "object" || err === null) return null;
  const code = (err as { code?: unknown }).code;
  return typeof code === "number" ? code : null;
}
