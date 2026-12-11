/**
 * 属性卡契约类型 + CardShell 卡壳（契约输出；权威
 *  property-card 行 + 类型契约）。
 *
 * onChange(patch) 键级 patch 唯一语义（终结原仓整字段替换 / 键级 patch / 混合三种
 * 语义分裂）：patch 可携顶层键（label / key / required / semanticRole…）与 fieldConfig
 * 键级片段；空值键剔除统一收口在 PropertyPanel（panel 内 merge + 四类空值剔除后回传
 * 整字段，卡内不自拼 fieldConfig 全量）。
 *
 * FormDesignContext = 受控注入口（包内组件零 HTTP 请求——数据经 apps 层 hook 装配）；
 * storage 卡三分段数据（表清单 / 列清单 / 相容矩阵 / 绑定清单）同经此注入，绑定态
 * 独立暂存、非 fieldConfig 通道。
 */

import * as stylex from "@stylexjs/stylex";
import { createContext, useContext, useId, type ComponentType, type ReactNode } from "react";
import type { DictBinding } from "../model/schema";
import type { FieldBinding } from "../model/binding";
import type { DataType, FormBlockDef, FormFieldDef, WidgetMeta } from "@kortex/form-runtime";
import { Button } from "@kortex/ui";
import { propertyCardStyles } from "../shared/styles";

/** 字典类型目录项（value = dictKey 落库值；label = 目录展示文案「名称（dictKey）」，宿主拼装） */
export interface DictKeyOption {
  value: string;
  label: string;
}

/** storage 卡选表段行（modeling.table 最小注册读面投影：seed 预置 + 注册中心 ACTIVE 表） */
export interface StorageTableEntry {
  tableName: string;
  /** ACTIVE 表结构版本号（列清单随该版本取——「绑定永不因表结构演进失效」） */
  schemaVersion: number;
  /** 首绑锁定 owner（缺省/null = 未绑定可认领；= 当前 formKey = 本族续用正常态；他族 = 禁选） */
  ownerFormKey?: string | null;
  /** 显示名（seed 预置表的业务名；缺省回显表名） */
  displayName?: string;
}

/** storage 卡绑定段列行（ACTIVE 表结构版本登记列投影——DDL 只增不删白名单保证稳定） */
export interface StorageColumnEntry {
  columnName: string;
  /** 具体 PG 类型文案（varchar(128) / bigint 等——列行呈现位） */
  pgType: string;
  /** 可空（登记列元数据呈现） */
  nullable: boolean;
}

/**
 * 设计器受控上下文（apps 层 useFormDesigner / 绑定 hook 装配后注入；包内零直接请求）。
 * 各字段供给语义见逐项 JSDoc。
 */
export interface FormDesignContext {
  /** 当前表单键（storage 卡共表守门判定基准——owner_form_key ≠ 当前键禁选） */
  formKey: string;
  /** widget 注册表元数据（form-meta 单源直读——widget 卡兼容集 + configSchema 动态段声明） */
  widgets: readonly WidgetMeta[];
  /** 全表字段清单（联动候选 / agg 目标 / compute 变量 / 键唯一域的取材面） */
  fields: readonly FormFieldDef[];
  /** 字典形态解析（dict 卡形态过滤 + widget 兼容集重滤；未供给时字典形态过滤降级为不过滤） */
  resolveDictStructure?: (dictKey: string) => DictBinding | undefined;
  /** 字典类型目录（dict 卡 dictKey 下拉选项；K2 无手输降级分支——未供给即空目录） */
  dictKeyOptions?: readonly DictKeyOption[];
  /**
   * 表注册清单（storage 卡选表段数据源：TableSeedCatalog 预置 + 注册中心 ACTIVE 表；
   * 未供给 / 空集时绑定编辑器呈现「暂无可绑定表」引导）。
   */
  tables?: readonly StorageTableEntry[];
  /**
   * 登记列清单读取（storage 卡绑定段列下拉数据源；apps 按 ACTIVE 结构版本经
   * CurrentSchemaReader 供给；表未注册返回空集）。
   */
  columnsOf?: (tableName: string) => readonly StorageColumnEntry[];
  /**
   * 类型相容判定（唯一出处 = modeling.table 相容矩阵——设计器不自写矩阵）：
   * 返回 null = 相容可选；返回文案 = 不相容禁用原因（tooltip 承载）。
   * 未供给时全部列按可选降级（后端绑定写入 422 校验兜底）。
   */
  columnCompatReason?: (dataType: DataType, pgType: string) => string | null;
  /**
   * 字段↔列绑定清单（kx_form_field_binding 前端投影——storage 卡回显 + 完备性求值输入；
   * 绑定态独立暂存、非 fieldConfig 通道）。容器声明行约定：subtable 容器 fieldKey 携
   * columnName = ""（表组拓扑声明位——契约联裁前提案形态，见 storage-card 待裁点）。
   */
  bindings?: readonly FieldBinding[];
  /** 绑定写通道（选表 / 选列 / 拓扑声明回传；apps 层暂存并入 meta-bar 保存编排 bindings PUT） */
  onBindingChange?: (bindings: FieldBinding[]) => void;
  /** 内容块目录（basic 卡跨列选项按块 columns 收窄；未供给 = 全部按单列处理） */
  blocks?: readonly FormBlockDef[];
  /**
   * 发布配置·SLA 策略选项（storage 卡发布配置段 slaKey 下拉数据源——GET /sla-policies
   * 管理页资产清单，宿主装配注入；未供给即空目录 + 引导注记）。
   */
  slaOptions?: readonly DictKeyOption[];
  /** 发布配置·升级链选项（escalationKey 下拉数据源——GET /escalation-policies 同上） */
  escalationOptions?: readonly DictKeyOption[];
  /**
   * 发布配置·审批模板选项（办结闸 approvalGates[COMPLETION].approvalKey 下拉数据源——
   * GET /process-definitions?status=PUBLISHED 同上；含停用/未发布排除由宿主过滤）
   */
  approvalTemplateOptions?: readonly DictKeyOption[];
  /**
   * 发布配置草稿（PublishConfigView 的 slaKey/escalationKey 声明位——发布时声明锁定，
   * C4 S2 并入：Check15 键存在性校验读本次声明值；apps 层暂存并入 publish 载荷，
   * 独立暂存非 fieldConfig 通道——bindings 同款）。null = 未绑定声明。
   */
  publishConfigDraft?: PublishConfigDraft;
  /** 发布配置写通道（下拉回传；apps 层暂存并在 publish 请求体下发声明） */
  onPublishConfigDraftChange?: (draft: PublishConfigDraft) => void;
}

/** 发布声明草稿（PublishConfigView 声明位——dataWrite 键组 / dataRead 键组 / approvalKey 由宿主
 * 从库现值透传，设计器不触碰非本批声明键；completionGateKey = approvalGates[COMPLETION]
 * 闸位声明（中后置审批闸）——发布时宿主重建 approvalGates 数组下发）*/
export interface PublishConfigDraft {
  slaKey: string | null;
  escalationKey: string | null;
  /** 办结闸（COMPLETION）审批模板键；null/"" = 未声明闸位（清空 = 剥除库现值 COMPLETION 项） */
  completionGateKey: string | null;
}

/** 属性卡统一契约：field = 当前编辑字段；onChange = 键级 patch 唯一语义 */
export interface PropertyCardProps {
  field: FormFieldDef;
  context: FormDesignContext;
  onChange: (patch: Partial<FormFieldDef>) => void;
}

/** 分节折叠通道（PropertyPanel 供给——折叠态唯一持有点）；null = 无供给即常开，
 * 独立卡渲染（卡级单测 / 旧用法）零改动 */
export interface SectionFoldChannel {
  isOpen: (key: string) => boolean;
  toggle: (key: string) => void;
}

const SectionFoldContext = createContext<SectionFoldChannel | null>(null);

/** 折叠态供给（PropertyPanel 挂载面唯一消费位；包外不暴露） */
export const SectionFoldProvider = SectionFoldContext.Provider;

/**
 * 卡壳：组容器 + 组标题（标题可省——多段卡自拼多组）+ 卡体行集。
 * 双形态（分节折叠）：带 sectionKey = 折叠头形态（button aria-expanded/aria-controls +
 * chevron + 折叠头摘要，body hidden——折叠不改变挂载矩阵，只改展开态；无供给通道即常开）；
 * 无 sectionKey = 原静态标题形态（既有测试与外部用法零改动）。
 * 摘要只在折叠态呈现（展开态内容自证）；summaryTone = danger 承载「未绑定」红字摘要。
 */
export function CardShell(props: {
  title?: ReactNode;
  children: ReactNode;
  /** 分节折叠键（分节目录 property/sections.ts 唯一出处——一卡多段用「.」复合键） */
  sectionKey?: string;
  /** 折叠头摘要（有配置的卡在折叠头自证——`2 条` / dictKey / 表.列；未供省略） */
  summary?: ReactNode;
  /** 摘要色调（danger = 未绑定红字——storage 卡） */
  summaryTone?: "muted" | "danger";
}): ReactNode {
  const fold = useContext(SectionFoldContext);
  const bodyId = useId();
  if (props.sectionKey === undefined) {
    return (
      <section {...stylex.props(propertyCardStyles.group)}>
        {props.title !== undefined && (
          <div {...stylex.props(propertyCardStyles.groupTitle)}>{props.title}</div>
        )}
        {props.children}
      </section>
    );
  }
  const open = fold === null ? true : fold.isOpen(props.sectionKey);
  return (
    <section {...stylex.props(propertyCardStyles.group, propertyCardStyles.section)}>
      <Button
        variant="ghost"
        aria-expanded={open}
        aria-controls={bodyId}
        onClick={() => fold?.toggle(props.sectionKey as string)}
        style={{
          justifyContent: "flex-start",
          minHeight: 32,
          paddingInline: 10,
          width: "100%",
        }}
      >
        <span aria-hidden="true" {...stylex.props(propertyCardStyles.sectionChevron)}>
          {open ? "▾" : "▸"}
        </span>
        {props.title !== undefined && (
          <span {...stylex.props(propertyCardStyles.sectionTitle)}>{props.title}</span>
        )}
        {!open && props.summary !== undefined && (
          <span
            {...stylex.props(
              propertyCardStyles.sectionSummary,
              props.summaryTone === "danger" && propertyCardStyles.sectionSummaryDanger,
            )}
          >
            {props.summary}
          </span>
        )}
      </Button>
      <div id={bodyId} hidden={!open} {...stylex.props(propertyCardStyles.sectionBody)}>
        {props.children}
      </div>
    </section>
  );
}

/** 卡内共享行（固定宽标签 + 控件位）；控件位不限宽缩小 */
export function CardRow(props: {
  label?: ReactNode;
  htmlFor?: string;
  children: ReactNode;
}): ReactNode {
  return (
    <label {...stylex.props(propertyCardStyles.row)} htmlFor={props.htmlFor}>
      {props.label !== undefined && (
        <span {...stylex.props(propertyCardStyles.label)}>{props.label}</span>
      )}
      {props.children}
    </label>
  );
}

/** 卡内提示行（muted 11px；tone = danger 时红） */
export function CardHint(props: { tone?: "muted" | "danger"; children: ReactNode }): ReactNode {
  return (
    <div
      {...stylex.props(propertyCardStyles.hint)}
      role={props.tone === "danger" ? "alert" : undefined}
    >
      {props.children}
    </div>
  );
}

/** 卡组件类型（注册表 component 位——新增卡零 panel 改动）*/
export type PropertyCardComponent = ComponentType<PropertyCardProps>;
