/**
 * 内置 widget 映射表：与 kx_form_widget BUILTIN seed（kortex-design WidgetSeedCatalog
 * 24 键）一一同构——矩阵内每个组件键都有本包真实现（@kortex/ui 基线组件形态）；选项供给类
 * （person/org/region）在 PickerOptionsPort 未注入时组件内部按不透明键直填降级
 * （D13 单门），map-picker 基础形态为经纬度手输（地图底图由应用层经叠加注册表覆盖）。
 */

import type { WidgetRegistry } from "../contract/widget-contract";
import { SubtableWidget } from "../subtable/subtable";
import { InputWidget } from "../widgets/input";
import { TextareaWidget } from "../widgets/textarea";
import { NumberWidget } from "../widgets/number";
import { AmountWidget } from "../widgets/amount";
import { AddressInputWidget } from "../widgets/address-input";
import { PersonPickerWidget } from "../widgets/person-picker";
import { OrgPickerWidget } from "../widgets/org-picker";
import { RegionCascaderWidget } from "../widgets/region-cascader";
import { MapPickerWidget } from "../widgets/map-picker";
import { GeolocationWidget } from "../widgets/geolocation";
import { SwitchWidget } from "../widgets/switch";
import { SelectWidget } from "../widgets/select";
import { TreeSelectWidget } from "../widgets/tree-select";
import { CascadeSelectWidget } from "../widgets/cascade-select";
import { RadioGroupWidget } from "../widgets/radio-group";
import { RadioButtonWidget } from "../widgets/radio-button";
import { MultiSelectWidget } from "../widgets/multi-select";
import { MultiTreeSelectWidget } from "../widgets/multi-tree-select";
import { CheckboxGroupWidget } from "../widgets/checkbox-group";
import { DateWidget } from "../widgets/date";
import { DateTimeWidget } from "../widgets/datetime";
import { UploaderWidget } from "../widgets/uploader";
import { RichEditorWidget } from "../widgets/rich-editor";

/** 终端兜底组件键（降级链终点；静态常驻，离线不白屏） */
export const TERMINAL_WIDGET = "input";

/** BUILTIN 组件映射（seed 目录 24 键，含 radio-button/geolocation 可换绑项） */
export const BUILTIN_WIDGETS: WidgetRegistry = {
  input: InputWidget,
  textarea: TextareaWidget,
  "number-input": NumberWidget,
  "amount-input": AmountWidget,
  "address-input": AddressInputWidget,
  "person-picker": PersonPickerWidget,
  "org-picker": OrgPickerWidget,
  "region-cascader": RegionCascaderWidget,
  "map-picker": MapPickerWidget,
  geolocation: GeolocationWidget,
  switch: SwitchWidget,
  select: SelectWidget,
  "tree-select": TreeSelectWidget,
  "cascade-select": CascadeSelectWidget,
  "radio-group": RadioGroupWidget,
  "radio-button": RadioButtonWidget,
  "multi-select": MultiSelectWidget,
  "multi-tree-select": MultiTreeSelectWidget,
  "checkbox-group": CheckboxGroupWidget,
  "date-picker": DateWidget,
  "datetime-picker": DateTimeWidget,
  uploader: UploaderWidget,
  "rich-editor": RichEditorWidget,
};

/** 内置注册表 = 内置映射表 + 子表编辑器（subtable 承载） */
export const builtinRegistry: WidgetRegistry = {
  ...BUILTIN_WIDGETS,
  "table-editor": SubtableWidget,
};
