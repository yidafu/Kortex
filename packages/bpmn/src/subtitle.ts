/**
 * 任务卡副标题派生：任务节点第二行「👤 办理人 · 表单」小字；文案走 @kortex/i18n 键，
 * 渲染期求值——画布控件文案同源消费口径。
 * 数据源 = 元素业务对象上的 kortex: 扩展元素（Assignee / FormBinding / Dispatch），
 * 只做展示摘要，语义口径以属性面板与发布校验为准。
 */
import { t } from "@kortex/i18n";
import { readKortexExtension, type KortexBusinessObject } from "./kortex-extensions";

function assigneePart(businessObject: KortexBusinessObject): string | undefined {
  const assignee = readKortexExtension(businessObject, "kortex:Assignee");
  if (!assignee) return undefined;
  // 优先序与编译器 AssigneeIr 消费面一致：规则键 > 固定人员 > 角色 > 表达式
  const ruleKey = assignee.ruleKey;
  if (typeof ruleKey === "string" && ruleKey !== "") {
    return t("bpmn.subtitle.sourceRuleKey", { ruleKey });
  }
  const fixedUsers = assignee.fixedUsers;
  if (typeof fixedUsers === "string" && fixedUsers.trim() !== "") {
    return t("bpmn.subtitle.sourceFixedUsers");
  }
  const role = assignee.role;
  if (typeof role === "string" && role.trim() !== "") {
    return t("bpmn.subtitle.sourceRole");
  }
  const expression = assignee.expression;
  if (typeof expression === "string" && expression.trim() !== "") {
    return t("bpmn.subtitle.sourceExpression");
  }
  return undefined;
}

function formBindingPart(businessObject: KortexBusinessObject): string | undefined {
  const binding = readKortexExtension(businessObject, "kortex:FormBinding");
  if (!binding || typeof binding.formKey !== "string" || binding.formKey === "") return undefined;
  return binding.versionPolicy === "FIXED" && typeof binding.fixedVersion === "number"
    ? t("bpmn.subtitle.formFixed", { version: binding.fixedVersion })
    : t("bpmn.subtitle.formLatest");
}

function dispatchPart(businessObject: KortexBusinessObject): string | undefined {
  const dispatch = readKortexExtension(businessObject, "kortex:Dispatch");
  const body = dispatch?.body;
  if (typeof body !== "string" || body.trim() === "") return undefined;
  try {
    const spec = JSON.parse(body) as Record<string, unknown>;
    // 步骤键 ruleKey / steps[0].dispatcher 均可作摘要（DSL 形态权威 = 节点分派域）
    const ruleKey = spec.ruleKey;
    if (typeof ruleKey === "string" && ruleKey !== "") {
      return t("bpmn.subtitle.sourceDispatch");
    }
    const steps = spec.steps;
    if (Array.isArray(steps) && steps.length > 0) {
      return t("bpmn.subtitle.sourceDispatch");
    }
  } catch {
    // 非法 DSL JSON 副标题不展示明细，不阻断渲染
  }
  return undefined;
}

/** 服务任务副标题（bpmn:serviceTask）：SPI→载体键 / HTTP→method url；属性编辑卡挂账随画布批 */
export function deriveServiceTaskSubtitle(
  businessObject: KortexBusinessObject | null | undefined,
): string | undefined {
  const st = readKortexExtension(businessObject, "kortex:ServiceTask");
  if (!st) return undefined;
  if (st.carrier === "HTTP" && typeof st.url === "string" && st.url.trim() !== "") {
    const method = typeof st.method === "string" && st.method.trim() !== "" ? st.method : "POST";
    return t("bpmn.subtitle.serviceHttp", { method, url: st.url });
  }
  const key = st.spiTypeKey;
  if (typeof key === "string" && key.trim() !== "") {
    return t("bpmn.subtitle.serviceSpi", { key });
  }
  return undefined;
}

/**
 * 派生任务卡副标题（UserTask/Task）：办理人 → 表单绑定 → 分派 DSL 依次组装，全缺省 = 「👤 未配置」。
 * 返回 undefined 表示该元素不渲染副标题（非任务元素由调用方过滤）。
 */
export function deriveTaskSubtitle(
  businessObject: KortexBusinessObject | null | undefined,
): string | undefined {
  if (!businessObject) return t("bpmn.subtitle.unconfigured");
  const parts = [assigneePart(businessObject), formBindingPart(businessObject)].filter(
    (part): part is string => part !== undefined,
  );
  if (parts.length > 0) return parts.join(" · ");
  return dispatchPart(businessObject) ?? t("bpmn.subtitle.unconfigured");
}
