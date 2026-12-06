import { i18next } from "@kortex/i18n";

// 操作日志页族文案（audit.* 顶级键段——首包预算钉 ≤160KB（P6.5 口径）：不进 packages/i18n
// 同步资源，随页面 lazy chunk 经 addResourceBundle 惰性注册——照 pages/messages/strings.ts 先例。
// 组件第一行调 ensureAuditStrings()（幂等布尔闸）。
const zhCN = {
  common: {
    query: "查询",
    reset: "重置",
    back: "返回",
    opCol: "操作",
    totalRows: "共 {{total}} 条",
    loading: "加载中…",
    loadFailed: "加载失败：{{message}}",
    notFound: "日志不存在或不可见（参与视角外同码防枚举）",
    none: "—",
    detail: "详情",
    e2eHidden: "已按测试数据卫生隐藏 {{count}} 条（?showE2E=1 放行）",
    allLogTypes: "全部类型",
  },
  logType: {
    DOCUMENT_OP: "单据操作",
    FORM_DATA: "表单数据",
    CONFIG: "配置变更",
    AUDIT_ACCESS: "审计访问",
  },
  opResult: {
    SUCCESS: "成功",
    FAILURE: "失败",
  },
  actorSource: {
    USER: "人工",
    SYSTEM: "系统",
    API: "开放接口",
  },
  list: {
    filterLogType: "日志类型",
    filterActor: "操作人",
    filterKeyword: "关键词（业务号 / 链路标识）",
    filterDateFrom: "时间从",
    filterDateTo: "时间至",
    colTime: "时间",
    colActor: "操作人",
    colType: "类型",
    colTarget: "对象",
    colSummary: "摘要",
    empty: "暂无操作日志",
    emptyFiltered: "无匹配日志——调整筛选后重试",
    dataScopeAuditor: "审计员全量视角",
    dataScopeParticipant: "参与关系视角",
  },
  detail: {
    backToList: "返回日志清单",
    basicTitle: "基本信息",
    changesTitle: "字段级变更明细",
    dataChangesTitle: "表单数据变更",
    contextTitle: "操作上下文",
    colField: "字段",
    colChangeType: "变更",
    colBefore: "旧值",
    colAfter: "新值",
    colTime: "时间",
    colTable: "表",
    colRow: "行键",
    colColumn: "列",
    masked: "已脱敏",
    changeADD: "新增",
    changeUPDATE: "更新",
    changeREMOVE: "移除",
    changeSWITCH: "切换",
    dataChangeROW_INSERT: "插行",
    dataChangeROW_DELETE: "删行",
    dataChangeCOLUMN_UPDATE: "列更新",
    dataChangeMAIN_ROW_SWITCH: "主记录切换",
    maskNote: "掩码字段旧值/新值均为脱敏后值（审计域掩码内建规则 fail-safe）",
    colLogType: "日志类型",
    colOpType: "操作类型",
    colOpResult: "结果",
    colErrorCode: "错误码",
    colErrorMessage: "错误信息",
    colBusinessKey: "业务号",
    colBizType: "业务类型",
    colFormKey: "表单键",
    colFormVersion: "表单版本",
    colIp: "来源 IP",
    colUserAgent: "User-Agent",
    colDuration: "耗时",
    colSourceSystem: "来源系统",
    colActorSource: "主体类型",
    colCreatedAt: "时间",
    openTrace: "查看链路轨迹",
    emptyChanges: "无字段级变更",
    emptyDataChanges: "无表单数据变更",
  },
  trace: {
    empty: "该链路暂无日志",
    colTime: "时间",
    count: "共 {{count}} 条操作记录（时间正序）",
  },
};

type AuditSegment = typeof zhCN;

let registered = false;

/** 注册 audit.* 顶级键段（幂等布尔闸——随页面 lazy chunk 惰性注册，首包零增量） */
export function ensureAuditStrings(): void {
  if (registered) return;
  registered = true;
  i18next.addResourceBundle("zh-CN", "translation", { audit: zhCN }, true, true);
}

export type { AuditSegment };
