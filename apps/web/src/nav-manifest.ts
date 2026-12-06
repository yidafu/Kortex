// 导航清单单一数据源（路由布局方案 §2.2：三分区 → 分组 → 菜单项）。
// SideNav 分组、顶栏分区落点、面包屑 staticData 解析、路由清单测试共用本表；
// 标签文案在 packages/i18n（nav.* 键），路由 staticData 持有 nav/breadcrumb 键引用本表键名。
// 分区键沿用历史 nav.exec/design/admin（文案 = 工作台/设计中心/系统管理，键不改——§10-2）。

export type ZoneKey = "exec" | "design" | "admin";

export interface NavLeaf {
  /** 高亮键（= 路由 staticData.nav，段式与路由前缀一致：workbench.* / design.* / admin.*） */
  key: string;
  labelKey: string;
  /** 目标路径；下批未落页项缺省（导航 disabled + 原因） */
  to?: string;
  /** 计数角标来源（目前仅 todos——待办数） */
  badge?: "todos";
  /** 未落页原因（渲染为 title 提示，§7.3 不隐藏只禁用） */
  disabledReason?: string;
}

export interface NavGroup {
  key: string;
  labelKey: string;
  items: readonly NavLeaf[];
}

export interface NavZone {
  key: ZoneKey;
  labelKey: string;
  /** 分区落点（顶栏点击导航目标） */
  landing: string;
  groups: readonly NavGroup[];
}

export const NAV_ZONES: readonly NavZone[] = [
  {
    key: "exec",
    labelKey: "nav.exec",
    landing: "/workbench/orders",
    groups: [
      {
        key: "workbench.wo",
        labelKey: "nav.group.workbench.wo",
        items: [
          {
            key: "workbench.todos",
            labelKey: "nav.item.workbench.todos",
            to: "/workbench/todos",
            badge: "todos",
          },
          {
            key: "workbench.orders",
            labelKey: "nav.item.workbench.orders",
            to: "/workbench/orders",
          },
          {
            key: "workbench.ordersNew",
            labelKey: "nav.item.workbench.ordersNew",
            to: "/workbench/orders/new",
          },
          {
            key: "workbench.drafts",
            labelKey: "nav.item.workbench.drafts",
            to: "/workbench/drafts",
          },
        ],
      },
      {
        key: "workbench.data",
        labelKey: "nav.group.workbench.data",
        items: [
          {
            key: "workbench.dataQuery",
            labelKey: "nav.item.workbench.dataQuery",
            to: "/workbench/data-query",
          },
        ],
      },
    ],
  },
  {
    key: "design",
    labelKey: "nav.design",
    landing: "/design/modeling",
    groups: [
      {
        key: "design.modeling",
        labelKey: "nav.group.design.modeling",
        items: [
          { key: "design.modeling", labelKey: "nav.item.design.modeling", to: "/design/modeling" },
        ],
      },
      {
        key: "design.form",
        labelKey: "nav.group.design.form",
        items: [
          { key: "design.forms", labelKey: "nav.item.design.forms", to: "/design/forms" },
          {
            key: "design.flowForms",
            labelKey: "nav.item.design.flowForms",
            to: "/design/flow-forms",
          },
        ],
      },
      {
        key: "design.data",
        labelKey: "nav.group.design.data",
        items: [{ key: "design.tables", labelKey: "nav.item.design.tables", to: "/design/tables" }],
      },
      {
        key: "design.flow",
        labelKey: "nav.group.design.flow",
        items: [
          {
            key: "design.processes",
            labelKey: "nav.item.design.processes",
            to: "/design/processes",
          },
        ],
      },
    ],
  },
  {
    key: "admin",
    labelKey: "nav.admin",
    landing: "/admin/dicts",
    groups: [
      {
        key: "admin.master",
        labelKey: "nav.group.admin.master",
        items: [
          { key: "admin.dicts", labelKey: "nav.item.admin.dicts", to: "/admin/dicts" },
          { key: "admin.woTypes", labelKey: "nav.item.admin.woTypes", to: "/admin/wo-types" },
          { key: "admin.widgets", labelKey: "nav.item.admin.widgets", to: "/admin/widgets" },
        ],
      },
      {
        key: "admin.org",
        labelKey: "nav.group.admin.org",
        items: [
          { key: "admin.org.units", labelKey: "nav.item.admin.org.units", to: "/admin/org/units" },
          { key: "admin.org.crews", labelKey: "nav.item.admin.org.crews", to: "/admin/org/crews" },
          {
            key: "admin.org.people",
            labelKey: "nav.item.admin.org.people",
            to: "/admin/org/people",
          },
          { key: "admin.org.roles", labelKey: "nav.item.admin.org.roles", to: "/admin/org/roles" },
          {
            key: "admin.org.proxies",
            labelKey: "nav.item.admin.org.proxies",
            to: "/admin/org/proxies",
          },
          {
            key: "admin.org.workload",
            labelKey: "nav.item.admin.org.workload",
            to: "/admin/org/workload",
          },
        ],
      },
      {
        key: "admin.sla",
        labelKey: "nav.group.admin.sla",
        items: [
          {
            key: "admin.sla.policies",
            labelKey: "nav.item.admin.sla.policies",
            to: "/admin/sla/policies",
          },
          {
            key: "admin.sla.escalations",
            labelKey: "nav.item.admin.sla.escalations",
            to: "/admin/sla/escalations",
          },
          {
            key: "admin.sla.executions",
            labelKey: "nav.item.admin.sla.executions",
            to: "/admin/sla/executions",
          },
          {
            key: "admin.sla.deadlines",
            labelKey: "nav.item.admin.sla.deadlines",
            to: "/admin/sla/deadlines",
          },
        ],
      },
      {
        key: "admin.dispatch",
        labelKey: "nav.group.admin.dispatch",
        items: [
          {
            key: "admin.dispatch.rules",
            labelKey: "nav.item.admin.dispatch.rules",
            to: "/admin/dispatch/rules",
          },
          {
            key: "admin.dispatch.dispatchers",
            labelKey: "nav.item.admin.dispatch.dispatchers",
            to: "/admin/dispatch/dispatchers",
          },
          {
            key: "admin.dispatch.decisions",
            labelKey: "nav.item.admin.dispatch.decisions",
            disabledReason: "决策台账随下批落页（路由布局方案 §10-7）",
          },
          {
            key: "admin.dispatch.regions",
            labelKey: "nav.item.admin.dispatch.regions",
            disabledReason: "区域与网格随下批落页（路由布局方案 §10-7）",
          },
        ],
      },
      {
        key: "admin.message",
        labelKey: "nav.group.admin.message",
        items: [
          {
            key: "admin.messages.rules",
            labelKey: "nav.item.admin.messages.rules",
            to: "/admin/messages/rules",
          },
          {
            key: "admin.messages.templates",
            labelKey: "nav.item.admin.messages.templates",
            to: "/admin/messages/templates",
          },
          {
            key: "admin.messages.channels",
            labelKey: "nav.item.admin.messages.channels",
            to: "/admin/messages/channels",
          },
          {
            key: "admin.messages.audit",
            labelKey: "nav.item.admin.messages.audit",
            to: "/admin/messages/audit",
          },
          {
            key: "admin.messages.stats",
            labelKey: "nav.item.admin.messages.stats",
            to: "/admin/messages/stats",
          },
          {
            key: "admin.messages.deadLetters",
            labelKey: "nav.item.admin.messages.deadLetters",
            to: "/admin/messages/dead-letters",
          },
        ],
      },
      {
        key: "admin.access",
        labelKey: "nav.group.admin.access",
        items: [
          {
            key: "admin.intake.credentials",
            labelKey: "nav.item.admin.intake.credentials",
            disabledReason: "接入凭证随下批落页（路由布局方案 §10-7）",
          },
          {
            key: "admin.audit.opLogs",
            labelKey: "nav.item.admin.audit.opLogs",
            to: "/admin/audit/op-logs",
          },
        ],
      },
    ],
  },
];

const ZONE_BY_NAV_PREFIX: Record<string, ZoneKey> = {
  workbench: "exec",
  design: "design",
  admin: "admin",
};

/** staticData.nav 前缀 → 分区键（workbench.* → exec 等；未知前缀回落 exec） */
export function zoneOfNav(nav: string): ZoneKey {
  const head = nav.split(".")[0] ?? "";
  return ZONE_BY_NAV_PREFIX[head] ?? "exec";
}

export function zoneByKey(key: ZoneKey): NavZone {
  return NAV_ZONES.find((z) => z.key === key) ?? NAV_ZONES[0]!;
}

/** 面包屑/标题解析：键 → 标签 i18n 键 + 可点击目标（导航项可点，分组不可点，分区回落点）。
 * 分区键接受分区键（exec/design/admin）或路由前缀（workbench/design/admin）双形态。 */
export function resolveCrumbKey(key: string): { labelKey: string; to?: string } {
  const zoneKey = key === "workbench" ? "exec" : key;
  for (const zone of NAV_ZONES) {
    if (zone.key === zoneKey) {
      return { labelKey: zone.labelKey, to: zone.landing };
    }
    for (const group of zone.groups) {
      if (group.key === key) {
        return { labelKey: group.labelKey };
      }
      for (const item of group.items) {
        if (item.key === key) {
          return { labelKey: item.labelKey, to: item.to };
        }
      }
    }
  }
  return { labelKey: key };
}

/** 待落页（下批）标记：导航清单测试与 SideNav 共用 */
export function isDeferredLeaf(leaf: NavLeaf): boolean {
  return leaf.to === undefined;
}
