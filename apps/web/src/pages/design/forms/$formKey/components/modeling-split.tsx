// 三栏受控联动枢纽（P3 设计器原型——模板 D：左 216 组件面板 + 中 1fr 画布 +
// 右 296 属性轨；：selectedPath/addTarget 态 + 增删移编排——全部经 model/ 基元产出新树
// → onChange 单写点；添加落点三态 undefined 关 / null 主表根 / FieldPath 容器）。
// 左栏 WidgetPanel（form-meta 注册表驱动）：点击组件项 = 与 AddFieldDialog 同一添加回调链
// （createField 编排 → appendAt 主表根尾 → 选中新建行）；面板可折叠 = 完全收起（工具条切换钮）。
import {
  AddFieldDialog,
  FieldListCard,
  PropertyPanel,
  WidgetPanel,
  addBlock,
  adjustAfterMove,
  adjustAfterRemove,
  appendAt,
  createField,
  moveAt,
  clampFieldSpans,
  moveFieldToBlock,
  removeAt,
  removeBlock,
  renameBlock,
  reorderBlocks,
  setBlockColumns,
  siblingsOf,
  updateAt,
  type FieldPath,
  type FormDesignContext,
} from "@kortex/form-designer";
import type {
  DefaultWidgetMap,
  FormDesignSchema,
  FormFieldDef,
  WidgetMeta,
} from "@kortex/form-runtime";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import { Split } from "@kortex/ui";

const styles = stylex.create({
  /* 左栏满高内滚：组件面板长清单在栏内滚——页面级不出滚动条 */
  panelScroll: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    minHeight: 0,
    minWidth: 0,
    overflowY: "auto",
    overscrollBehavior: "contain",
  },
});

export interface ModelingSplitProps {
  schema: FormDesignSchema;
  context: FormDesignContext;
  onChange: (next: FormDesignSchema) => void;
  /** 属性轨 footer（状态条——语义标记/定稿/就绪三卡收进可展开条；面板三段第三段）*/
  railFooter?: ReactNode;
  /** form-meta 默认组件映射（AddFieldDialog / WidgetPanel 预生成键——apps 自 form-meta 装配） */
  defaultWidgets?: DefaultWidgetMap;
  /** 绑定列 PG 类型文案读取（FieldListCard 绑定列投影；apps 自 tables 列清单装配） */
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
  /** 左栏组件面板折叠态（完全收起；切换钮在工具条 DesignerMetaBar——状态由页面持有） */
  widgetPanelCollapsed?: boolean;
  /** 字段定位请求（发布 issue / 保存 42201 点击 → 按 key 选中画布行；token 递增去重） */
  locateRequest?: { fieldKey: string; token: number } | null;
}

export function ModelingSplit({
  schema,
  context,
  onChange,
  railFooter,
  defaultWidgets,
  columnTypeOf,
  widgetPanelCollapsed = false,
  locateRequest = null,
}: ModelingSplitProps) {
  const [selectedPath, setSelectedPath] = useState<FieldPath | null>(null);
  const [addTarget, setAddTarget] = useState<FieldPath | null | undefined>(undefined);
  // 外部定位请求（issue 深链）：渲染期幂等守卫——token 变化才解析路径并选中，
  // 与「adjusting state when props change」同口径（零 effect setState）。
  const [seenLocateToken, setSeenLocateToken] = useState(0);
  if (locateRequest !== null && locateRequest.token !== seenLocateToken) {
    setSeenLocateToken(locateRequest.token);
    const path = pathOfKey(schema.fields, locateRequest.fieldKey);
    if (path !== null) setSelectedPath(path);
  }
  /** 添加落点默认归属块（FieldListCard 节头添加入口回传——非法值弹框内回落必选） */
  const [addBlockKey, setAddBlockKey] = useState<string | null>(null);
  const fields = schema.fields;
  const blocks = schema.blocks ?? [];
  const replace = (nextFields: readonly FormFieldDef[]) =>
    onChange({ ...schema, fields: [...nextFields] });
  const replaceBlocks = (nextBlocks: typeof blocks) => onChange({ ...schema, blocks: nextBlocks });
  const selected = selectedPath !== null ? findAt(fields, selectedPath) : undefined;

  // 组件面板点击添加（模板 D 左栏）：以该 widget 兼容首个 dataType 在主表根尾新增字段。
  // 归属块随 AddFieldDialog 同规则（R13：blocks 非空时主表根级必属——默认取排序首位块，
  // 发布校验 Check13 为权威闸）；停用条目由宿主过滤（面板数据源契约）。
  const addWidgetField = (widget: WidgetMeta): void => {
    const dataType = widget.dataTypes[0];
    if (dataType === undefined) return;
    const defaultBlockKey =
      blocks.length > 0
        ? ([...blocks].sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0))[0]?.blockKey ?? null)
        : null;
    const field = createField({
      dataType,
      widget: widget.widgetKey,
      fields: siblingsOf(fields, null),
      defaultWidgets,
      ...(defaultBlockKey !== null ? { group: defaultBlockKey } : {}),
    });
    replace(appendAt(fields, null, field));
    setSelectedPath([fields.length]);
  };

  const widgetPanel = (
    <div {...stylex.props(styles.panelScroll)}>
      <WidgetPanel
        widgets={context.widgets.filter((widget) => widget.status === "ENABLED")}
        onAddWidget={addWidgetField}
      />
    </div>
  );

  return (
    <>
      {/* 外层 Split = P3 左栏（组件面板）；内层 Split = 中栏画布 + 右栏属性轨。
          两层均 fill 满高——高度链自页面 body 传导至两栏各自内滚 */}
      <Split
        fill
        asideSide="left"
        asideWidth={216}
        asideCollapsed={widgetPanelCollapsed}
        aside={widgetPanel}
        main={
          <Split
            fill
            asideWidth={296}
            aside={
              /* 属性轨满高：height:100% 承 Split asideFill；PropertyPanel
                 flex:1 三段自洽，railFooter（状态条）flex-shrink:0 沉底 */
              <div
                style={{
                  display: "flex",
                  flexDirection: "column",
                  gap: 12,
                  height: "100%",
                  minHeight: 0,
                  minWidth: 0,
                }}
              >
                <PropertyPanel
                  field={selected}
                  context={context}
                  onChange={(next) => {
                    if (selectedPath === null) return;
                    replace(updateAt(fields, selectedPath, next));
                  }}
                />
                {railFooter}
              </div>
            }
            main={
              /* 画布独立滚（T0.3）：字段清单整体在栏内滚——页面级不出滚动条（卡头 sticky 随 P2） */
              <div
                style={{
                  display: "flex",
                  flex: "1 1 0%",
                  flexDirection: "column",
                  minHeight: 0,
                  overflowY: "auto",
                  overscrollBehavior: "contain",
                }}
              >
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
                    // 改归属后按目标块列数收窄 span（跨列不得超出新块）
                    replace(clampFieldSpans(moveFieldToBlock(fields, path, blockKey), blocks));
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
                  onBlockColumns={(blockKey, columns) => {
                    const nextBlocks = setBlockColumns(blocks, blockKey, columns);
                    onChange({
                      ...schema,
                      blocks: nextBlocks,
                      fields: clampFieldSpans(fields, nextBlocks),
                    });
                  }}
                />
              </div>
            }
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

/** 字段键 → 索引路径（issue 深链定位；同层同名键服务端已禁止，首命中即权威） */
function pathOfKey(
  fields: readonly FormFieldDef[],
  key: string,
  prefix: readonly number[] = [],
): FieldPath | null {
  for (let index = 0; index < fields.length; index += 1) {
    const field = fields[index];
    if (field === undefined) continue;
    const path: FieldPath = [...prefix, index];
    if (field.key === key) return path;
    const nested = pathOfKey(field.children ?? [], key, path);
    if (nested !== null) return nested;
  }
  return null;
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
