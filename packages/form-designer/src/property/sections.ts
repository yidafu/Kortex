/**
 * 属性面板分节目录（表单设计器核心设计 §2-10 面板三段 + 分节折叠——折叠键 / 默认展开集 /
 * 持久化键三件事唯一出处）。折叠不改变挂载矩阵（哪些卡出现仍由 CARD_REGISTRY mount 决定），
 * 只改变展开态；有配置的卡在折叠头自证摘要（CardShell summary）——避免「配置被藏起来导致
 * 发布校验失败却找不到」。持久化 = localStorage 单版本键，toggle 事件回调内写（不用 effect，
 * §2-9 处置）；损坏档静默回默认。
 */

/** 分节元数据（key = CardShell sectionKey / 折叠态 Record 键；「.」复合键承载一卡多段） */
export interface PropertySectionMeta {
  key: string;
  title: string;
  defaultOpen: boolean;
}

/** 13 分节（顺序即面板序；标题由卡侧 CardShell title 自带——此处 title 供目录型消费位） */
export const PROPERTY_SECTIONS: readonly PropertySectionMeta[] = [
  { key: "basic", title: "基本信息", defaultOpen: true },
  { key: "widget", title: "组件", defaultOpen: true },
  { key: "dict", title: "字典", defaultOpen: false },
  { key: "default", title: "默认值", defaultOpen: false },
  { key: "storage", title: "数据绑定", defaultOpen: true },
  { key: "options", title: "静态选项", defaultOpen: false },
  { key: "validation", title: "校验规则", defaultOpen: false },
  { key: "linkage", title: "联动", defaultOpen: false },
  { key: "compute", title: "计算", defaultOpen: false },
  { key: "agg", title: "汇总", defaultOpen: false },
  { key: "semantic.role", title: "业务语义", defaultOpen: false },
  { key: "semantic.sensitive", title: "敏感级", defaultOpen: false },
  { key: "config", title: "组件配置", defaultOpen: false },
];

/** 默认展开集（基本信息 / 组件 / 数据绑定三节常开——编辑主链；余节折叠头摘要自证） */
export const PROPERTY_SECTION_DEFAULT_OPEN: readonly string[] = PROPERTY_SECTIONS.filter(
  (section) => section.defaultOpen,
).map((section) => section.key);

export const PROPERTY_SECTIONS_STORAGE_KEY = "kortex.form-designer.prop-sections.v1";

const KNOWN_KEYS = new Set(PROPERTY_SECTIONS.map((section) => section.key));

/** 默认展开态（纯计算——损坏恢复 / 单测锚共用） */
export function defaultSectionFolds(): Record<string, boolean> {
  const folds: Record<string, boolean> = {};
  for (const section of PROPERTY_SECTIONS) folds[section.key] = section.defaultOpen;
  return folds;
}

/** 折叠态装载：默认集 merge 持久档；损坏 / 非对象 / 含未知键条目逐条忽略（部分保留合法项） */
export function loadSectionFolds(storage: Storage | undefined): Record<string, boolean> {
  const folds = defaultSectionFolds();
  if (storage === undefined) return folds;
  try {
    const raw = storage.getItem(PROPERTY_SECTIONS_STORAGE_KEY);
    if (raw === null) return folds;
    const parsed: unknown = JSON.parse(raw);
    if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) return folds;
    for (const [key, value] of Object.entries(parsed as Record<string, unknown>)) {
      if (KNOWN_KEYS.has(key) && typeof value === "boolean") folds[key] = value;
    }
  } catch {
    // 损坏档回默认（JSON.parse 抛错 / localStorage 访问被拒）——折叠记忆退化为会话态
  }
  return folds;
}

/** 折叠态持久化（事件回调内写；配额满 / 隐私模式 / 无 localStorage 容忍不抛） */
export function persistSectionFolds(
  folds: Record<string, boolean>,
  storage: Storage | undefined,
): void {
  if (storage === undefined) return;
  try {
    storage.setItem(PROPERTY_SECTIONS_STORAGE_KEY, JSON.stringify(folds));
  } catch {
    // 容忍：配额满 / 隐私模式——记忆失效不影响面板行为
  }
}

/** 宿主 localStorage 安全取用（SSR / 隐私模式 undefined——折叠记忆降级为会话态） */
export function safeStorage(): Storage | undefined {
  try {
    return typeof window === "undefined" ? undefined : window.localStorage;
  } catch {
    return undefined;
  }
}
