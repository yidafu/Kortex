/**
 * 包内文案目录（zh-CN 基线 + i18next 桥接）。
 *
 * 文案键与 zh-CN 文本逐字对齐原仓 @kortex/i18n formRuntime.* / common.* 条目（冻结
 * 基线）。K2 的 @kortex/i18n 资源随域落码扩充（tables.* 先例）——form-runtime 的键集
 * 未入其资源前以本目录兜底：已初始化且宿主登记了同名键时优先 i18next 查询（宿主可
 * 覆写文案），否则直出内置 zh-CN。插值形参 {{name}} 与 i18next 语法一致。
 */

import { i18next } from "@kortex/i18n";

const BUILTIN_ZH_CN: Record<string, string> = {
  "common.approvalComment": "审批意见",
  "common.delete": "删除",
  "common.submit": "提交",
  "formRuntime.addRow": "添加一行",
  "formRuntime.cascadeLevelAria": "{{label}}第 {{level}} 级",
  "formRuntime.clearLocate": "清除",
  "formRuntime.commentRequired": "请填写审批意见",
  "formRuntime.currencyLabel": "币种：{{currency}}",
  "formRuntime.dictEmptyResponse": "字典响应为空",
  "formRuntime.dictHttpError": "字典加载失败（HTTP {{status}}）",
  "formRuntime.dictNoEnvelope": "字典响应缺少统一封装",
  "formRuntime.fieldFormat": "{{label}}{{message}}",
  "formRuntime.fieldRequired": "{{label}}不能为空",
  "formRuntime.fileNo": "文件 {{no}}",
  "formRuntime.geoBrowserLocate": "浏览器定位",
  "formRuntime.geoCurrentLocation": "获取当前位置",
  "formRuntime.geoEncodeHint": "已启用地理编码（坐标换算由服务端执行）",
  "formRuntime.geoLocateFailed": "定位失败",
  "formRuntime.geoLocating": "定位中…",
  "formRuntime.geoNotLocated": "尚未定位",
  "formRuntime.geoUnsupported": "当前环境不支持浏览器定位",
  "formRuntime.importFailed": "导入文件解析失败",
  "formRuntime.importNoRows": "未解析到可导入的数据行（需表头 + 数据行）",
  "formRuntime.importRows": "导入行",
  "formRuntime.latitude": "纬度",
  "formRuntime.latitudeAria": "{{label}}纬度",
  "formRuntime.longitude": "经度",
  "formRuntime.longitudeAria": "{{label}}经度",
  "formRuntime.maskedHint": "已按节点脱敏策略掩码展示；提交视同未修改",
  "formRuntime.maxRowsNote": "最多 {{count}} 行",
  "formRuntime.noAttachment": "未上传附件",
  "formRuntime.opaqueKeyHint": "选项供给端口未注入，当前以业务键直填",
  "formRuntime.optionsEmpty": "暂无选项",
  "formRuntime.optionsGroupAria": "{{label}}选项",
  "formRuntime.personCandidatesAria": "{{label}}候选",
  "formRuntime.personEmpty": "候选目录为空",
  "formRuntime.personNoMatch": "无匹配人员",
  "formRuntime.personSearchPlaceholder": "搜索姓名",
  "formRuntime.personSupplyTruncated":
    "候选目录已达供给上限（{{count}} 条），未加载的选项搜不到——请改用唯一标识，或联系管理员扩大目录供给",
  "formRuntime.primaryColumnAria": "主记录切换",
  "formRuntime.primaryRowTag": "主记录",
  "formRuntime.rmbUppercaseLabel": " · 大写：{{text}}",
  "formRuntime.rowActionsAria": "行操作",
  "formRuntime.selectOption": "选择 {{value}}",
  "formRuntime.setPrimaryRow": "设为主记录",
  "formRuntime.subtableNoColumns": "子表列未定义",
  "formRuntime.subtableNoRows": "暂无明细行",
  "formRuntime.treeExpand": "展开 {{label}}",
  "formRuntime.ungroupedSection": "未分组",
  "formRuntime.validateFileMaxCount": "最多上传 {{count}} 个文件",
  "formRuntime.validateInteger": "请输入整数",
  "formRuntime.validateMax": "不能大于 {{value}}",
  "formRuntime.validateMaxDate": "不能晚于 {{value}}",
  "formRuntime.validateMaxLength": "不能超过 {{count}} 个字符",
  "formRuntime.validateMin": "不能小于 {{value}}",
  "formRuntime.validateMinDate": "不能早于 {{value}}",
  "formRuntime.validateMinLength": "至少输入 {{count}} 个字符",
  "formRuntime.validateNumber": "请输入有效的数值",
  "formRuntime.validateOptionInvalid": "选项不在合法值范围内",
  "formRuntime.validatePattern": "格式不正确",
  "formRuntime.widgetDegraded": "组件 {{widget}} 不可用，已按 {{fallback}} 降级渲染",
};

export type MessageParams = Record<string, string | number>;

function interpolate(template: string, params: MessageParams): string {
  return template.replace(/\{\{(\w+)\}\}/g, (match, name: string) =>
    name in params ? String(params[name]) : match,
  );
}

/**
 * 包内文案查询：i18next 已初始化且宿主登记了键 → 宿主文案；否则内置 zh-CN 兜底。
 * i18next 未初始化时 `.t` 会告警并回落键名，故先按 isInitialized 闸门。
 */
export function message(key: string, params: MessageParams = {}): string {
  const builtin = BUILTIN_ZH_CN[key];
  if (i18next.isInitialized) {
    const translated = i18next.t(key, { defaultValue: builtin ?? key, ...params });
    if (typeof translated === "string" && translated !== key) return translated;
  }
  return builtin !== undefined ? interpolate(builtin, params) : key;
}
