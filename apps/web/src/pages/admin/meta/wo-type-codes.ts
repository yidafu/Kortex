// 工单类型页共享纯函数：编码规则（三级树编码即路径——表单域核心设计 §5.3）。
// 与后端 WoTypeCodes（kortex-design wotype/core/WoTypeCodes.kt）同构：段值 01–99、00 仅父级占位。

export const LEVEL1_PATTERN = /^(0[1-9]|[1-9]\d)0000$/;
export const LEVEL2_PATTERN = /^(0[1-9]|[1-9]\d)(0[1-9]|[1-9]\d)00$/;
export const LEVEL3_PATTERN = /^(0[1-9]|[1-9]\d)(0[1-9]|[1-9]\d)(0[1-9]|[1-9]\d)$/;
/** 前缀 4 位大写字母开头可含数字（保留字 KX/SYS/TEST 后端拒——42236 同段） */
export const PREFIX_PATTERN = /^[A-Z][A-Z0-9]{3}$/;
export const PREFIX_RESERVED = ["KX", "SYS", "TEST"];

/** 父码推导（与后端 WoTypeCodes.parentOf 同构）：一级空、二级 AA0000、三级 AABB00 */
export function parentOf(typeCode: string): string {
  if (!/^\d{6}$/.test(typeCode)) return "";
  if (typeCode.endsWith("0000")) return "";
  if (typeCode.endsWith("00")) return `${typeCode.slice(0, 2)}0000`;
  return `${typeCode.slice(0, 4)}00`;
}

/** 编码 → 层级（0 = 形态非法；与后端 levelOf 同构，三级→二级→一级匹配序） */
export function levelOf(typeCode: string): 0 | 1 | 2 | 3 {
  if (LEVEL3_PATTERN.test(typeCode)) return 3;
  if (LEVEL2_PATTERN.test(typeCode)) return 2;
  if (LEVEL1_PATTERN.test(typeCode)) return 1;
  return 0;
}

/** 前缀前端预检（同构后端 validatePrefix 形态面；唯一性交后端 42236） */
export function prefixFormError(prefix: string, level: 1 | 2 | 3): string | null {
  if (level === 1) return prefix !== "" ? "level1HasPrefix" : null;
  if (!PREFIX_PATTERN.test(prefix)) return "prefixInvalid";
  if (PREFIX_RESERVED.includes(prefix)) return "prefixReserved";
  return null;
}
