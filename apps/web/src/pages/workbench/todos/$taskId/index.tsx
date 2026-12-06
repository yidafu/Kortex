// 审批任务处理页（路由布局方案 §4.1 / §5.2 模板 B / §6.1——W2 批整文件替换占位件）。
// 契约缺 GET /flow/tasks/{taskId}（单任务读端点）——降级口径：从待办 + 已办两列表查询缓存
// 按 taskId 找行；两列表都不在场（翻页窗口外）渲染 Empty + 返回钮（报告已登记契约缺口）。
// 主区 = 任务信息卡 + 审批意见；rail = 工单上下文（标题/类型/部门/截止）；
// 底部操作条 = 认领(claim) / 同意(complete APPROVE) / 驳回(complete REJECT·意见必填) /
// 转办(transfer) / 加签(add-sign)——动作可用性由任务状态机决定：禁用给 title 原因不隐藏
// （§7.3）；操作成功失效列表查询并返回待办列表。
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import {
  Button,
  DetailGrid,
  Dialog,
  Empty,
  Input,
  KeyCap,
  PageHeader,
  Panel,
  Select,
  Tag,
  Textarea,
  toast,
} from "@kortex/ui";
import { fmtDateTime, fmtDurationSeconds, fmtRemaining } from "../../../../lib/fmt";
import { currentActorId } from "../../../../lib/actor";
import {
  addSignFlowTask,
  claimFlowTask,
  completeFlowTask,
  listFlowTasks,
  transferFlowTask,
} from "../api";
import type { TaskSummary } from "../api";
import { ensureWorkbenchStrings } from "../../strings";

/** 行查找窗口（单任务读端点缺位降级——两列表首页窗口覆盖常规入口路径） */
const LOOKUP_SIZE = 100;

const styles = stylex.create({
  wrap: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  grid: { display: "flex", flexDirection: "column", gap: 6 },
  row: { alignItems: "baseline", display: "flex", gap: 12 },
  label: { color: "var(--kx-fg-muted)", flexShrink: 0, fontSize: 12, width: 96 },
  value: { color: "var(--kx-fg)", fontSize: 12.5, minWidth: 0, overflowWrap: "anywhere" },
  comment: { display: "flex", flexDirection: "column", gap: 4 },
  actionbar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    justifyContent: "flex-end",
    padding: "10px 14px",
  },
  holder: { display: "inline-flex" },
  dialogField: { display: "flex", flexDirection: "column", gap: 4, marginBottom: 10 },
  dialogRow: { display: "flex", gap: 8 },
});

/** 任务终态判定（词表非终态仅 CREATED/CLAIMED——其余取消族 + COMPLETED 均不可操作） */
function isFinalState(state: string): boolean {
  return state !== "CREATED" && state !== "CLAIMED";
}

export function WorkbenchTodoDetailPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { taskId } = useParams({ strict: false }) as { taskId: string };
  const actor = currentActorId();

  // 契约缺单任务读端点——待办 + 已办两查询找行（缓存共享键族 ["flow-tasks", ...]）
  const todo = useQuery({
    queryKey: ["flow-tasks", "todo", "", 1, LOOKUP_SIZE],
    queryFn: () => listFlowTasks("todo", { page: 1, size: LOOKUP_SIZE }),
    retry: false,
  });
  const done = useQuery({
    queryKey: ["flow-tasks", "done", "", 1, LOOKUP_SIZE],
    queryFn: () => listFlowTasks("done", { page: 1, size: LOOKUP_SIZE }),
    retry: false,
  });

  const task: TaskSummary | undefined =
    todo.data?.items.find((row) => row.taskId === taskId) ??
    done.data?.items.find((row) => row.taskId === taskId);

  /* ---------- 会话态（意见 / 弹框） ---------- */
  const [comment, setComment] = useState("");
  const [transferOpen, setTransferOpen] = useState(false);
  const [transferTarget, setTransferTarget] = useState("");
  const [transferReason, setTransferReason] = useState("");
  const [addSignOpen, setAddSignOpen] = useState(false);
  const [addSignUsers, setAddSignUsers] = useState("");
  const [addSignType, setAddSignType] = useState<"FRONT" | "BACK">("BACK");
  const [addSignMode, setAddSignMode] = useState<"SERIAL" | "PARALLEL" | "ORSIGN">("SERIAL");
  const [addSignReason, setAddSignReason] = useState("");

  const settle = (message: string) => {
    toast(message, "success");
    void queryClient.invalidateQueries({ queryKey: ["flow-tasks"] });
    void queryClient.invalidateQueries({ queryKey: ["nav", "todo-count"] });
    void navigate({ to: "/workbench/todos" });
  };

  const act = useMutation({
    mutationFn: async (
      vars:
        | { kind: "claim" }
        | { kind: "approve" }
        | { kind: "reject" }
        | { kind: "transfer"; target: string; reason?: string }
        | { kind: "addSign"; body: Parameters<typeof addSignFlowTask>[1] },
    ): Promise<string> => {
      switch (vars.kind) {
        case "claim":
          await claimFlowTask(taskId);
          return t("workbench.todoDetail.claimOk");
        case "approve":
          await completeFlowTask(taskId, { vote: "APPROVE", comment: comment || undefined });
          return t("workbench.todoDetail.approveOk");
        case "reject":
          await completeFlowTask(taskId, { vote: "REJECT", comment });
          return t("workbench.todoDetail.rejectOk");
        case "transfer":
          await transferFlowTask(taskId, {
            targetAssignee: vars.target,
            ...(vars.reason !== undefined && vars.reason !== "" ? { reason: vars.reason } : {}),
          });
          return t("workbench.todoDetail.transferOk");
        case "addSign":
          await addSignFlowTask(taskId, vars.body);
          return t("workbench.todoDetail.addSignOk");
      }
    },
    onSuccess: (okMessage) => settle(okMessage),
    onError: (err: unknown) => {
      toast(
        t("workbench.todoDetail.actFailed", {
          message: err instanceof Error ? err.message : String(err),
        }),
        "danger",
      );
    },
  });

  /* ---------- 动作可用性（状态机决定——禁用给原因不隐藏） ---------- */
  const claimed = task !== undefined && task.state === "CLAIMED";
  const claimable = task !== undefined && task.state === "CREATED";
  const mine = claimed && task?.assignee === actor;
  const final = task !== undefined && isFinalState(task.state);
  const claimReason = final
    ? t("workbench.todoDetail.hintFinal")
    : claimed
      ? t("workbench.todoDetail.hintClaimed")
      : "";
  const actReason = final
    ? t("workbench.todoDetail.hintFinal")
    : claimable
      ? t("workbench.todoDetail.hintClaimFirst")
      : claimed && !mine
        ? t("workbench.todoDetail.hintNotAssignee")
        : "";
  const rejectBlocked = comment.trim() === "";
  const rejectReason =
    actReason !== "" ? actReason : rejectBlocked ? t("workbench.todoDetail.hintRejectComment") : "";
  const busy = act.isPending;

  if (todo.isPending || done.isPending) {
    return (
      <div {...stylex.props(styles.wrap)}>
        <span {...stylex.props(styles.value)}>…</span>
      </div>
    );
  }

  if (task === undefined) {
    return (
      <div {...stylex.props(styles.wrap)}>
        <PageHeader
          title={t("workbench.todoDetail.title")}
          backLabel={t("workbench.todoDetail.back")}
          onBack={() => void navigate({ to: "/workbench/todos" })}
        />
        <Empty
          text={t("workbench.todoDetail.taskNotFound")}
          action={
            <Button variant="secondary" onClick={() => void navigate({ to: "/workbench/todos" })}>
              {t("workbench.todoDetail.backToList")}
            </Button>
          }
        />
      </div>
    );
  }

  const staySeconds = staySecondsOf(task.createdAt);

  return (
    <div {...stylex.props(styles.wrap)}>
      <PageHeader
        title={task.nodeName ?? task.nodeKey}
        badge={task.businessKey}
        status={{
          label: final
            ? t("workbench.todos.stateCOMPLETED")
            : claimable
              ? t("workbench.todos.stateCREATED")
              : t("workbench.todos.stateCLAIMED"),
          tone: final ? "muted" : claimable ? "warning" : "primary",
          dot: true,
        }}
        backLabel={t("workbench.todoDetail.back")}
        onBack={() => void navigate({ to: "/workbench/todos" })}
      />
      <DetailGrid
        rail={
          <Panel title={t("workbench.todoDetail.sectionOrder")}>
            <div {...stylex.props(styles.grid)}>
              <FieldRow label={t("workbench.todoDetail.fieldTitle")}>
                {task.businessTitle ?? undefined}
              </FieldRow>
              <FieldRow label={t("workbench.todoDetail.fieldType")}>
                {task.businessWoTypeCode ?? undefined}
              </FieldRow>
              <FieldRow label={t("workbench.todoDetail.fieldDept")}>
                {task.businessDeptName ?? undefined}
              </FieldRow>
              <FieldRow label={t("workbench.todoDetail.fieldDeadline")}>
                {task.businessDeadlineAt != null ? (
                  <span>
                    {fmtDateTime(task.businessDeadlineAt)}
                    <span {...stylex.props(styles.label)}>
                      {" "}
                      {fmtRemaining(task.businessDeadlineAt)}
                    </span>
                  </span>
                ) : undefined}
              </FieldRow>
            </div>
          </Panel>
        }
      >
        <Panel title={t("workbench.todoDetail.sectionTask")}>
          <div {...stylex.props(styles.grid)}>
            <FieldRow label={t("workbench.todoDetail.fieldNode")}>
              {`${task.nodeName ?? task.nodeKey}（${task.nodeKey}）`}
            </FieldRow>
            <FieldRow label={t("workbench.todoDetail.fieldArrived")}>
              {fmtDateTime(task.createdAt)}
            </FieldRow>
            <FieldRow label={t("workbench.todoDetail.fieldStay")}>
              {fmtDurationSeconds(staySeconds)}
            </FieldRow>
            <FieldRow label={t("workbench.todoDetail.fieldBusinessKey")}>
              <span style={{ display: "inline-flex", gap: 8, alignItems: "center" }}>
                <KeyCap>{task.businessKey}</KeyCap>
                <Button
                  size="sm"
                  variant="ghost"
                  onClick={() =>
                    void navigate({
                      to: "/workbench/orders/$businessKey",
                      params: { businessKey: task.businessKey },
                    })
                  }
                >
                  {t("workbench.todoDetail.openOrder")}
                </Button>
              </span>
            </FieldRow>
            <FieldRow label={t("workbench.todoDetail.fieldAssignee")}>
              {task.assignee ?? (
                <span {...stylex.props(styles.label)}>{t("workbench.todos.stateCREATED")}</span>
              )}
            </FieldRow>
            <FieldRow label={t("workbench.todoDetail.fieldState")}>
              <Tag tone={final ? "muted" : claimable ? "warning" : "primary"}>
                {final
                  ? t("workbench.todos.stateCOMPLETED")
                  : claimable
                    ? t("workbench.todos.stateCREATED")
                    : t("workbench.todos.stateCLAIMED")}
              </Tag>
            </FieldRow>
          </div>
          {!final ? (
            <div {...stylex.props(styles.comment)}>
              <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.commentLabel")}</span>
              <Textarea
                value={comment}
                onChange={setComment}
                rows={3}
                placeholder={t("workbench.todoDetail.commentPlaceholder")}
                ariaLabel={t("workbench.todoDetail.commentLabel")}
              />
            </div>
          ) : null}
        </Panel>
        {!final ? (
          <div {...stylex.props(styles.actionbar)}>
            <span
              title={claimReason !== "" ? claimReason : undefined}
              {...stylex.props(styles.holder)}
            >
              <Button
                variant="secondary"
                disabled={!claimable || busy}
                onClick={() => act.mutate({ kind: "claim" })}
              >
                {busy ? t("workbench.todoDetail.claiming") : t("workbench.todoDetail.actClaim")}
              </Button>
            </span>
            <span title={actReason !== "" ? actReason : undefined} {...stylex.props(styles.holder)}>
              <Button
                variant="primary"
                disabled={!mine || busy}
                onClick={() => act.mutate({ kind: "approve" })}
              >
                {t("workbench.todoDetail.actApprove")}
              </Button>
            </span>
            <span
              title={rejectReason !== "" ? rejectReason : undefined}
              {...stylex.props(styles.holder)}
            >
              <Button
                variant="danger"
                disabled={!mine || busy || rejectBlocked}
                onClick={() => act.mutate({ kind: "reject" })}
              >
                {t("workbench.todoDetail.actReject")}
              </Button>
            </span>
            <span title={actReason !== "" ? actReason : undefined} {...stylex.props(styles.holder)}>
              <Button
                variant="secondary"
                disabled={!mine || busy}
                onClick={() => setTransferOpen(true)}
              >
                {t("workbench.todoDetail.actTransfer")}
              </Button>
            </span>
            <span title={actReason !== "" ? actReason : undefined} {...stylex.props(styles.holder)}>
              <Button
                variant="secondary"
                disabled={!mine || busy}
                onClick={() => setAddSignOpen(true)}
              >
                {t("workbench.todoDetail.actAddSign")}
              </Button>
            </span>
          </div>
        ) : null}
      </DetailGrid>

      <Dialog
        open={transferOpen}
        onOpenChange={setTransferOpen}
        title={t("workbench.todoDetail.dialogTransferTitle")}
      >
        <div {...stylex.props(styles.dialogField)}>
          <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.transferTarget")}</span>
          <Input
            value={transferTarget}
            onChange={setTransferTarget}
            placeholder={t("workbench.todoDetail.transferTargetPlaceholder")}
            ariaLabel={t("workbench.todoDetail.transferTarget")}
          />
        </div>
        <div {...stylex.props(styles.dialogField)}>
          <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.transferReason")}</span>
          <Input
            value={transferReason}
            onChange={setTransferReason}
            ariaLabel={t("workbench.todoDetail.transferReason")}
          />
        </div>
        <div {...stylex.props(styles.dialogRow)}>
          <Button variant="secondary" onClick={() => setTransferOpen(false)}>
            {t("workbench.todoDetail.dialogCancel")}
          </Button>
          <Button
            variant="primary"
            disabled={transferTarget.trim() === "" || busy}
            onClick={() => {
              act.mutate({
                kind: "transfer",
                target: transferTarget.trim(),
                ...(transferReason.trim() !== "" ? { reason: transferReason.trim() } : {}),
              });
              setTransferOpen(false);
            }}
          >
            {t("workbench.todoDetail.actTransfer")}
          </Button>
        </div>
      </Dialog>

      <Dialog
        open={addSignOpen}
        onOpenChange={setAddSignOpen}
        title={t("workbench.todoDetail.dialogAddSignTitle")}
      >
        <div {...stylex.props(styles.dialogField)}>
          <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.addSignUsers")}</span>
          <Input
            value={addSignUsers}
            onChange={setAddSignUsers}
            placeholder={t("workbench.todoDetail.addSignUsersPlaceholder")}
            ariaLabel={t("workbench.todoDetail.addSignUsers")}
          />
        </div>
        <div {...stylex.props(styles.dialogRow)}>
          <div {...stylex.props(styles.dialogField)} style={{ flex: 1 }}>
            <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.addSignType")}</span>
            <Select
              value={addSignType}
              onChange={(value) => setAddSignType(value as "FRONT" | "BACK")}
              options={[
                { value: "BACK", label: t("workbench.todoDetail.addSignBack") },
                { value: "FRONT", label: t("workbench.todoDetail.addSignFront") },
              ]}
              ariaLabel={t("workbench.todoDetail.addSignType")}
            />
          </div>
          <div {...stylex.props(styles.dialogField)} style={{ flex: 1 }}>
            <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.addSignMode")}</span>
            <Select
              value={addSignMode}
              onChange={(value) => setAddSignMode(value as "SERIAL" | "PARALLEL" | "ORSIGN")}
              options={[
                { value: "SERIAL", label: t("workbench.todoDetail.addSignSerial") },
                { value: "PARALLEL", label: t("workbench.todoDetail.addSignParallel") },
                { value: "ORSIGN", label: t("workbench.todoDetail.addSignOrsign") },
              ]}
              ariaLabel={t("workbench.todoDetail.addSignMode")}
            />
          </div>
        </div>
        <div {...stylex.props(styles.dialogField)}>
          <span {...stylex.props(styles.label)}>{t("workbench.todoDetail.transferReason")}</span>
          <Input
            value={addSignReason}
            onChange={setAddSignReason}
            ariaLabel={t("workbench.todoDetail.transferReason")}
          />
        </div>
        <div {...stylex.props(styles.dialogRow)}>
          <Button variant="secondary" onClick={() => setAddSignOpen(false)}>
            {t("workbench.todoDetail.dialogCancel")}
          </Button>
          <Button
            variant="primary"
            disabled={addSignUsers.trim() === "" || busy}
            onClick={() => {
              act.mutate({
                kind: "addSign",
                body: {
                  type: addSignType,
                  mode: addSignMode,
                  assignees: addSignUsers
                    .split(/[,\s，、]+/)
                    .map((item) => item.trim())
                    .filter((item) => item !== ""),
                  ...(addSignReason.trim() !== "" ? { reason: addSignReason.trim() } : {}),
                },
              });
              setAddSignOpen(false);
            }}
          >
            {t("workbench.todoDetail.actAddSign")}
          </Button>
        </div>
      </Dialog>
    </div>
  );
}

/** 停留时长秒（now 缺省取当下——fmtRemaining 同款缺省注入口径；组件体不直接触钟） */
function staySecondsOf(createdAtIso: string, now: Date = new Date()): number {
  const start = new Date(createdAtIso).getTime();
  if (Number.isNaN(start)) return 0;
  return Math.max(0, Math.round((now.getTime() - start) / 1000));
}

/** 键值对行（值缺位整行不渲染——详情「有则显」口径） */
function FieldRow(props: { label: string; children: ReactNode | undefined }) {
  if (props.children === undefined || props.children === null || props.children === false) {
    return null;
  }
  return (
    <div {...stylex.props(styles.row)}>
      <span {...stylex.props(styles.label)}>{props.label}</span>
      <span {...stylex.props(styles.value)}>{props.children}</span>
    </div>
  );
}
