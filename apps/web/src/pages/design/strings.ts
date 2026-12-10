import { i18next } from "@kortex/i18n";

// 设计中心分区文案（design.* 键段——表单清单/新建/版本、数据表清单/详情、流程表单清单、
// 业务建模入口/会话页签、流程定义页族，2026-11-24 落码批）。
// 首包预算钉 ≤160KB gzip（P6.5 口径）——本键段**不进** packages/i18n 同步资源，
// 经 addResourceBundle 随惰性 chunk 注册：各页面模块渲染前调 ensureDesignStrings()
// （幂等布尔闸，messages/strings.ts 同款先例）。
const zhCN = {
  forms: {
    filterStatus: "状态",
    filterKeyword: "关键词",
    filterAll: "全部",
    actionPreview: "预览",
    actionVersions: "版本",
    more: "更多",
    moreTitle: "更多操作",
    descOf: "共 {{total}} 个表单",
    createTitle: "新建表单",
    createKey: "表单键",
    createKeyHint: "小写 kebab-case，创建后不可修改",
    createKeyInvalid: "表单键需为小写 kebab-case（字母开头，可含数字与连字符）",
    createName: "名称",
    createDesc: "描述",
    createSave: "保存",
    createSuccess: "表单已创建",
    createFailed: "创建失败：{{message}}",
    filterEmpty: "筛选无结果——请调整或清空筛选",
  },
  tables: {
    filterStatus: "状态",
    filterDrift: "漂移",
    filterKeyword: "关键词",
    filterAll: "全部",
    filterEmpty: "筛选无结果——请调整或清空筛选",
    colUpdated: "更新时间",
    tabStructure: "结构",
    tabPlans: "变更方案",
    driftNotChecked: "未检测",
    driftConsistent: "一致",
    driftDetected: "漂移",
    roleMain: "主表",
    roleSub: "子表",
    roleManaged: "托管",
    roleAssoc: "关联",
    descOf: "共 {{total}} 张表",
    actionStructure: "结构",
    actionPlans: "方案",
    actionLogs: "台账",
  },
  flow: {
    statusDraft: "草稿",
    statusReady: "就绪",
    statusPublished: "已发布",
    filterEmpty: "筛选无结果——请调整或清空筛选",
  },
  modeling: {
    entryDesc: "以工单类型为锚的配置会话——左侧选择类型进入，按序列搭建表结构、表单、流程与发布",
    searchType: "搜索类型名称或编码",
    tabRelease: "发布",
    releaseTitle: "就绪检查与发布序列",
    releaseSeqHint: "表结构 → 表单 → 流程；各段走各自管线与审核通道",
    releaseOpenTables: "去表结构建模",
    releaseOpenDesigner: "去表单设计器",
    releaseOpenWorkbench: "去流程表单工作台",
    releaseDone: "已就绪——按序列完成发布",
    releaseStepOpen: "去处理",
  },
  processes: {
    title: "流程定义",
    descOf: "共 {{total}} 个流程定义",
    filterStatus: "状态",
    filterKeyword: "关键词",
    filterAll: "全部",
    statusEditing: "编辑中",
    statusPublished: "已发布",
    statusSuspended: "已挂起",
    statusDeleted: "已删除",
    colDefKey: "defKey",
    colName: "名称",
    colVersion: "当前版本",
    colStatus: "状态",
    colUpdated: "更新时间",
    actionDesign: "设计",
    importDraft: "导入草稿",
    importDraftHint: "暂无导入端点——导入能力随流程定义编辑批启用",
    empty: "暂无流程定义",
    filterEmpty: "筛选无结果——请调整或清空筛选",
    loadFailed: "加载失败：{{message}}",
    designerTitle: "流程设计器",
    backToList: "返回流程定义",
    canvasTitle: "流程画布（只读）",
    canvasNoVersion: "暂无已发布版本——发布后可在此查看流程图",
    canvasLoading: "画布装载中…",
    infoTitle: "版本与发布信息",
    infoLatestHash: "最新发布校验哈希",
    infoPublishedAt: "最新发布时刻",
    infoDraftVersion: "草稿版本号",
    versionsTitle: "版本列表",
    versionsEmpty: "暂无发布版本",
    validateTitle: "发布校验",
    validateRun: "校验最新版本",
    validateValid: "校验通过",
    validateEmpty: "发布后可对最新版本执行发布校验（规则链报告）",
    validateFailed: "校验请求失败：{{message}}",
    issueError: "错误",
    issueWarn: "警告",
    descLatest: "最新发布版本 v{{version}} · {{time}}",
    descNever: "从未发布",
  },
};

type DesignSegment = typeof zhCN;

let registered = false;

/**
 * 注册 design.* 键段（幂等布尔闸——首包预算钉 ≤160KB：键段不进 packages/i18n 同步资源，
 * 随页面 lazy chunk 在渲染前注册。i18next 必须已 init（main.tsx initLocale 先于首帧；
 * 测试 beforeEach initLocale 先于 render——注册发生在组件函数体首行，时序确定）。
 */
export function ensureDesignStrings(): void {
  if (registered) return;
  registered = true;
  i18next.addResourceBundle("zh-CN", "translation", { design: zhCN }, true, true);
}

export type { DesignSegment };
