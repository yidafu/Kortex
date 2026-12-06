/**
 * 地图选点（geo_point 默认组件）：基础形态 = 经纬度手输 + 坐标系标识
 * （地图底图由应用层经叠加注册表覆盖，FE §8.3——组件替换通道）。
 */

import * as stylex from "@stylexjs/stylex";
import { Input } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { parseGeoValue, type GeoPointValue } from "./geo-value";
import { widgetStyles } from "./widget-layout";

export function MapPickerWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const geo = parseGeoValue(value);

  const patch = (next: Partial<GeoPointValue>): void => {
    const base: GeoPointValue = geo ?? { lng: 0, lat: 0, crs: "WGS84" };
    onChange({ ...base, ...next });
  };

  return (
    <div data-kx-widget="map-picker" onBlur={onBlur} {...stylex.props(widgetStyles.row)}>
      <label {...stylex.props(widgetStyles.geoField)}>
        <span>{message("formRuntime.longitude")}</span>
        <Input
          type="number"
          step="0.000001"
          value={geo === null ? "" : String(geo.lng)}
          disabled={disabled}
          readOnly={readOnly}
          ariaLabel={message("formRuntime.longitudeAria", { label: field.label })}
          data-kx-geo="lng"
          width={160}
          onChange={(raw) => {
            if (raw === "") return;
            patch({ lng: Number(raw) });
          }}
        />
      </label>
      <label {...stylex.props(widgetStyles.geoField)}>
        <span>{message("formRuntime.latitude")}</span>
        <Input
          type="number"
          step="0.000001"
          value={geo === null ? "" : String(geo.lat)}
          disabled={disabled}
          readOnly={readOnly}
          ariaLabel={message("formRuntime.latitudeAria", { label: field.label })}
          data-kx-geo="lat"
          width={160}
          onChange={(raw) => {
            if (raw === "") return;
            patch({ lat: Number(raw) });
          }}
        />
      </label>
      <span data-kx-geo="crs">{geo?.crs ?? "WGS84"}</span>
    </div>
  );
}
