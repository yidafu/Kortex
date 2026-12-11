import type Modeler from "bpmn-js/lib/Modeler";

/**
 * 标准 BPMN 图元属性读写助手（name / documentation）——非 kortex 扩展族。
 *
 * name 是 bpmn:BaseElement@name（画布标签与节点大纲的显示源）；documentation 是
 * bpmn:BaseElement/documentation（标准文档字段，编译器不读、引擎不执行）。两者都走
 * modeling 命令栈（可撤销 + 标脏），与 kortex 扩展写入助手同一条写通道：
 * - name 用 updateProperties（简单属性，UpdatePropertiesHandler 直写 businessObject）；
 * - documentation 是 containment 子元素，用 updateModdleProperties（在既有 bpmn:Documentation
 *   上改 text，缺失时新建；清空时整段摘除，不留下空元素）。
 */

/** bpmn:Documentation 最小面（正文 = text） */
export interface BasicDocumentation {
  $type?: string;
  text?: string;
}

/** 图元 businessObject 最小面（扩展容器 + 标准 name / documentation） */
export interface BasicBusinessObject {
  $type: string;
  id?: string;
  name?: string;
  documentation?: readonly BasicDocumentation[];
  extensionElements?: { values?: readonly unknown[] } | undefined;
}

/** 图元最小面（shape / connection / process root 共用） */
export interface BasicElementLike {
  businessObject: BasicBusinessObject;
}

interface Modeling {
  updateProperties(element: unknown, properties: Record<string, unknown>): void;
  updateModdleProperties(
    element: unknown,
    moddleElement: unknown,
    properties: Record<string, unknown>,
  ): void;
}

interface ModdleFactory {
  create(typeName: string, attrs?: Record<string, unknown>): BasicDocumentation;
}

/** 图元名（未命名 = 空串；画布标签与节点大纲的显示源） */
export function readElementName(businessObject: BasicBusinessObject): string {
  return businessObject.name ?? "";
}

/** 图元 id（只读展示位；节点键 / 流程键的绑定锚） */
export function readElementId(businessObject: BasicBusinessObject): string {
  return businessObject.id ?? "";
}

/** 文档正文（无 documentation = 空串；只取首段，多段文档不在画布编辑面） */
export function readElementDocumentation(businessObject: BasicBusinessObject): string {
  return businessObject.documentation?.[0]?.text ?? "";
}

/** 写图元名（空串 = 摘除 name 属性，不留 name="" 的脏 XML） */
export function writeElementName(modeler: Modeler, element: unknown, name: string): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  const trimmed = name.trim();
  modeling.updateProperties(element, { name: trimmed === "" ? undefined : trimmed });
}

/** 写文档正文（空串 = 摘除 documentation；非空 = 改首段 / 新建首段） */
export function writeElementDocumentation(modeler: Modeler, element: unknown, text: string): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  const businessObject = (element as BasicElementLike).businessObject;
  const trimmed = text.trim();
  const existing = businessObject.documentation?.[0];
  if (trimmed === "") {
    if (existing !== undefined) {
      modeling.updateModdleProperties(element, businessObject, { documentation: undefined });
    }
    return;
  }
  if (existing !== undefined) {
    modeling.updateModdleProperties(element, existing, { text: trimmed });
    return;
  }
  const moddle = modeler.get<ModdleFactory>("moddle", true);
  modeling.updateModdleProperties(element, businessObject, {
    documentation: [moddle.create("bpmn:Documentation", { text: trimmed })],
  });
}
