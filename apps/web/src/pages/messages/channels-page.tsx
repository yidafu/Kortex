import { Button, Empty, PageHeader, Table, TBody, Td, Th, THead, Tr, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { useMessageChannels } from "./api";
import type { MessageChannel } from "./api-types";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 渠道清单页（/admin/messages/channels——SPI 注册渠道 ∪ 配置行投影，注册资产无新建/删除）。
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
      <PageHeader title={t("nav.item.admin.messages.channels")} />
      <div {...stylex.props(pageStyles.content)}>
        <div>
          <div {...stylex.props(pageStyles.toolrow)}>
            <span {...stylex.props(pageStyles.hint)}>{t("messages.channels.registryNote")}</span>
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {channelsQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("messages.channels.empty")} />
            ) : (
              <Table>
                <THead>
                  <Tr>
                    <Th>{t("messages.channels.colChannelKey")}</Th>
                    <Th>{t("messages.common.nameCol")}</Th>
                    <Th>{t("messages.channels.colSource")}</Th>
                    <Th>{t("messages.channels.colRateLimit")}</Th>
                    <Th>{t("messages.channels.colRetryMax")}</Th>
                    <Th>{t("messages.common.enabledCol")}</Th>
                    <Th>{t("messages.channels.colHealth")}</Th>
                    <Th>{t("messages.channels.lastHealthAt")}</Th>
                    <Th>{t("messages.common.opCol")}</Th>
                  </Tr>
                </THead>
                <TBody>
                  {rows.map((channel: MessageChannel) => (
                    <Tr key={channel.channelKey}>
                      <Td mono>{channel.channelKey}</Td>
                      <Td style={{ fontWeight: 500 }}>{channel.name}</Td>
                      <Td mono>{channel.source}</Td>
                      <Td>{channel.rateLimitPerMin}</Td>
                      <Td>{channel.retryMax}</Td>
                      <Td>
                        <Tag tone={channel.status === "ENABLED" ? "success" : "muted"} dot>
                          {t(
                            channel.status === "ENABLED"
                              ? "messages.common.enabled"
                              : "messages.common.disabled",
                          )}
                        </Tag>
                      </Td>
                      <Td>
                        <Tag tone={healthTone(channel)} dot>
                          {t(`messages.channels.health${channel.healthStatus}`)}
                        </Tag>
                      </Td>
                      <Td style={{ color: "var(--kx-fg-muted)" }}>{channel.lastHealthAt ?? "—"}</Td>
                      <Td>
                        <div {...stylex.props(pageStyles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => {
                              void navigate({
                                to: "/admin/messages/channels/$channelKey",
                                params: { channelKey: channel.channelKey },
                              });
                            }}
                          >
                            {t("messages.channels.detail")}
                          </Button>
                        </div>
                      </Td>
                    </Tr>
                  ))}
                </TBody>
              </Table>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
