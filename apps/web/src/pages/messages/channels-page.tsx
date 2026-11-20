import { Button, Empty, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { useMessageChannels } from "./api";
import type { MessageChannel } from "./api-types";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 渠道清单页（/messages/channels——SPI 注册渠道 ∪ 配置行投影，注册资产无新建/删除）。
// 健康位三态（OK/FAULT/UNKNOWN）；凭证密文不出契约面（configSchema 动态渲染进详情页）。

function healthTone(channel: MessageChannel): "success" | "danger" | "muted" {
  if (channel.healthStatus === "OK") return "success";
  if (channel.healthStatus === "FAULT") return "danger";
  return "muted";
}

export function ChannelsListPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const channelsQuery = useMessageChannels();
  const rows = channelsQuery.data ?? [];

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.channels.crumb")} current={t("messages.channels.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          <div {...stylex.props(pageStyles.toolrow)}>
            <span {...stylex.props(pageStyles.hint)}>{t("messages.channels.registryNote")}</span>
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {channelsQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("messages.channels.empty")} />
            ) : (
              <table {...stylex.props(pageStyles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.channels.colChannelKey")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.nameCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.channels.colSource")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.channels.colRateLimit")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.channels.colRetryMax")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.enabledCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.channels.colHealth")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.channels.lastHealthAt")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((channel: MessageChannel) => (
                    <tr key={channel.channelKey}>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {channel.channelKey}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                        {channel.name}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {channel.source}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd)}>{channel.rateLimitPerMin}</td>
                      <td {...stylex.props(pageStyles.colsTd)}>{channel.retryMax}</td>
                      <td>
                        <Tag tone={channel.status === "ENABLED" ? "success" : "muted"} dot>
                          {t(
                            channel.status === "ENABLED"
                              ? "messages.common.enabled"
                              : "messages.common.disabled",
                          )}
                        </Tag>
                      </td>
                      <td>
                        <Tag tone={healthTone(channel)} dot>
                          {t(`messages.channels.health${channel.healthStatus}`)}
                        </Tag>
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                        {channel.lastHealthAt ?? "—"}
                      </td>
                      <td>
                        <div {...stylex.props(pageStyles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => {
                              void navigate({
                                to: "/messages/channels/$channelKey",
                                params: { channelKey: channel.channelKey },
                              });
                            }}
                          >
                            {t("messages.channels.detail")}
                          </Button>
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
