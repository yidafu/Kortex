/** kortex 扩展元素的最小结构面（moddle 实例的鸭子类型读取，避免依赖未定稿的生成类型） */
export interface KortexExtensionElement {
  $type: string;
  [key: string]: unknown;
}

export interface KortexBusinessObject {
  extensionElements?: { values?: readonly unknown[] } | undefined;
}

/** 读取元素上全部 kortex: 扩展元素（编译器白名单族），供属性面板/副标题消费 */
export function readKortexExtensions(
  businessObject: KortexBusinessObject | null | undefined,
): KortexExtensionElement[] {
  const values = businessObject?.extensionElements?.values ?? [];
  return values.filter(
    (value): value is KortexExtensionElement =>
      value !== null &&
      typeof value === "object" &&
      typeof (value as { $type?: unknown }).$type === "string" &&
      (value as { $type: string }).$type.startsWith("kortex:"),
  );
}

/** 按 $type 精确读取单个扩展元素（如 "kortex:FormBinding"），不存在返回 undefined */
export function readKortexExtension(
  businessObject: KortexBusinessObject | null | undefined,
  type: string,
): KortexExtensionElement | undefined {
  return readKortexExtensions(businessObject).find((value) => value.$type === type);
}
