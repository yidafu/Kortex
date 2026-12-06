/**
 * 人员选择（person/person_multi 默认组件）：pickerOptions.person 供给 TreePanel
 * （扁平目录组树）；端口未注入时按不透明业务键直填降级（D13 单门）。
 */

import * as stylex from "@stylexjs/stylex";
import { Input } from "@kortex/ui";
import type { PickerKind, WidgetRenderContext } from "../contract/widget-contract";
import { displayLabelOf, selectedCodes, toggleInCodes } from "./shared";
import { TreePanel } from "./tree-panel";
import { OpaqueKeyInput, OpaqueKeyMultiInput } from "./opaque-key";
import { widgetStyles } from "./widget-layout";

export function personPickerOf(kind: PickerKind) {
  return function PersonPickerWidget(ctx: WidgetRenderContext) {
    const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
    const options = ctx.pickerOptions?.[kind];
    if (!options) {
      return ctx.field.dataType === "person_multi" || ctx.field.dataType === "org_multi" ? (
        <OpaqueKeyMultiInput {...ctx} />
      ) : (
        <OpaqueKeyInput {...ctx} />
      );
    }
    const multiple = field.dataType === "person_multi" || field.dataType === "org_multi";

    if (multiple) {
      const selected = selectedCodes(value);
      return (
        <div data-kx-widget="person-picker" onBlur={onBlur}>
          <TreePanel
            options={options}
            multiple
            allowNonLeaf={false}
            selected={selected}
            onToggle={(code, checked) => onChange(toggleInCodes(selected, code, checked))}
            disabled={disabled}
            readOnly={readOnly}
          />
        </div>
      );
    }
    const current = value === null || value === undefined ? "" : String(value);
    return (
      <div data-kx-widget="person-picker" onBlur={onBlur} {...stylex.props(widgetStyles.column)}>
        <Input
          readOnly
          ariaLabel={field.label}
          value={displayLabelOf(options, current) ?? current}
          data-kx-selected=""
        />
        <TreePanel
          options={options}
          multiple={false}
          allowNonLeaf={false}
          selected={current === "" ? [] : [current]}
          onToggle={(code, checked) => onChange(checked ? code : null)}
          disabled={disabled}
          readOnly={readOnly}
        />
      </div>
    );
  };
}

export const PersonPickerWidget = personPickerOf("person");
