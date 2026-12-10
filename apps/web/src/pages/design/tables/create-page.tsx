import {
  CreateTableForm,
  LeaveConfirmDialog,
  ensureTableDesignerStrings,
} from "@kortex/table-designer";
import { PageHeader } from "@kortex/ui";
import { useBlocker, useNavigate } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { useCallback, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { useTableDesignerApi } from "./api";

// 新建表页（/design/tables/new——模板 C：统一页头 + 表单卡族 + sticky 操作条）：
// 创建的是结构草稿，成功后跳该表的结构页继续「生成方案 → 审核 → 执行」。
// 表单本体 = @kortex/table-designer；传输（端口适配）与未保存离开拦截（路由 blocker）留在宿主。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    minWidth: 0,
    width: "100%",
  },
});

export function TableCreatePage() {
  ensureTableDesignerStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const api = useTableDesignerApi();
  /** 表单脏态（blocker 读 ref，避免每次输入重注册拦截器） */
  const dirtyRef = useRef(false);
  /** 创建成功后的跳转不被拦截 */
  const createdRef = useRef(false);
  const [leavePrompt, setLeavePrompt] = useState<{ leave: () => void; stay: () => void } | null>(
    null,
  );

  // 未保存离开拦截（模板 C 双通道）：站内导航经 useBlocker 弹确认，关 / 刷新走 beforeunload
  useBlocker({
    shouldBlockFn: () => {
      if (createdRef.current || !dirtyRef.current) return false;
      return new Promise<boolean>((resolve) => {
        setLeavePrompt({
          leave: () => {
            setLeavePrompt(null);
            resolve(false);
          },
          stay: () => {
            setLeavePrompt(null);
            resolve(true);
          },
        });
      });
    },
    enableBeforeUnload: () => dirtyRef.current && !createdRef.current,
  });

  const handleDirtyChange = useCallback((dirty: boolean) => {
    dirtyRef.current = dirty;
  }, []);

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("tables.btnCreate")}
        desc={t("tableDesigner.desc")}
        backLabel={t("tables.backToList")}
        onBack={() => {
          void navigate({ to: "/design/tables" });
        }}
      />
      <CreateTableForm
        api={api}
        onDirtyChange={handleDirtyChange}
        onCancel={() => {
          void navigate({ to: "/design/tables" });
        }}
        onCreated={(tableName) => {
          createdRef.current = true;
          void navigate({ to: "/design/tables/$tableKey", params: { tableKey: tableName } });
        }}
      />
      <LeaveConfirmDialog
        open={leavePrompt !== null}
        onStay={() => leavePrompt?.stay()}
        onLeave={() => leavePrompt?.leave()}
      />
    </div>
  );
}
