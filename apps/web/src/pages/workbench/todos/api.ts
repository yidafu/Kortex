// 流程域任务面消费单点（我的待办 + 任务处理——/flow/tasks 族；W2 批）。
// 边界注记同 runtime-client.ts：@kortex/api-client 公共面 exports 仅 design paths（默认泛型钉
// design 契约），flow 任务端点恰在其内——直接用 createKortexClient 泛型通道 + 显式类型收口；
// X-Actor-Id：任务面契约必携身份头（流程域身份守卫载体，runtime.yaml 同名参数镜像）。
import { createKortexClient } from "@kortex/api-client";
import type { components } from "@kortex/api-client";
import { currentActorId } from "../../../lib/actor";

export type TaskPage = components["schemas"]["TaskPage"];
export type TaskSummary = components["schemas"]["TaskSummary"];
export type TaskState = components["schemas"]["TaskState"];
export type CompleteResult = components["schemas"]["CompleteResult"];
export type FlowTaskTransferRequest = components["schemas"]["FlowTaskTransferRequest"];
export type FlowTaskCompleteRequest = components["schemas"]["FlowTaskCompleteRequest"];
export type FlowTaskAddSignRequest = components["schemas"]["FlowTaskAddSignRequest"];

const client = createKortexClient("/api");

function of<T>(value: unknown): T {
  return value as T;
}

export interface TaskListQuery {
  keyword?: string;
  page?: number;
  size?: number;
}

/** 待办 / 已办清单（tab 已办恒本人办理维度——一期 tab 仅 ALL 语义，保留位不下发） */
export async function listFlowTasks(
  kind: "todo" | "done",
  query: TaskListQuery,
): Promise<TaskPage> {
  const path = kind === "todo" ? "/flow/tasks/todo" : "/flow/tasks/done";
  const { data } = await client.GET(path, {
    params: {
      query: {
        ...(query.keyword ? { keyword: query.keyword } : {}),
        ...(query.page !== undefined ? { page: query.page } : {}),
        ...(query.size !== undefined ? { size: query.size } : {}),
      },
      header: { "X-Actor-Id": currentActorId() },
    },
  });
  return of<TaskPage>(data ?? { items: [], page: 1, size: 0, total: 0, totalPages: 0 });
}

/** 认领（CREATED 待签收 → CLAIMED；409 已被他签收） */
export async function claimFlowTask(taskId: string): Promise<TaskState> {
  const { data } = await client.POST("/flow/tasks/{taskId}/claim", {
    params: { path: { taskId }, header: { "X-Actor-Id": currentActorId() } },
  });
  return of<TaskState>(data);
}

/** 办理提交（APPROVE / REJECT——驳回 comment 必填 42201；幂等键自动注入） */
export async function completeFlowTask(
  taskId: string,
  body: FlowTaskCompleteRequest,
): Promise<CompleteResult> {
  const { data } = await client.POST("/flow/tasks/{taskId}/complete", {
    body,
    params: { path: { taskId }, header: { "X-Actor-Id": currentActorId() } },
  });
  return of<CompleteResult>(data);
}

/** 转派（新处理人有效守卫——人员主数据校验失败 / 无权 40950） */
export async function transferFlowTask(
  taskId: string,
  body: FlowTaskTransferRequest,
): Promise<TaskState> {
  const { data } = await client.POST("/flow/tasks/{taskId}/transfer", {
    body,
    params: { path: { taskId }, header: { "X-Actor-Id": currentActorId() } },
  });
  return of<TaskState>(data);
}

/** 加签（FRONT/BACK × SERIAL/PARALLEL/ORSIGN——后加签聚合 = 主任务暂不完成） */
export async function addSignFlowTask(
  taskId: string,
  body: FlowTaskAddSignRequest,
): Promise<TaskState> {
  const { data } = await client.POST("/flow/tasks/{taskId}/add-sign", {
    body,
    params: { path: { taskId }, header: { "X-Actor-Id": currentActorId() } },
  });
  return of<TaskState>(data);
}
