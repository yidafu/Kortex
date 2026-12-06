/**
 * 定位（geo_point 可换绑组件，设备定位）：浏览器 geolocation 取 WGS84 坐标；
 * 只读/无值时展示当前坐标或未定位态。jsdom 等无 geolocation 环境按不支持收口。
 */

import * as stylex from "@stylexjs/stylex";
import { Button } from "@kortex/ui";
import { useState } from "react";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { locateByBrowser, parseGeoValue } from "./geo-value";
import { widgetStyles } from "./widget-layout";

export function GeolocationWidget(ctx: WidgetRenderContext) {
  const { field, disabled, readOnly, onChange, onBlur } = ctx;
  const geo = parseGeoValue(ctx.value);
  const [locating, setLocating] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const locate = () => {
    setLocating(true);
    setError(null);
    locateByBrowser()
      .then((value) => onChange(value))
      .catch((cause: unknown) => setError(String(cause instanceof Error ? cause.message : cause)))
      .finally(() => setLocating(false));
  };

  return (
    <div data-kx-widget="geolocation" onBlur={onBlur} {...stylex.props(widgetStyles.row)}>
      {geo === null ? (
        <span data-kx-geo="none">{message("formRuntime.geoNotLocated")}</span>
      ) : (
        <span data-kx-geo="current">
          {message("formRuntime.longitude")} {geo.lng} · {message("formRuntime.latitude")} {geo.lat}
          （{geo.crs}）
        </span>
      )}
      {!disabled && !readOnly && (
        <Button
          size="sm"
          disabled={locating}
          aria-label={message("formRuntime.geoBrowserLocate")}
          onClick={() => locate()}
        >
          {locating
            ? message("formRuntime.geoLocating")
            : message("formRuntime.geoCurrentLocation")}
        </Button>
      )}
      {geo !== null && !disabled && !readOnly && (
        <Button
          size="sm"
          aria-label={message("formRuntime.clearLocate", { label: field.label })}
          onClick={() => onChange(null)}
        >
          {message("formRuntime.clearLocate")}
        </Button>
      )}
      {error && (
        <span role="alert" data-kx-geo="error" {...stylex.props(widgetStyles.error)}>
          {error}
        </span>
      )}
    </div>
  );
}
