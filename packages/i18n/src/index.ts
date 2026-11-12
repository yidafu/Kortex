import i18next from "i18next";
import { initReactI18next } from "react-i18next";

// 文案资源（承原仓 @kortex/i18n 口径：zh-CN 直显语言，en 字典懒加载挂账——脚手架仅 zh-CN 基线；
// 域文案随落码在各消费位置或本包扩充）
const zhCN = {
  translation: {
    app: {
      title: "Kortex2 表单平台",
    },
    nav: {
      exec: "执行",
      "exec.woList": "工单列表（WB1）",
      "exec.woCreate": "发起工单（WB3）",
      "exec.todo": "待办（切片 D 审批）",
      design: "设计",
      "design.group": "设计（R14-i 主入口 = 工作台；表建模器 = 独立资产页）",
      "design.workbench": "业务建模工作台（R14 · C6）",
      "design.formCanvas": "表单画布（工作台深链 · C6）",
      "design.flowCanvas": "流程画布（工作台深链 · 二期）",
      "design.tables": "数据表建模器（R6 表结构先行）",
      admin: "管理",
      "admin.group": "管理（一期空壳 · 二期启用）",
      "admin.dicts": "字典与工单类型",
      "admin.org": "组织与人员",
    },
    tables: {
      title: "数据表建模",
      tabList: "表清单",
      tabModeling: "建模画布",
      tabPlans: "方案与审核",
      tabLogs: "DDL 台账",
      colTable: "表名",
      colDisplay: "显示名",
      colRole: "表组角色",
      colStatus: "状态",
      colVersion: "结构版本",
      colOwner: "owner_form_key",
      colDrift: "drift",
      colOperation: "操作",
      btnCreate: "新建表",
      btnModel: "建模",
      btnDelete: "删除草稿",
      btnDrift: "drift 检测",
      btnSave: "保存建模编辑",
      btnGenerate: "生成方案",
      btnApprove: "批准",
      btnReject: "驳回（意见必填）",
      btnExecute: "执行",
      btnCancel: "取消",
      statusDraft: "草稿",
      statusActive: "已生效",
      statusArchived: "已归档",
      planPending: "待审核",
      planApproved: "已批准",
      planExecuting: "执行中",
      planSuccess: "已执行",
      planFailed: "失败",
      planRejected: "已驳回",
      planNoChange: "无变更",
      sessionStrip: "业务建模工作台",
      sessionStep: "②表结构（本页）",
      hintWhitelist: "演进白名单：列只增不删 · 不改名 · 类型仅无损放大",
    },
  },
};

/** 语言初始化（render 前调用；装载完成才渲染首帧，失败也 resolve 不阻塞启动——承原仓口径） */
export async function initLocale(): Promise<void> {
  await i18next.use(initReactI18next).init({
    lng: "zh-CN",
    fallbackLng: "zh-CN",
    defaultNS: "translation",
    resources: { "zh-CN": zhCN },
    interpolation: { escapeValue: false },
    react: { useSuspense: false },
  });
}

export { i18next };
export const APP_TITLE = "app.title" as const;
// 表建模器文案键集（design.tables 命名空间——const 键导出先例）
export const TABLES_TITLE = "tables.title" as const;
