import { useLocation, useNavigate, useSearch } from "@tanstack/react-router";
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  Select,
  Tag,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { usePersonsPage } from "./api";
import type { Person, PersonStatus } from "./api-types";
import { RowActions, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 人员清单页（/admin/org/people——模板 A：FilterBar（组织 orgId / 状态 / 关键词）+
// DataTable + URL 全参（orgId/status/keyword/page/size——validateSearch 已注册，
// useSearch({from}) 正式读、navigate({search}) 写；window.location.search 直读段退役）。
// orgId 深链（组织详情页「查看在册人员」）= orgId:eq: 主属∪兼职命中（契约 filter 注记）。
// E2E 命名空间默认过滤（?showE2E=1 放行——原始查询串直读，非页面主状态不进 validateSearch）。

function statusTone(status: PersonStatus): "success" | "warning" | "muted" {
  if (status === "ACTIVE") return "success";
  if (status === "LEAVE") return "warning";
  return "muted";
}

export function PeopleListPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const search = useSearch({ from: "/admin/org/people" });

  // 读取位类型防御：validateSearch 归一 string/number；无 validateSearch 装配（组件测试桩、
  // 硬加载深链）下 TanStack JSON 语义会把 ?orgId=10 解析为 number——String() 收敛
  const page = typeof search.page === "number" && Number.isFinite(search.page) ? search.page : 1;
  const pageSize =
    typeof search.size === "number" && Number.isFinite(search.size) ? search.size : 20;
  const status = typeof search.status === "string" ? search.status : "";
  const keyword = typeof search.keyword === "string" ? search.keyword : "";
  const orgId = search.orgId === undefined || search.orgId === null ? "" : String(search.orgId);

  const [keywordDraft, setKeywordDraft] = useState(keyword);
  const [orgIdDraft, setOrgIdDraft] = useState(orgId);

  const peopleQuery = usePersonsPage({
    page,
    pageSize,
    filters: { status: status as PersonStatus | "", keyword, orgId: orgId || undefined },
  });
  const rows = (peopleQuery.data?.items ?? []).filter(
    (person: Person) => showE2eFromUrl() || !isE2eName(person.name, person.username),
  );
  const total = peopleQuery.data?.total ?? 0;
  // showE2E 原始查询串随导航重读（kit.showE2eFromUrl 直读 window.location——location 仅作触发）
  void location.search;

  /** navigate({search}) 整体替换——未显式给位的字段合并当前已应用值（防翻页/筛选互踩丢参） */
  function applySearch(next: {
    orgId?: string;
    status?: string;
    keyword?: string;
    page?: number;
    size?: number;
  }): void {
    const orgId = next.orgId !== undefined ? next.orgId : (search.orgId ?? "");
    const nextStatus = next.status !== undefined ? next.status : (search.status ?? "");
    const keyword = next.keyword !== undefined ? next.keyword : (search.keyword ?? "");
    const nextPage = next.page ?? search.page ?? 1;
    const nextSize = next.size ?? search.size ?? 20;
    void navigate({
      to: "/admin/org/people",
      search: {
        ...(orgId !== "" ? { orgId } : {}),
        ...(nextStatus !== "" ? { status: nextStatus } : {}),
        ...(keyword !== "" ? { keyword } : {}),
        ...(nextPage !== 1 ? { page: nextPage } : {}),
        ...(nextSize !== 20 ? { size: nextSize } : {}),
      },
    });
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.org.people")}
        desc={t("admin.common.totalRows", { total })}
        actions={
          <Button
            size="sm"
            variant="primary"
            onClick={() => void navigate({ to: "/admin/org/people/new" })}
          >
            {t("org.people.createPerson")}
          </Button>
        }
      />
      <FilterBar
        onQuery={() => applySearch({ keyword: keywordDraft.trim(), orgId: orgIdDraft.trim() })}
        onReset={() => {
          setKeywordDraft("");
          setOrgIdDraft("");
          applySearch({ orgId: "", status: "", keyword: "" });
        }}
      >
        <FilterField label={t("org.home.fieldParent")}>
          <Input
            value={orgIdDraft}
            onChange={setOrgIdDraft}
            placeholder="orgId"
            ariaLabel={t("org.home.fieldParent")}
            mono
            size="sm"
          />
        </FilterField>
        <FilterField label={t("org.people.filterStatus")}>
          <Select
            value={status}
            onChange={(value) => applySearch({ status: value, page: 1 })}
            options={[
              { value: "", label: t("org.people.filterAll") },
              { value: "ACTIVE", label: t("org.people.statusACTIVE") },
              { value: "LEAVE", label: t("org.people.statusLEAVE") },
              { value: "RESIGNED", label: t("org.people.statusRESIGNED") },
            ]}
            ariaLabel={t("org.people.filterStatus")}
            size="sm"
            width={160}
          />
        </FilterField>
        <FilterField label={t("org.people.filterKeyword")}>
          <Input
            value={keywordDraft}
            onChange={setKeywordDraft}
            placeholder={t("org.people.keywordPlaceholder")}
            ariaLabel={t("org.people.filterKeyword")}
            size="sm"
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(adminStyles.content)}>
        <DataTable<Person>
          ariaLabel={t("nav.item.admin.org.people")}
          loading={peopleQuery.isPending}
          rows={rows}
          rowKey={(person) => String(person.id)}
          empty={t("org.people.empty")}
          onRowClick={(person) =>
            void navigate({
              to: "/admin/org/people/$personId",
              params: { personId: String(person.id) },
            })
          }
          columns={[
            {
              key: "name",
              label: t("org.people.colName"),
              render: (person) => (
                <span {...stylex.props(adminStyles.nameCell)}>{person.name}</span>
              ),
            },
            { key: "username", label: t("org.people.colUsername"), mono: true },
            { key: "employeeNo", label: t("org.people.colEmployeeNo"), mono: true },
            {
              key: "status",
              label: t("org.people.colStatus"),
              render: (person) => (
                <span {...stylex.props(adminStyles.badgeRow)}>
                  <Tag tone={statusTone(person.status)} dot>
                    {t(`org.people.status${person.status}`)}
                  </Tag>
                </span>
              ),
            },
            { key: "mobile", label: t("org.people.colMobile") },
          ]}
          rowActions={(person) => (
            <RowActions>
              <Button
                size="sm"
                variant="secondary"
                onClick={() =>
                  void navigate({
                    to: "/admin/org/people/$personId",
                    params: { personId: String(person.id) },
                  })
                }
              >
                {t("org.people.detail")}
              </Button>
            </RowActions>
          )}
        />
        {total > 0 && (
          <Pagination
            page={page}
            pageSize={pageSize}
            total={total}
            onChange={(nextPage, nextPageSize) =>
              applySearch({ page: nextPage, size: nextPageSize })
            }
            ariaLabel={t("nav.item.admin.org.people")}
          />
        )}
        {orgId !== "" && (
          <div {...stylex.props(adminStyles.note)}>
            {t("org.home.fieldParent")} = {orgId}
          </div>
        )}
      </div>
    </div>
  );
}
