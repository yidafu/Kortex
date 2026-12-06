import { i18next } from "@kortex/i18n";

// 系统管理页族增量文案（admin.* 键段——packages/i18n 本批不动：页面内新增文案走本地
// strings 模块，先例 pages/messages/strings.ts）。注册幂等：模块级自注册（i18next 已 init 时）
// + 各页面组件首行 ensureAdminStrings() 兜底（测试 import 先于 beforeEach initLocale 的时序坑，
// addResourceBundle 未 init 即调用会抛——见 messages/strings.ts 同款注记）。
const zhCN = {
  common: {
    tabBasic: "基本信息",
    tabOverview: "概览",
    totalRows: "共 {{total}} 条",
    keyword: "关键词",
    all: "全部",
    back: "返回",
    loadFailed: "加载失败：{{message}}",
    notFound: "目标不存在或已删除",
  },
  dicts: {
    itemCountCol: "项数",
    keywordPlaceholder: "按 dict_key / 名称检索",
    fieldVersion: "数据版本",
    fieldCreateTime: "创建时间",
    fieldUpdateTime: "更新时间",
    backToList: "返回字典清单",
  },
  woTypes: {
    searchPlaceholder: "按名称 / 编码 / 前缀检索",
    tabForm: "表单绑定",
    fieldVersion: "数据版本",
    backToList: "返回类型树",
    parentDerived: "父类型（按编码推导）",
    created: "类型已创建",
  },
  widgets: {
    detail: "详情",
    tabReferences: "引用表单",
    fieldDescription: "描述",
    fieldIcon: "图标",
    fieldRenderer: "渲染键",
    fieldSortNo: "面板排序",
    fieldPlugin: "插件",
    fieldDictStructure: "字典形态限定",
    fieldVersion: "数据版本",
    backToList: "返回组件清单",
    configSchemaTitle: "属性面板配置 schema",
    configSchemaEmpty: "该组件无配置 schema（属性面板按缺省渲染）",
    refsCount: "引用 {{count}} 处字段（草稿现态 + 发布态聚合）",
    refsEmpty: "无表单字段引用该组件",
  },
  org: {
    detailBack: "返回组织架构",
    viewPeople: "查看在册人员",
    treeSearch: "检索组织",
    treeSearchPlaceholder: "按名称 / org_key 检索",
    crewBack: "返回班组",
    crewMembers: "树内班组（成员）",
    personBack: "返回人员清单",
    personCreateTitle: "新建人员",
    personCreateHint: "基本信息 + 组织归属 + 角色一次录入；提交后回人员清单",
    orgRelSection: "组织归属（≥1 主属——主属非班组）",
    orgRelPrimary: "主属",
    orgRelConcurrent: "兼职",
    orgRelEmpty: "暂不设置组织归属（可创建后在组织树调整）",
    orgRelCycleHint: "点击树中组织循环设置：主属 → 兼职 → 移除；组织归属可暂不设置（创建后回改）",
    rolesSection: "角色（可多选）",
    rolesEmpty: "暂无角色可分配",
    workloadKpiPersons: "人员总数（当页口径）",
    workloadKpiWithSnapshot: "有快照",
    workloadKpiInFlight: "在途合计",
    workloadKpiCandidate: "候选合计",
    personCreated: "人员已创建",
    personCreateFailed: "创建失败：{{message}}",
    loading: "加载中…",
    cancel: "取消",
    submit: "创建",
  },
  sla: {
    policyBack: "返回策略清单",
    detailTitle: "策略概览",
    fieldCalendar: "业务日历键",
    fieldVersion: "版本",
    fieldUpdated: "更新时间",
    escalationNone: "未绑定升级链",
    escalationNote: "本策略未绑定升级链（ttoBreachAction 非 ESCALATION 时无需绑定）",
    escalationOpenEditor: "打开档位编辑器",
    escalationLinked: "绑定升级链",
    tierCol: "档位",
    triggerCol: "触发条件",
    actionCol: "动作",
    targetCol: "目标",
    minGapCol: "间隔下界",
    repeatCol: "重复间隔",
    pauseSuspended: "挂起恒暂停（suspended 恒 true——资产闸门）",
    ttrReadonly: "TTO / TTR 口径只读——调整走「编辑策略」（CAS 40994 冲突页内回显）",
    minGapMinutes: "分钟",
  },
};

type AdminSegment = typeof zhCN;

let registered = false;

/** 注册 admin.* 键段（幂等布尔闸——时序约束见文件头注记） */
export function ensureAdminStrings(): void {
  if (registered) return;
  registered = true;
  i18next.addResourceBundle("zh-CN", "translation", { admin: zhCN }, true, true);
}

if (i18next.isInitialized) {
  ensureAdminStrings();
}

export type { AdminSegment };
