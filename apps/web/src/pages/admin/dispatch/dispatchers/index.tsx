// 分派器目录页（2026-11-15 自「分派器与网格资产」拆出独立页——P1 列表 · L2a 左栏 260 + 主区 L1 堆叠，
// UI 风格与布局规范 §5 左栏 240–280 + 主区 minmax(0,1fr)）。清单源 = 注册表全量含停用（前端零硬编码）；
// 只读纪律：配置由代码定义，本页只做 查看 / 启停 / 影响预览——配置参数区逐键控件只读预览，无 JSON 输入。
// 分页降级：GET /dispatch-dispatchers 端点无分页参数（注册表全量投影）——前端切片分页
// （挂账：分派域契约扩 page/size 后换服务端分页）；切片翻页不丢选中态——选中项不在当前页时
// 详情区保留选中渲染，不强制跳页。
import { ApiError } from "@kortex/api-client";
import {
  Button,
  Empty,
  Input,
  ListRow,
  PageHeader,
  Pagination,
  Panel,
  Select,
  Switch,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
  Textarea,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useSearch } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  configKeyViews,
  controlLabel,
  filterItems,
  groupByFamily,
  pureConfigKeys,
  type CatalogItem,
  type ConfigKeyView,
  type DispatcherFamily,
} from "./model";
import { useDispatcherCatalog, useDispatcherDetail, useDispatcherStatusMutation } from "./api";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0, padding: "16px 24px" },
  infoRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  infoChip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "3px 10px",
  },
  split: {
    alignItems: "start",
    display: "grid",
    gap: 16,
    gridTemplateColumns: "260px minmax(0, 1fr)",
  },
  stack: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  search: { marginBottom: 8 },
  filterRow: { display: "flex", flexDirection: "column", gap: 6, marginBottom: 10 },
  // 窄栏（侧栏 240 档）筛选对：label 上、控件下——同行横排会把 12px label 挤到裁切（截图实证）
  filterPair: { display: "flex", flexDirection: "column", gap: 4 },
  filterLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  groupTitle: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    letterSpacing: "0.02em",
    marginBottom: 4,
    marginTop: 10,
  },
  pickMeta: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    gridColumn: "1 / -1",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 10,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.55,
    padding: "8px 12px",
  },
  kvRow: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12.5,
    gap: 12,
    marginBottom: 10,
  },
  kvValue: { color: "var(--kx-fg)", fontWeight: 600 },
  chipRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  keyCard: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 12px",
  },
  keyHead: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  keyMeta: { color: "var(--kx-fg-muted)", fontSize: 12 },
  keyControl: { maxWidth: 420 },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  mainColumn: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
});

const familyTone: Record<DispatcherFamily, "primary" | "violet" | "warning"> = {
  GENERATING: "primary",
  NARROWING: "violet",
  SPECIAL: "warning",
};

const roleOptions = [
  { value: "", label: "全部角色" },
  { value: "HANDLER", label: "HANDLER" },
  { value: "REVIEWER", label: "REVIEWER" },
  { value: "CC", label: "CC" },
];

const opOptions = [
  { value: "", label: "全部 op" },
  { value: "REPLACE", label: "REPLACE" },
  { value: "UNION", label: "UNION" },
  { value: "INTERSECT", label: "INTERSECT" },
];

const stateOptions = [
  { value: "", label: "全部状态" },
  { value: "enabled", label: "启用" },
  { value: "disabled", label: "停用" },
];

/** 只读控件预览（逐键一控件——目录页不持配置值，渲染形态说明 + 禁用占位） */
function ControlPreview({ view }: { view: ConfigKeyView }) {
  const t = useTranslation().t;
  switch (view.kind) {
    case "enum-select":
      return (
        <div {...stylex.props(styles.keyControl)}>
          <Select
            value=""
            onChange={() => {}}
            disabled
            ariaLabel={`${view.key} ${t("dispatchers.controlPreview")}`}
            options={view.enumValues.map((value) => ({ value, label: value }))}
            placeholder={t("dispatchers.controlPlaceholder")}
          />
        </div>
      );
    case "script-multiline":
      return (
        <Textarea
          value=""
          onChange={() => {}}
          readOnly
          rows={3}
          ariaLabel={`${view.key} ${t("dispatchers.controlPreview")}`}
          placeholder={t("dispatchers.controlScriptPlaceholder")}
          style={{ maxWidth: 420 }}
        />
      );
    case "rows-editor":
      return <span {...stylex.props(styles.infoChip)}>{t("dispatchers.controlRowsEditor")}</span>;
    case "number":
    case "text":
      return (
        <div {...stylex.props(styles.keyControl)}>
          <Input
            value=""
            onChange={() => {}}
            disabled
            ariaLabel={`${view.key} ${t("dispatchers.controlPreview")}`}
            placeholder={t("dispatchers.controlPlaceholder")}
          />
        </div>
      );
    case "switch":
      return (
        <Switch
          checked={false}
          onChange={() => {}}
          disabled
          ariaLabel={`${view.key} ${t("dispatchers.controlPreview")}`}
        />
      );
    default:
      return (
        <div {...stylex.props(styles.keyControl)}>
          <Select
            value=""
            onChange={() => {}}
            disabled
            ariaLabel={`${view.key} ${t("dispatchers.controlPreview")}`}
            options={[]}
            placeholder={`＋ ${t("dispatchers.controlPickPlaceholder", { dir: view.catalog ?? "" })}`}
          />
        </div>
      );
  }
}

export function DispatcherCatalogPage() {
  const { t } = useTranslation();
  const catalog = useDispatcherCatalog();
  // 深链 ?type=<typeKey> 预选（规则编辑器/绑定侧跳转锚；URL 键随 C1 路由 validateSearch 登记）
  const search = useSearch({ strict: false }) as { type?: string };
  const [keyword, setKeyword] = useState("");
  const [role, setRole] = useState("");
  const [op, setOp] = useState("");
  const [enabled, setEnabled] = useState("");
  const [selected, setSelected] = useState<string | null>(search.type ?? null);
  // 前端切片分页态（端点无分页参数——降级挂账；page 越界由派生值归一，无 effect）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(10);

  const items: CatalogItem[] = catalog.data ?? [];
  const visible = filterItems(items, keyword, role, op, enabled);
  const listTotal = visible.length;
  const listTotalPages = Math.max(1, Math.ceil(listTotal / Math.max(1, pageSize)));
  const safePage = Math.min(page, listTotalPages);
  const paged = visible.slice((safePage - 1) * pageSize, safePage * pageSize);
  const groups = groupByFamily(paged);
  // 选中态独立于切片：selected 持久持有（不在当前页时详情区仍渲染选中项，不强制跳页）
  const current = selected ?? items[0]?.typeKey ?? null;
  const detail = useDispatcherDetail(current);
  const statusMutation = useDispatcherStatusMutation(current ?? "");

  const views =
    detail.data !== null && detail.data !== undefined
      ? configKeyViews(detail.data.configSchema, detail.data.mappableKeys)
      : [];
  const pureKeys = pureConfigKeys(views);
  const referenced = detail.data?.referencedRules ?? [];

  const toggle = (next: boolean) => {
    if (current === null) return;
    statusMutation.mutate(next, {
      onSuccess: () => {
        toast(t("dispatchers.toggleOk"), "success");
      },
      onError: (err) => {
        // 开关回弹（不乐观置位）——40435/500 信封提示
        toast(t("dispatchers.toggleFailed", { message: errText(err) }), "danger");
      },
    });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("nav.item.admin.dispatch.dispatchers")}
        desc={`共 ${items.length} 类分派器——${t("dispatchers.hintSource")}`}
      />
      <div {...stylex.props(styles.infoRow)}>
        <span {...stylex.props(styles.infoChip)}>{t("dispatchers.hintReadonly")}</span>
      </div>
      <div {...stylex.props(styles.split)}>
        <div {...stylex.props(styles.stack)}>
          <Panel title={t("dispatchers.sidebarTitle")} flush>
            <div {...stylex.props(styles.search)}>
              <Input
                value={keyword}
                onChange={setKeyword}
                ariaLabel={t("dispatchers.searchAria")}
                placeholder={t("dispatchers.searchPlaceholder")}
              />
            </div>
            <div {...stylex.props(styles.filterRow)}>
              <div {...stylex.props(styles.filterPair)}>
                <span {...stylex.props(styles.filterLabel)}>role</span>
                <Select value={role} onChange={setRole} options={roleOptions} ariaLabel="role" />
              </div>
              <div {...stylex.props(styles.filterPair)}>
                <span {...stylex.props(styles.filterLabel)}>op</span>
                <Select value={op} onChange={setOp} options={opOptions} ariaLabel="op" />
              </div>
              <div {...stylex.props(styles.filterPair)}>
                <span {...stylex.props(styles.filterLabel)}>{t("dispatchers.stateLabel")}</span>
                <Select
                  value={enabled}
                  onChange={setEnabled}
                  options={stateOptions}
                  ariaLabel={t("dispatchers.stateLabel")}
                />
              </div>
            </div>
            {groups.map((group) => (
              <div key={group.family}>
                <div {...stylex.props(styles.groupTitle)}>
                  {group.label} {group.items.length}
                </div>
                {group.items.map((item) => (
                  <ListRow
                    key={item.typeKey}
                    selected={current === item.typeKey}
                    onClick={() => setSelected(item.typeKey)}
                    style={{
                      display: "grid",
                      gridTemplateColumns: "minmax(0, 1fr) auto",
                      columnGap: 8,
                      rowGap: 2,
                      padding: "7px 8px",
                      opacity: item.enabled ? undefined : 0.55,
                    }}
                  >
                    <span>
                      {item.title}
                      <span
                        {...stylex.props(styles.pickMeta)}
                        style={{ display: "inline", marginLeft: 6 }}
                      >
                        {item.typeKey}
                      </span>
                    </span>
                    <Tag tone={item.enabled ? "success" : "muted"} dot>
                      {item.enabled
                        ? t("dispatchers.stateEnabled")
                        : t("dispatchers.stateDisabled")}
                    </Tag>
                    <span {...stylex.props(styles.pickMeta)}>
                      {t("dispatchers.pickMeta", {
                        inputs: item.inputVarCount,
                        roles: item.supportedRoles.length,
                        refs: item.referencedRules,
                      })}
                    </span>
                  </ListRow>
                ))}
              </div>
            ))}
            {catalog.data !== undefined && visible.length === 0 && (
              <Empty text={t("dispatchers.filterEmpty")} />
            )}
            {listTotal > 0 && (
              <Pagination
                page={safePage}
                pageSize={pageSize}
                total={listTotal}
                onChange={(nextPage, nextPageSize) => {
                  setPage(nextPage);
                  setPageSize(nextPageSize);
                }}
                ariaLabel="分派器清单分页"
              />
            )}
          </Panel>
          <div {...stylex.props(styles.note)}>{t("dispatchers.sidebarNote")}</div>
        </div>
        <div {...stylex.props(styles.mainColumn)}>
          {catalog.isError && (
            <div {...stylex.props(styles.note)}>
              {t("dispatchers.loadFailed", {
                message:
                  catalog.error instanceof ApiError
                    ? `${catalog.error.message}（${catalog.error.code}）`
                    : String(catalog.error),
              })}{" "}
              <Button size="sm" variant="secondary" onClick={() => void catalog.refetch()}>
                {t("dispatchers.retry")}
              </Button>
            </div>
          )}
          {detail.data !== null && detail.data !== undefined && (
            <>
              <Panel title={`${detail.data.title} · ${detail.data.typeKey}`}>
                <div {...stylex.props(styles.kvRow)}>
                  <span>
                    {t("dispatchers.roles")}{" "}
                    <b {...stylex.props(styles.kvValue)}>
                      {detail.data.supportedRoles.join(" · ")}
                    </b>
                  </span>
                  <span>
                    {t("dispatchers.ops")}{" "}
                    <b {...stylex.props(styles.kvValue)}>{detail.data.supportedOps.join(" · ")}</b>
                  </span>
                  <span>
                    {t("dispatchers.inputs")}{" "}
                    <b {...stylex.props(styles.kvValue)}>{detail.data.inputVars.length}</b>
                  </span>
                  <span>
                    {t("dispatchers.refs")}{" "}
                    <b {...stylex.props(styles.kvValue)}>{detail.data.referencedRules.length}</b>
                  </span>
                  <span>
                    {t("dispatchers.recentDecisions")}{" "}
                    <b {...stylex.props(styles.kvValue)}>{detail.data.recentDecisions7d}</b>
                  </span>
                </div>
                <div {...stylex.props(styles.chipRow)}>
                  <Tag tone={detail.data.enabled ? "success" : "muted"} dot>
                    {detail.data.enabled
                      ? t("dispatchers.stateEnabled")
                      : t("dispatchers.stateDisabled")}
                  </Tag>
                  <Tag tone={familyTone[detail.data.family]}>
                    {t(`dispatchers.family.${detail.data.family}`)}
                  </Tag>
                  <Button
                    size="sm"
                    variant="secondary"
                    disabled={statusMutation.isPending}
                    onClick={() => toggle(!detail.data?.enabled)}
                  >
                    {detail.data.enabled
                      ? t("dispatchers.btnDisable", { refs: detail.data.referencedRules.length })
                      : t("dispatchers.btnEnable")}
                  </Button>
                </div>
                <div {...stylex.props(styles.note)} style={{ marginTop: 8 }}>
                  {t("dispatchers.toggleNote")}
                </div>
              </Panel>

              <Panel title={t("dispatchers.inputVarsTitle")}>
                {detail.data.inputVars.length === 0 ? (
                  <Empty text={t("dispatchers.inputVarsEmpty")} />
                ) : (
                  <Table>
                    <THead>
                      <Tr>
                        <Th mono>varKey</Th>
                        <Th>{t("dispatchers.colName")}</Th>
                        <Th>{t("dispatchers.colDataType")}</Th>
                        <Th>{t("dispatchers.colDictKey")}</Th>
                        <Th>{t("dispatchers.colRequired")}</Th>
                        <Th>{t("dispatchers.colDefault")}</Th>
                        <Th>{t("dispatchers.colDescription")}</Th>
                      </Tr>
                    </THead>
                    <TBody>
                      {detail.data.inputVars.map((decl) => (
                        <Tr key={decl.varKey}>
                          <Td mono>{decl.varKey}</Td>
                          <Td>{decl.name}</Td>
                          <Td>
                            <Tag tone="violet">{decl.dataType}</Tag>
                          </Td>
                          <Td mono>{decl.dictKey ?? "—"}</Td>
                          <Td>
                            {decl.required === true
                              ? t("dispatchers.required")
                              : t("dispatchers.optional")}
                          </Td>
                          <Td mono>{decl.defaultValue ?? "—"}</Td>
                          <Td mono>{decl.description ?? "—"}</Td>
                        </Tr>
                      ))}
                    </TBody>
                  </Table>
                )}
                <div {...stylex.props(styles.note)} style={{ marginTop: 8 }}>
                  {t("dispatchers.inputVarsNote")}
                </div>
              </Panel>

              {views.length > 0 && (
                <Panel title={t("dispatchers.configTitle")}>
                  <div {...stylex.props(styles.kvRow)}>
                    <span>
                      {t("dispatchers.configKeyCount")}{" "}
                      <b {...stylex.props(styles.kvValue)}>{views.length}</b>
                    </span>
                    <span>
                      {t("dispatchers.mappableKeys")}{" "}
                      <b {...stylex.props(styles.kvValue, styles.mono)}>
                        {views
                          .filter((v) => v.mappable)
                          .map((v) => v.key)
                          .join(" · ") || "—"}
                      </b>
                    </span>
                    <span>
                      {t("dispatchers.pureKeys")}{" "}
                      <b {...stylex.props(styles.kvValue, styles.mono)}>
                        {pureKeys.join(" · ") || "—"}
                      </b>
                    </span>
                  </div>
                  <div {...stylex.props(styles.stack)}>
                    {views.map((view) => (
                      <div key={view.key} {...stylex.props(styles.keyCard)}>
                        <div {...stylex.props(styles.keyHead)}>
                          <span {...stylex.props(styles.mono)}>{view.key}</span>
                          <span>{view.title}</span>
                          <Tag tone="violet">{view.typeLabel}</Tag>
                          {view.mappable && <Tag tone="primary">{t("dispatchers.mappable")}</Tag>}
                        </div>
                        <span {...stylex.props(styles.keyMeta)}>
                          {t("dispatchers.controlIs", { control: controlLabel(view) })}
                        </span>
                        <ControlPreview view={view} />
                      </div>
                    ))}
                  </div>
                  <div {...stylex.props(styles.note)} style={{ marginTop: 8 }}>
                    {t("dispatchers.configNote")}
                  </div>
                </Panel>
              )}

              <Panel title={t("dispatchers.referencedTitle", { refs: referenced.length })}>
                {referenced.length === 0 ? (
                  <Empty text={t("dispatchers.referencedEmpty")} />
                ) : (
                  <Table>
                    <THead>
                      <Tr>
                        <Th mono>rule_key</Th>
                        <Th>{t("dispatchers.colName")}</Th>
                        <Th>{t("dispatchers.colVersion")}</Th>
                        <Th>{t("dispatchers.colStatus")}</Th>
                        <Th>{t("dispatchers.colStep")}</Th>
                      </Tr>
                    </THead>
                    <TBody>
                      {referenced.map((ref) => (
                        <Tr key={`${ref.ruleKey}#${ref.version}#${ref.stepIndex}`}>
                          <Td mono>{ref.ruleKey}</Td>
                          <Td>{ref.name}</Td>
                          <Td>{ref.version}</Td>
                          <Td>
                            <Tag
                              tone={
                                ref.status === "PUBLISHED"
                                  ? "primary"
                                  : ref.status === "DRAFT"
                                    ? "draft"
                                    : "muted"
                              }
                              dot
                            >
                              {ref.status}
                            </Tag>
                          </Td>
                          <Td>{t("dispatchers.stepNo", { step: ref.stepIndex + 1 })}</Td>
                        </Tr>
                      ))}
                    </TBody>
                  </Table>
                )}
                <div {...stylex.props(styles.note)} style={{ marginTop: 8 }}>
                  {t("dispatchers.referencedNote")}
                </div>
              </Panel>
            </>
          )}
          {detail.isError && current !== null && (
            <div {...stylex.props(styles.note)}>
              {t("dispatchers.detailFailed", {
                message:
                  detail.error instanceof ApiError
                    ? `${detail.error.message}（${detail.error.code}）`
                    : String(detail.error),
              })}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

/** 错误 → 文案（code 附加为 `消息（422xx）`——errText 同口径） */
function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}
