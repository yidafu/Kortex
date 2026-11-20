import { Button, Empty, Input, Switch, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  errText,
  isNotFound,
  useChannelHealthRecords,
  useChannelUsage,
  useMessageChannel,
  useMessageChannelMutations,
} from "./api";
import type { MessageChannelUpsert } from "./api-types";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 渠道详情页（/messages/channels/$channelKey——配置按 configSchema 动态渲染，encrypted 字段密码态；
// 字段级合并语义（null 字段保持既有）前端透传；健康检查留痕时间线 + 用量）。

/** configSchema fields[] 载荷（D12/D13 能力自动发现——宽容解析，形态不符即视为无扩展配置） */
interface ConfigFieldSpec {
  key: string;
  label?: string;
  type?: string;
  encrypted?: boolean;
  required?: boolean;
}

function fieldsOf(configSchema: Record<string, unknown> | null | undefined): ConfigFieldSpec[] {
  if (configSchema === null || configSchema === undefined) return [];
  const fields = configSchema.fields;
  if (!Array.isArray(fields)) return [];
  return fields.flatMap((field) => {
    if (field === null || typeof field !== "object") return [];
    const record = field as Record<string, unknown>;
    const key = typeof record.key === "string" ? record.key : "";
    if (key === "") return [];
    return [
      {
        key,
        label: typeof record.label === "string" ? record.label : undefined,
        type: typeof record.type === "string" ? record.type : undefined,
        encrypted: record.encrypted === true,
        required: record.required === true,
      },
    ];
  });
}

export function ChannelDetailPage() {
  const { channelKey } = useParams({ from: "/messages/channels/$channelKey" });
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const channelQuery = useMessageChannel(channelKey);
  const usageQuery = useChannelUsage(channelKey);
  const healthQuery = useChannelHealthRecords(channelKey);
  const { update, healthCheck } = useMessageChannelMutations();

  const [name, setName] = useState<string | null>(null);
  const [defaultTemplateKey, setDefaultTemplateKey] = useState<string | null>(null);
  const [rateLimit, setRateLimit] = useState("");
  const [retryMax, setRetryMax] = useState("");
  const [sendTimeout, setSendTimeout] = useState("");
  const [enabled, setEnabled] = useState<boolean | null>(null);
  const [error, setError] = useState("");
  const [saved, setSaved] = useState(false);
  const [healthResult, setHealthResult] = useState<string>("");

  const channel = channelQuery.data;

  if (channelQuery.isError) {
    return (
      <div {...stylex.props(pageStyles.page)}>
        <CrumbBar segment={t("messages.channels.crumb")} current={t("messages.channels.title")} />
        <div {...stylex.props(pageStyles.panel)}>
          <div {...stylex.props(pageStyles.inner)}>
            <div {...stylex.props(pageStyles.block)}>
              <Empty
                text={
                  isNotFound(channelQuery.error)
                    ? t("messages.channelDetail.notFound")
                    : t("messages.channelDetail.loadFailed")
                }
              />
              <div>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    void navigate({ to: "/messages/channels" });
                  }}
                >
                  {t("messages.channelDetail.backToList")}
                </Button>
              </div>
            </div>
          </div>
        </div>
      </div>
    );
  }

  if (channel !== undefined && name === null) {
    // 载荷回填（数据到达帧就地初始化）
    setName(channel.name);
    setDefaultTemplateKey(channel.defaultTemplateKey ?? "");
    setRateLimit(String(channel.rateLimitPerMin));
    setRetryMax(String(channel.retryMax));
    setSendTimeout(String(channel.sendTimeoutSec));
    setEnabled(channel.status === "ENABLED");
  }

  async function save(): Promise<void> {
    if (channel === undefined || enabled === null) return;
    setError("");
    const rateLimitValue = Number(rateLimit);
    const retryMaxValue = Number(retryMax);
    const timeoutValue = Number(sendTimeout);
    if (!Number.isFinite(rateLimitValue) || rateLimitValue < 0) {
      setError(t("messages.channelDetail.rateLimit"));
      return;
    }
    if (!Number.isFinite(retryMaxValue) || retryMaxValue < 0) {
      setError(t("messages.channelDetail.retryMax"));
      return;
    }
    if (!Number.isFinite(timeoutValue) || timeoutValue <= 0 || timeoutValue >= 300) {
      setError(t("messages.channelDetail.timeoutConstraint"));
      return;
    }
    const body: MessageChannelUpsert = {
      name: (name ?? "").trim(),
      defaultTemplateKey:
        (defaultTemplateKey ?? "").trim() === "" ? null : (defaultTemplateKey ?? "").trim(),
      rateLimitPerMin: rateLimitValue,
      retryMax: retryMaxValue,
      sendTimeoutSec: timeoutValue,
      status: enabled ? "ENABLED" : "DISABLED",
      versionNo: channel.versionNo,
    };
    try {
      await update.mutateAsync({ channelKey: channel.channelKey, body });
      setSaved(true);
    } catch (e) {
      setError(errText(e));
    }
  }

  async function checkHealth(): Promise<void> {
    setError("");
    setHealthResult("");
    try {
      const result = await healthCheck.mutateAsync(channelKey);
      setHealthResult(
        result.healthy
          ? t("messages.channelDetail.healthOk", { detail: result.detail ?? "OK" })
          : t("messages.channelDetail.healthFault", { detail: result.detail ?? "" }),
      );
    } catch (e) {
      setError(errText(e));
    }
  }

  const loaded = channel !== undefined && name !== null && enabled !== null;

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar
        segment={
          <Button
            size="sm"
            variant="ghost"
            onClick={() => void navigate({ to: "/messages/channels" })}
          >
            {t("messages.channelDetail.backToList")}
          </Button>
        }
        current={t("messages.channelDetail.title", { channelKey })}
      />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          {!loaded ? (
            <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
          ) : (
            <div {...stylex.props(pageStyles.stack)}>
              <div {...stylex.props(pageStyles.toolrow)}>
                <Tag tone={channel.status === "ENABLED" ? "success" : "muted"} dot>
                  {t(
                    channel.status === "ENABLED"
                      ? "messages.common.enabled"
                      : "messages.common.disabled",
                  )}
                </Tag>
                <Tag
                  tone={
                    channel.healthStatus === "OK"
                      ? "success"
                      : channel.healthStatus === "FAULT"
                        ? "danger"
                        : "muted"
                  }
                  dot
                >
                  {t(`messages.channels.health${channel.healthStatus}`)}
                </Tag>
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.channelDetail.sectionConfig")}
                </span>
                <div {...stylex.props(pageStyles.formGrid)}>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.channelDetail.nameLabel")}
                    </span>
                    <Input
                      value={name ?? ""}
                      onChange={(value) => {
                        setName(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.channelDetail.nameLabel")}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.channelDetail.defaultTemplateKey")}
                    </span>
                    <Input
                      value={defaultTemplateKey ?? ""}
                      onChange={(value) => {
                        setDefaultTemplateKey(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.channelDetail.defaultTemplateKey")}
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.channelDetail.rateLimit")}
                    </span>
                    <Input
                      value={rateLimit}
                      onChange={(value) => {
                        setRateLimit(value);
                        setSaved(false);
                      }}
                      type="number"
                      min={0}
                      ariaLabel={t("messages.channelDetail.rateLimit")}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.channelDetail.retryMax")}
                    </span>
                    <Input
                      value={retryMax}
                      onChange={(value) => {
                        setRetryMax(value);
                        setSaved(false);
                      }}
                      type="number"
                      min={0}
                      ariaLabel={t("messages.channelDetail.retryMax")}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.channelDetail.sendTimeout")}
                    </span>
                    <Input
                      value={sendTimeout}
                      onChange={(value) => {
                        setSendTimeout(value);
                        setSaved(false);
                      }}
                      type="number"
                      min={1}
                      max={299}
                      ariaLabel={t("messages.channelDetail.sendTimeout")}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.common.enabledCol")}
                    </span>
                    <Switch
                      checked={enabled}
                      onChange={(value) => {
                        setEnabled(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.common.enabledCol")}
                    />
                  </div>
                </div>
              </div>
              {fieldsOf(channel.configSchema).length > 0 ? (
                <div {...stylex.props(pageStyles.block)}>
                  <span {...stylex.props(pageStyles.sectionTitle)}>
                    {t("messages.channelDetail.configSchemaTitle")}
                  </span>
                  <div {...stylex.props(pageStyles.formGrid)}>
                    {fieldsOf(channel.configSchema).map((field) => (
                      <div key={field.key} {...stylex.props(pageStyles.formField)}>
                        <span {...stylex.props(pageStyles.fieldLabel)}>
                          {field.label ?? field.key}
                          {field.required === true ? " *" : ""}
                          {field.encrypted === true ? " (encrypted)" : ""}
                        </span>
                        <Input
                          value=""
                          onChange={() => undefined}
                          disabled
                          type={
                            field.encrypted === true
                              ? "password"
                              : field.type === "number"
                                ? "number"
                                : "text"
                          }
                          ariaLabel={field.label ?? field.key}
                          placeholder={t("messages.channelDetail.configSchemaPreserved")}
                          mono={field.encrypted !== true}
                          size="sm"
                        />
                      </div>
                    ))}
                  </div>
                  <span {...stylex.props(pageStyles.hint)}>
                    {t("messages.channelDetail.configSchemaNote")}
                  </span>
                </div>
              ) : (
                <div {...stylex.props(pageStyles.block)}>
                  <span {...stylex.props(pageStyles.hint)}>
                    {t("messages.channelDetail.configSchemaEmpty")}
                  </span>
                </div>
              )}
              <div {...stylex.props(pageStyles.toolrow)}>
                <Button variant="primary" disabled={update.isPending} onClick={() => void save()}>
                  {t("messages.common.save")}
                </Button>
                {saved && (
                  <span {...stylex.props(pageStyles.hint)}>
                    {t("messages.channelDetail.saved")}
                  </span>
                )}
              </div>
              {error !== "" && (
                <div {...stylex.props(pageStyles.error)} role="alert">
                  {error}
                </div>
              )}
            </div>
          )}
          <div {...stylex.props(pageStyles.stack)}>
            <div {...stylex.props(pageStyles.block)}>
              <span {...stylex.props(pageStyles.sectionTitle)}>
                {t("messages.channelDetail.sectionOps")}
              </span>
              <div {...stylex.props(pageStyles.toolrow)}>
                <Button
                  size="sm"
                  variant="secondary"
                  disabled={healthCheck.isPending}
                  onClick={() => void checkHealth()}
                >
                  {t("messages.channelDetail.healthCheck")}
                </Button>
                {healthResult !== "" && (
                  <span {...stylex.props(pageStyles.hint)}>{healthResult}</span>
                )}
              </div>
              {usageQuery.data !== undefined && (
                <table {...stylex.props(pageStyles.cols)}>
                  <thead>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.usageRules")}
                      </th>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.usageTemplates")}
                      </th>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.usageSent")}
                      </th>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.usageFailed")}
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr>
                      <td {...stylex.props(pageStyles.colsTd)}>{usageQuery.data.ruleCount}</td>
                      <td {...stylex.props(pageStyles.colsTd)}>{usageQuery.data.templateCount}</td>
                      <td {...stylex.props(pageStyles.colsTd)}>
                        {usageQuery.data.deliverySentLast24h}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd)}>
                        {usageQuery.data.deliveryFailedLast24h}
                      </td>
                    </tr>
                  </tbody>
                </table>
              )}
            </div>
            <div {...stylex.props(pageStyles.block)}>
              <span {...stylex.props(pageStyles.sectionTitle)}>
                {t("messages.channelDetail.healthRecordsTitle")}
              </span>
              {healthQuery.data !== undefined && healthQuery.data.items.length === 0 ? (
                <Empty text={t("messages.channelDetail.healthEmpty")} />
              ) : healthQuery.data !== undefined ? (
                <table {...stylex.props(pageStyles.cols)}>
                  <thead>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.healthColHealthy")}
                      </th>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.healthColDetail")}
                      </th>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.healthColBy")}
                      </th>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.channelDetail.healthColAt")}
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    {healthQuery.data.items.map((record, index) => (
                      <tr key={`${record.checkedAt}:${index}`}>
                        <td>
                          <Tag tone={record.healthy ? "success" : "danger"} dot>
                            {record.healthy ? "OK" : "FAULT"}
                          </Tag>
                        </td>
                        <td {...stylex.props(pageStyles.colsTd)}>{record.detail ?? "—"}</td>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {record.checkedBy ?? "—"}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                          {record.checkedAt}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              ) : (
                <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
              )}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
