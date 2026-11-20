// 线格式类型别名（照 pages/admin/meta/api-types 口径——直接投影 gen/design.d.ts schemas，
// 契约唯一来源 = openapi/design.yaml /form-widgets 段 + components.schemas.FormWidget*）。
export type FormWidget = import("@kortex/api-client").components["schemas"]["FormWidget"];
export type FormWidgetPage = import("@kortex/api-client").components["schemas"]["FormWidgetPage"];
export type FormWidgetDetail =
  import("@kortex/api-client").components["schemas"]["FormWidgetDetail"];
export type FormWidgetRegister =
  import("@kortex/api-client").components["schemas"]["FormWidgetRegister"];
export type FormWidgetUpdate =
  import("@kortex/api-client").components["schemas"]["FormWidgetUpdate"];
export type WidgetReference = import("@kortex/api-client").components["schemas"]["WidgetReference"];
export type StatusChangeRequest =
  import("@kortex/api-client").components["schemas"]["StatusChangeRequest"];
