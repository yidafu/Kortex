// 发起工单 · 第二步 填报（路由布局方案 §4.1 / §5.6 模板 F——自原 launch/$formKey/index.tsx
// 平移换挂载：已发布快照 START 视角 DynamicForm + 标题/优先级基础字段 + SubmitBar 暂存族；
// 30s 自动暂存与幂等会话在 use-launch-session 收口）。渲染输入 = 前端组合三读（§7-⑨ 裁定：
// design 快照结构读 + /form-meta + /dicts 聚合面），组装手法与 FD6 预览同款（use-render-input）。
// E2E 依赖锚：提交成功落 /workbench/orders/$businessKey（use-launch-session navigate 原链）；
// 「再发一单」回本页入口 = 工单详情页头次操作（detailTabs.again）。
import { DynamicForm, createBatchDictLoader, createHttpDictLoader } from "@kortex/form-runtime";
import type { SubmitPayload } from "@kortex/form-runtime";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams, useSearch } from "@tanstack/react-router";
import { Input, PageHeader, Panel, Select, Tag, toast } from "@kortex/ui";
import { useLaunchSession } from "../use-launch-session";
import { SubmitBar } from "./submit-bar";
import { ensureWorkbenchStrings } from "../../../strings";
import type { WoPriority } from "../../../runtime-client";

// 字典加载器模块单例（preview.tsx 同款口径——/dicts 聚合面渲染器内部消费）
const dictLoader = createHttpDictLoader({ baseUrl: "/api" });
const dictBatchLoader = createBatchDictLoader({ baseUrl: "/api" });

const styles = stylex.create({
  wrap: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
  },
  card: { width: 720, maxWidth: "100%", display: "flex", flexDirection: "column", gap: 12 },
  basicRow: { alignItems: "flex-end", display: "flex", gap: 8 },
  basicField: { display: "flex", flexDirection: "column", flex: 1, gap: 4 },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
  priority: { width: 140 },
  notPublished: { display: "flex", gap: 6 },
});

const PRIORITY_OPTIONS = [
  { value: "URGENT", label: "紧急" },
  { value: "HIGH", label: "高" },
  { value: "NORMAL", label: "普通" },
  { value: "LOW", label: "低" },
];

export function WorkbenchOrderNewFillPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { formKey } = useParams({ strict: false }) as { formKey: string };
  const search = useSearch({ strict: false }) as {
    typeCode?: string;
    typeName?: string;
    draftId?: string;
  };
  const session = useLaunchSession({
    formKey,
    // search 值防御性 String 化（TanStack Router 对数字形串做 JSON 解析——validateSearch 之外的兜底）
    typeCode: search.typeCode !== undefined ? String(search.typeCode) : undefined,
    typeName: search.typeName !== undefined ? String(search.typeName) : undefined,
    draftId: search.draftId !== undefined ? String(search.draftId) : undefined,
    navigate,
  });

  return (
    <div {...stylex.props(styles.wrap)}>
      <PageHeader
        title={session.formDefName}
        desc={
          search.typeName !== undefined
            ? `${t("workbench.launchForm.contextType")}：${search.typeName}${
                search.typeCode !== undefined ? `（${search.typeCode}）` : ""
              }`
            : undefined
        }
        backLabel={t("workbench.launchForm.back")}
        onBack={() => void navigate({ to: "/workbench/orders/new" })}
      />
      <div {...stylex.props(styles.card)}>
        <SubmitBar
          onBack={() => void navigate({ to: "/workbench/orders/new" })}
          onSave={() => void session.saveNow()}
          savedAt={session.savedAt}
          autoSaveArmed={session.autoSaveArmed}
          savePending={session.savePending}
          restored={session.restored}
          dirty={session.dirty}
          sessionKey={session.sessionKey}
        />
        <Panel>
          {session.notPublished ? (
            <div {...stylex.props(styles.notPublished)}>
              <Tag tone="danger">{t("workbench.launchForm.notPublished")}</Tag>
            </div>
          ) : null}
          <div {...stylex.props(styles.basicRow)}>
            <div {...stylex.props(styles.basicField)}>
              <span {...stylex.props(styles.label)}>{t("workbench.launchForm.titleLabel")}</span>
              <Input
                value={session.title}
                onChange={session.setTitle}
                placeholder={t("workbench.launchForm.titlePlaceholder")}
                ariaLabel={t("workbench.launchForm.titleLabel")}
              />
            </div>
            <div {...stylex.props(styles.priority)}>
              <span {...stylex.props(styles.label)}>{t("workbench.launchForm.priorityLabel")}</span>
              <Select
                value={session.priority}
                onChange={(value) => session.setPriority(value as WoPriority)}
                options={PRIORITY_OPTIONS}
                ariaLabel={t("workbench.launchForm.priorityLabel")}
              />
            </div>
          </div>
          <div style={{ height: 4 }} />
          {session.pkg === null ? (
            <Panel title="…">
              <span {...stylex.props(styles.label)}>…</span>
            </Panel>
          ) : (
            <DynamicForm
              pkg={session.pkg}
              defaultWidgets={session.defaultWidgets}
              dictLoader={dictLoader}
              dictBatchLoader={dictBatchLoader}
              submitLabel={t("workbench.launchForm.submit")}
              beforeSubmit={() => {
                // H2 守卫：标题必填（主表列最小载体挂账——语义字段自动抽取随后续批）
                if (session.title.trim() === "") {
                  toast(t("workbench.launchForm.titleRequired"), "danger");
                  return false;
                }
                return true;
              }}
              onSubmit={(payload: SubmitPayload, helpers) => {
                void session.submit(payload, helpers);
              }}
              onValuesChange={session.notifyValues}
            />
          )}
        </Panel>
      </div>
    </div>
  );
}
