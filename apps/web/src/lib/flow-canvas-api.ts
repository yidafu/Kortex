// 流程画布后端适配器（@kortex/flow-canvas 的传输层落点）：
// 组件只认端口（保存草稿 / 发布 / 条件校验），端点路径、幂等头与契约错误类型全部收在这一层。
// 错误约定：api-client 的 ApiError 自带数字 code（40980 草稿 CAS 失配等），画布按 code 分支，
// 因此这里不吞不改——直接让 ApiError 上抛。
import { createKortexClient } from "@kortex/api-client";
import type { FlowCanvasApi } from "@kortex/flow-canvas";
import { validateProcessDefinition } from "@/pages/design/processes/api";

const client = createKortexClient("/api");

export const flowCanvasApi: FlowCanvasApi = {
  async saveDraft({ defKey, bpmnXml, draftVersionNo }) {
    const { data } = await client.PUT("/process-definitions/{defKey}/draft", {
      params: { path: { defKey } },
      body: { bpmnXml, draftVersionNo },
    });
    return { draftVersionNo: data?.draftVersionNo ?? null };
  },

  async publish({ defKey, bpmnXml, idempotencyKey }) {
    const { data } = await client.POST("/process-definitions/{defKey}/publish", {
      params: { path: { defKey }, header: { "Idempotency-Key": idempotencyKey } },
      body: { bpmnXml },
    });
    return data === undefined
      ? { published: false, version: null, issues: [] }
      : { published: data.published, version: data.version ?? null, issues: data.issues };
  },

  async validate({ defKey, bpmnXml }) {
    const report = await validateProcessDefinition(defKey, bpmnXml);
    return { issues: report.issues };
  },
};
