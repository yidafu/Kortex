-- V20: 存量 columnType 值域重写（枚举 wire 值口径修复配套；2026-11-16）
--
-- 背景：openapi/design.yaml 的 PgColumnType 是**全小写**调色板（varchar/text/int/decimal/…），但 kotlin-spring
-- 生成器只给枚举打 Jackson @JsonValue，而全仓 JSON 栈是 kotlinx.serialization（Jackson 已从 starter 排除）——
-- kotlinx 按**枚举常量名**落库/出线（VARCHAR），与契约背离，两个方向都错：入向（建表请求）反序列化抛错 →
-- 40001「请求体不可读：PgColumnType does not contain element with name 'varchar'」；出向（表详情/相容矩阵）
-- 前端按小写字面量比对全落空。
--
-- 修复（根因侧，不在本文件）：kortex-api 生成后统一给枚举补
-- @kotlinx.serialization.Serializable + 常量级 @SerialName(<@JsonValue 值>)（见该模块 build.gradle.kts
-- annotateEnumWireValues），wire 值回到契约口径。
--
-- 本迁移：修复前落库的行仍是旧口径（大写常量名），修复后解析即抛——一次性重写为契约小写值。
-- 涉及三处 jsonb 载体：kx_table_registry.structure_def / kx_schema_version.structure_snapshot /
-- kx_schema_change.change_spec（CREATE_TABLE.columns[]、ADD_COLUMN.column、ALTER_COL_TYPE.from|to 全覆盖）。
--
-- 重写手段 = jsonb **文本**形态的键值对替换，依据两条 PG 事实（可靠性来源，不是拍脑袋）：
--   ① jsonb 文本输出恒定形态 `"columnType": "VALUE"`（键后单空格分隔）；
--   ② 字符串内部的双引号一律转义为 \"——故 `"columnType": "VARCHAR"` 这个字面模式**只可能**是真实键值对，
--      不会误伤 comment / ext_json 等文本值里出现的同名单词。
-- 只命中 11 值调色板白名单；幂等（改后小写值不再命中）——重跑无副作用。
-- 回滚：值域大小写一一对应且不丢信息，如需回滚按同法反向替换（本仓「迁移只增不改」，故不写回滚脚本）。

DO $$
DECLARE
    palette CONSTANT TEXT[] := ARRAY['VARCHAR','TEXT','SMALLINT','INT','BIGINT','DECIMAL','BOOLEAN','DATE','TIMESTAMP','TIMESTAMPTZ','JSONB'];
    legacy  TEXT;
BEGIN
    FOREACH legacy IN ARRAY palette
    LOOP
        UPDATE kx_table_registry
           SET structure_def = replace(
                   structure_def::text,
                   '"columnType": "' || legacy || '"',
                   '"columnType": "' || lower(legacy) || '"'
               )::jsonb
         WHERE structure_def::text LIKE '%"columnType": "' || legacy || '"%';

        UPDATE kx_schema_version
           SET structure_snapshot = replace(
                   structure_snapshot::text,
                   '"columnType": "' || legacy || '"',
                   '"columnType": "' || lower(legacy) || '"'
               )::jsonb
         WHERE structure_snapshot::text LIKE '%"columnType": "' || legacy || '"%';

        UPDATE kx_schema_change
           SET change_spec = replace(
                   change_spec::text,
                   '"columnType": "' || legacy || '"',
                   '"columnType": "' || lower(legacy) || '"'
               )::jsonb
         WHERE change_spec::text LIKE '%"columnType": "' || legacy || '"%';
    END LOOP;
END $$;
