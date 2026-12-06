import { useParams } from "@tanstack/react-router";
import { Button, Dialog, Empty, Panel, Tag, toast } from "@kortex/ui";

import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import {
  errText,
  usePersonDetail,
  usePersonMutations,
  usePersonProfile,
  useWorkloads,
} from "./api";
import type { PersonStatus } from "./api-types";
import { PersonFormDialog } from "./person-form-dialog";
import { PersonDetailScaffold } from "./person-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";

// 人员详情·概览页签（/admin/org/people/$personId——原五面纵堆页签化：
// 概览 = 基础字段网格 + 编辑/状态迁移动作 + 排班（onDuty 呈现）；组织归属/角色/技能/负载
// 四面独立子路由页签（person-*-tab.tsx）。状态机 = 生命周期迁移（同态/RESIGNED 源 40901；
// 离职终态二次确认在前端）。

function Kv(props: { label: string; value: string; mono?: boolean }) {
  return (
    <DescItem label={props.label} mono={props.mono}>
      {props.value}
    </DescItem>
  );
}

export function PersonDetailPage() {
  const { t } = useTranslation();
  const params = useParams({ strict: false }) as { personId?: string };
  const personId = params.personId ?? "";
  const id = Number(personId);
  const detail = usePersonDetail(Number.isNaN(id) ? null : id);
  const profile = usePersonProfile(Number.isNaN(id) ? null : id);
  const workloads = useWorkloads([id], !Number.isNaN(id));
  const { changeStatus } = usePersonMutations();

  const [editOpen, setEditOpen] = useState(false);
  const [resignTarget, setResignTarget] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const person = detail.data?.person ?? null;
  const snapshot = workloads.data?.find((entry) => entry.personId === id) ?? null;

  async function doStatusChange(next: PersonStatus): Promise<void> {
    if (person === null) return;
    setActionError(null);
    try {
      await changeStatus.mutateAsync({
        id: person.id,
        body: { status: next, version: person.versionNo },
      });
      toast(t("org.personDetail.statusChanged"), "success");
    } catch (e) {
      setActionError(errText(e));
    }
  }

  return (
    <PersonDetailScaffold
      activeKey="overview"
      actions={
        person === null ? undefined : (
          <>
            <Button size="sm" variant="primary" onClick={() => setEditOpen(true)}>
              {t("org.personDetail.opEdit")}
            </Button>
            {person.status === "ACTIVE" && (
              <Button
                size="sm"
                variant="secondary"
                disabled={changeStatus.isPending}
                onClick={() => void doStatusChange("LEAVE")}
              >
                {t("org.personDetail.statusToLeave")}
              </Button>
            )}
            {person.status === "LEAVE" && (
              <Button
                size="sm"
                variant="secondary"
                disabled={changeStatus.isPending}
                onClick={() => void doStatusChange("ACTIVE")}
              >
                {t("org.personDetail.statusToActive")}
              </Button>
            )}
            {person.status !== "RESIGNED" && (
              <Button size="sm" variant="danger" onClick={() => setResignTarget(person.name)}>
                {t("org.personDetail.statusToResigned")}
              </Button>
            )}
          </>
        )
      }
    >
      {person !== null && (
        <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
          {actionError !== null && (
            <div role="alert">
              <Tag tone="danger">{actionError}</Tag>
            </div>
          )}
          <AdminCard ariaLabel={t("org.personDetail.facetBasic")}>
            <div {...stylex.props(adminStyles.descGrid)}>
              <Kv label={t("org.personDetail.fieldUsername")} value={person.username} mono />
              <Kv
                label={t("org.personDetail.fieldEmployeeNo")}
                value={person.employeeNo ?? "—"}
                mono
              />
              <Kv
                label={t("org.personDetail.fieldStatus")}
                value={t(`org.people.status${person.status}`)}
              />
              <Kv label={t("org.personDetail.fieldMobile")} value={person.mobile ?? "—"} />
              <Kv label={t("org.personDetail.fieldEmail")} value={person.email ?? "—"} />
              <Kv
                label={t("org.personDetail.fieldHomeRegion")}
                value={person.homeRegionKey ?? "—"}
                mono
              />
              <Kv
                label={t("org.personDetail.fieldServiceRegions")}
                value={
                  person.serviceRegionKeys.length > 0 ? person.serviceRegionKeys.join(", ") : "—"
                }
                mono
              />
              <Kv label={t("org.personDetail.fieldVersion")} value={String(person.versionNo)} />
            </div>
          </AdminCard>
          <Panel title={t("org.personDetail.rosterTitle")}>
            {profile.data?.onDuty === true ? (
              <Tag tone="success" dot>
                {t("org.personDetail.onDutyYes")}
              </Tag>
            ) : profile.data?.onDuty === false ? (
              <Tag tone="muted" dot>
                {t("org.personDetail.onDutyNo")}
              </Tag>
            ) : (
              <Empty text={t("org.personDetail.rosterUnavailable")} />
            )}
          </Panel>
          {snapshot !== null && (
            <Panel title={t("org.personDetail.facetWorkload")}>
              <div style={{ display: "flex", flexWrap: "wrap", gap: 16 }}>
                <Kv label={t("org.workload.colInFlight")} value={String(snapshot.inFlightCount)} />
                <Kv label={t("org.workload.colSigned")} value={String(snapshot.signedCount)} />
              </div>
            </Panel>
          )}
          {editOpen && <PersonFormDialog existing={person} onClose={() => setEditOpen(false)} />}
          {resignTarget !== null && (
            <Dialog
              open
              onOpenChange={(open) => {
                if (!open) setResignTarget(null);
              }}
              title={t("org.personDetail.statusToResigned")}
              width={480}
              footer={
                <div style={{ display: "flex", gap: 8, justifyContent: "flex-end" }}>
                  <Button variant="secondary" onClick={() => setResignTarget(null)}>
                    {t("org.common.cancel")}
                  </Button>
                  <Button
                    variant="danger"
                    disabled={changeStatus.isPending}
                    onClick={() => {
                      setResignTarget(null);
                      void doStatusChange("RESIGNED");
                    }}
                  >
                    {t("org.common.confirm")}
                  </Button>
                </div>
              }
            >
              <div style={{ fontSize: 12.5, lineHeight: 1.6 }}>
                {t("org.personDetail.resignConfirm", { name: resignTarget })}
              </div>
            </Dialog>
          )}
        </div>
      )}
    </PersonDetailScaffold>
  );
}
