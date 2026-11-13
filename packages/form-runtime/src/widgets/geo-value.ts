/** geo_point 值纯辅助（map-picker / geolocation 共用；存储 = JSON 坐标 + 坐标系标识） */

import { message } from "../messages";

export interface GeoPointValue {
  lng: number;
  lat: number;
  crs: string;
}

/** 浏览器定位产出 WGS84 坐标（设备 GNSS 原始坐标系） */
export const BROWSER_GEO_CRS = "WGS84";

export function parseGeoValue(value: unknown): GeoPointValue | null {
  if (typeof value !== "object" || value === null) return null;
  const candidate = value as Record<string, unknown>;
  const lng = Number(candidate.lng);
  const lat = Number(candidate.lat);
  if (!Number.isFinite(lng) || !Number.isFinite(lat)) return null;
  return { lng, lat, crs: typeof candidate.crs === "string" ? candidate.crs : BROWSER_GEO_CRS };
}

/** 浏览器定位（回调形态包 Promise；jsdom 无 geolocation 时按拒绝收口） */
export function locateByBrowser(): Promise<GeoPointValue> {
  return new Promise((resolve, reject) => {
    const geo = globalThis.navigator?.geolocation;
    if (!geo) {
      reject(new Error(message("formRuntime.geoUnsupported")));
      return;
    }
    geo.getCurrentPosition(
      (position) =>
        resolve({
          lng: position.coords.longitude,
          lat: position.coords.latitude,
          crs: BROWSER_GEO_CRS,
        }),
      (error) => reject(new Error(error.message || message("formRuntime.geoLocateFailed"))),
      { enableHighAccuracy: true, timeout: 10_000 },
    );
  });
}
