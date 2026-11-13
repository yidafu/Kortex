// 左右分栏受控联动枢纽（§2-10-1：selectedPath/addTarget 态 + 增删移编排——全部经 model/ 基元
// 产出新树 → onChange 单写点；添加落点三态 undefined 关 / null 主表根 / FieldPath 容器）。
import {
  AddFieldDialog,
  FieldListCard,
  PropertyPanel,
  addBlock,
  adjustAfterMove,
  adjustAfterRemove,
  appendAt,
  moveAt,
  moveFieldToBlock,
  removeAt,
  removeBlock,
  renameBlock,
  reorderBlocks,
  siblingsOf,
  updateAt,
  type FieldPath,
  type FormDesignContext,
} from "@kortex/form-designer";
import type { DefaultWidgetMap, FormDesignSchema, FormFieldDef } from "@kortex/form-runtime";
import { useState, type ReactNode } from "react";
import { Split } from "@kortex/ui";

export interface ModelingSplitProps {
  schema: FormDesignSchema;
  context: FormDesignContext;
  onChange: (next: FormDesignSchema) => void;
  /** 右栏附加卡（语义标记/就绪/定稿）——apps 页组装 */
  asideCards?: ReactNode;
  /** form-meta 默认组件映射（AddFieldDialog 预生成键——apps 自 form-meta 装配） */
  defaultWidgets?: DefaultWidgetMap;
  /** 绑定列 PG 类型文案读取（FieldListCard 绑定列投影；apps 自 tables 列清单装配） */
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
}

export function ModelingSplit({
  schema,
  context,
  onChange,
  asideCards,
  defaultWidgets,
  columnTypeOf,
}: ModelingSplitProps) {
  const [selectedPath, setSelectedPath] = useState<FieldPath | null>(null);
  const [addTarget, setAddTarget] = useState<FieldPath | null | undefined>(undefined);
  /** 添加落点默认归属块（FieldListCard 节头添加入口回传——非法值弹框内回落必选） */
  const [addBlockKey, setAddBlockKey] = useState<string | null>(null);
  const fields = schema.fields;
  const blocks = schema.blocks ?? [];
  const replace = (nextFields: readonly FormFieldDef[]) =>
    onChange({ ...schema, fields: [...nextFields] });
  const replaceBlocks = (nextBlocks: typeof blocks) => onChange({ ...schema, blocks: nextBlocks });
  const selected = selectedPath !== null ? findAt(fields, selectedPath) : undefined;

  return (
    <>
      <Split
        asideWidth={296}
        aside={
          <div style={{ display: "flex", flexDirection: "column", gap: 12, minWidth: 0 }}>
            <PropertyPanel
              field={selected}
              context={context}
              onChange={(next) => {
                if (selectedPath === null) return;
                replace(updateAt(fields, selectedPath, next));
              }}
            />
            {asideCards}
          </div>
        }
        main={
          <FieldListCard
            fields={fields}
            selectedPath={selectedPath}
            bindings={context.bindings}
            columnTypeOf={columnTypeOf}
            blocks={schema.blocks}
            onSelect={setSelectedPath}
            onAdd={(parentPath, blockKey) => {
              setAddTarget(parentPath);
              setAddBlockKey(blockKey ?? null);
            }}
            onMove={(path, direction) => {
              replace(moveAt(fields, path, direction));
              setSelectedPath((prev) => adjustAfterMove(prev, path, direction));
            }}
            onRemove={(path) => {
              replace(removeAt(fields, path));
              setSelectedPath((prev) => adjustAfterRemove(prev, path));
            }}
            onFieldAssign={(path, blockKey) => {
              replace(moveFieldToBlock(fields, path, blockKey));
            }}
            onBlockCreate={(title) => {
              replaceBlocks(addBlock(blocks, title));
            }}
            onBlockRename={(blockKey, title) => {
              replaceBlocks(renameBlock(blocks, blockKey, title));
            }}
            onBlockRemove={(blockKey) => {
              replaceBlocks(removeBlock(blocks, blockKey, fields));
            }}
            onBlockMove={(blockKey, direction) => {
              replaceBlocks(reorderBlocks(blocks, blockKey, direction));
            }}
          />
        }
      />
      <AddFieldDialog
        open={addTarget !== undefined}
        parentPath={addTarget ?? null}
        fields={fields}
        widgets={context.widgets}
        defaultWidgets={defaultWidgets}
        resolveDictStructure={context.resolveDictStructure}
        dictKeyOptions={context.dictKeyOptions}
        blocks={schema.blocks}
        defaultBlockKey={addBlockKey}
        onClose={() => {
          setAddTarget(undefined);
        }}
        onCreated={(field) => {
          const at = addTarget ?? null;
          replace(appendAt(fields, at, field));
          const siblings = at === null ? fields : siblingsOf(fields, at);
          setSelectedPath([...(at ?? []), siblings.length]);
          setAddTarget(undefined);
        }}
      />
    </>
  );
}

function findAt(fields: readonly FormFieldDef[], path: FieldPath): FormFieldDef | undefined {
  const head = path[0];
  const rest = path.slice(1);
  if (head === undefined) return undefined;
  const field = fields[head];
  if (field === undefined) return undefined;
  if (rest.length === 0) return field;
  return findAt(field.children ?? [], rest);
}
