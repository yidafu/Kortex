// 发布结果弹框（200 载荷语义——校验不过不报 4xx；issues 按 checkId 分组呈现）。
import { Dialog, LinkButton, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import type { PublishResult } from "../hooks/use-form-page-actions";

/** 发布校验 checkId → 人话名称（后端 1–20；4 并入 Check03、6 尚未实现也保留词条——避免裸数字） */
const CHECK_LABELS: Record<string, string> = {
  "1": "字段键格式与唯一",
  "2": "已发布字段不可变",
  "3": "业务号前缀",
  "4": "工单类型绑定",
  "5": "组件兼容",
  "6": "字典引用",
  "7": "子表结构",
  "8": "联动条件引用",
  "9": "脚本编译与试算",
  "10": "截止时间标记",
  "11": "表结构漂移",
  "12": "字段全绑定",
  "13": "内容块归属",
  "14": "接管键备案",
  "15": "SLA/升级链引用",
  "16": "表组",
  "17": "块与来源列",
  "18": "节点×块绑定",
  "19": "节点分派",
  "20": "审批闸引用",
};

const styles = stylex.create({
  group: { marginBottom: 12 },
  groupTitle: {
    alignItems: "center",
    display: "flex",
    fontSize: 13,
    fontWeight: 600,
    gap: 8,
    marginBottom: 4,
  },
  issue: { alignItems: "baseline", display: "flex", fontSize: 12.5, gap: 8, padding: "3px 0" },
  field: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  ok: { color: "var(--kx-success)", fontSize: 13 },
});

export function PublishResultDialog({
  result,
  onClose,
  onLocateField,
}: {
  result: PublishResult | null;
  onClose: () => void;
  /** 字段级 issue 点击定位（缺省只读展示——弹框可独立用于只读报告） */
  onLocateField?: (fieldKey: string) => void;
}) {
  const { t } = useTranslation();
  if (result === null) return null;
  const issues = result.issues ?? [];
  const groups = new Map<string, PublishResult["issues"]>();
  for (const issue of issues) {
    const bucket = groups.get(issue.checkId) ?? [];
    bucket.push(issue);
    groups.set(issue.checkId, bucket);
  }
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={result.published ? "发布成功" : "发布校验未过"}
      hint={result.published ? `v${result.version ?? ""}` : `${issues.length} 项问题`}
      width={640}
      footer={<span {...stylex.props(styles.ok)}>{t("modeling.wizardCondOk")}</span>}
    >
      {result.published ? (
        <div {...stylex.props(styles.ok)}>
          版本 v{result.version ?? "?"} 已占用，可进入渲染与运行态。
        </div>
      ) : (
        [...groups.entries()].map(([checkId, bucket]) => (
          <div key={checkId} {...stylex.props(styles.group)}>
            <div {...stylex.props(styles.groupTitle)}>
              <Tag tone={(bucket?.[0]?.level ?? "ERROR") === "WARN" ? "warning" : "danger"} dot>
                {checkId}
              </Tag>
              <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>
                {CHECK_LABELS[checkId] !== undefined
                  ? `检查 ${checkId} · ${CHECK_LABELS[checkId]}`
                  : `检查 ${checkId}`}
                {" · "}
                {bucket?.length ?? 0} 项
              </span>
            </div>
            {(bucket ?? []).map((issue, index) => (
              <div key={`${issue.fieldKey ?? ""}/${index}`} {...stylex.props(styles.issue)}>
                {issue.fieldKey != null &&
                  (onLocateField === undefined ? (
                    <span {...stylex.props(styles.field)}>{issue.fieldKey}</span>
                  ) : (
                    <LinkButton
                      size="sm"
                      onClick={() => {
                        onLocateField(issue.fieldKey ?? "");
                      }}
                    >
                      {issue.fieldKey}
                    </LinkButton>
                  ))}
                <span>{issue.message}</span>
              </div>
            ))}
          </div>
        ))
      )}
    </Dialog>
  );
}
