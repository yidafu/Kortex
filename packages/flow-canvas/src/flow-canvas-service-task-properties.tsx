// 画布属性面板·服务任务卡（T1 bpmn:ServiceTask + kortex:serviceTask 九键）。
// 值域与编译器 toServiceTaskNode 同源：carrier SPI|HTTP（缺省 SPI）、SPI 需 spiTypeKey、
// HTTP 需 url（method 缺省 POST）、timeoutMs 缺省 3000、retryCount 0–10、failureMode 首批仅 CONTINUE。
// 画布只做静态形态提示；值域终闸仍在发布校验（V3_SERVICE_TASK_*）。
import {
  readKortexExtension,
  removeKortexExtension,
  writeKortexExtension,
  type FlowBusinessObject,
  type FlowElementLike,
  type Modeler,
} from "@kortex/bpmn";
import { FieldHint, Input, Segmented } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { attrOf, compact } from "./flow-canvas-panel-utils";

const styles = stylex.create({
  card: {
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 0",
  },
  cardTitle: { fontSize: 12, fontWeight: 600 },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

const RETRY_MAX = 10;
const TIMEOUT_DEFAULT = 3000;

type Carrier = "SPI" | "HTTP";

interface ServiceTaskBusinessObject extends FlowBusinessObject {
  /** 服务任务也可能挂 MI（引擎按 node.mi 判定会签；本卡不读，避免 descriptor 漂移） */
  loopCharacteristics?: { isSequential?: boolean } | undefined;
}

interface ServiceTaskState {
  carrier: Carrier;
  spiTypeKey: string;
  url: string;
  method: string;
  timeoutMs: string;
  retryCount: string;
  requestMapping: string;
  responseMapping: string;
}

export function ServiceTaskCard({
  modeler,
  element,
}: {
  modeler: Modeler;
  element: FlowElementLike;
}) {
  const { t } = useTranslation();
  const businessObject = element.businessObject as ServiceTaskBusinessObject;
  const ext = readKortexExtension(businessObject, "kortex:ServiceTask");
  const [carrier, setCarrier] = useState<Carrier>(() =>
    attrOf(ext, "carrier") === "HTTP" ? "HTTP" : "SPI",
  );
  const [spiTypeKey, setSpiTypeKey] = useState(attrOf(ext, "spiTypeKey"));
  const [url, setUrl] = useState(attrOf(ext, "url"));
  const [method, setMethod] = useState(attrOf(ext, "method"));
  const [timeoutMs, setTimeoutMs] = useState(attrOf(ext, "timeoutMs"));
  const [retryCount, setRetryCount] = useState(attrOf(ext, "retryCount"));
  const [requestMapping, setRequestMapping] = useState(attrOf(ext, "requestMapping"));
  const [responseMapping, setResponseMapping] = useState(attrOf(ext, "responseMapping"));
  const failureMode = attrOf(ext, "failureMode") === "ROUTE" ? "ROUTE" : "CONTINUE";

  const timeoutInvalid =
    timeoutMs.trim() !== "" && !(Number.isInteger(Number(timeoutMs)) && Number(timeoutMs) > 0);
  const retryInvalid =
    retryCount.trim() !== "" &&
    !(
      Number.isInteger(Number(retryCount)) &&
      Number(retryCount) >= 0 &&
      Number(retryCount) <= RETRY_MAX
    );

  const snapshot = (overrides?: Partial<ServiceTaskState>): ServiceTaskState => ({
    carrier,
    spiTypeKey,
    url,
    method,
    timeoutMs,
    retryCount,
    requestMapping,
    responseMapping,
    ...overrides,
  });

  const commit = (next: ServiceTaskState) => {
    const timeoutNumber = next.timeoutMs.trim() === "" ? null : Number(next.timeoutMs);
    const retryNumber = next.retryCount.trim() === "" ? null : Number(next.retryCount);
    if (
      (timeoutNumber !== null && (!Number.isInteger(timeoutNumber) || timeoutNumber <= 0)) ||
      (retryNumber !== null &&
        (!Number.isInteger(retryNumber) || retryNumber < 0 || retryNumber > RETRY_MAX))
    ) {
      return;
    }
    const attrs = compact({
      // 缺省 carrier = SPI，不落 attr；切换回 SPI 时同时摘掉 carrier 属性（保留 url 等隐藏草稿）
      carrier: next.carrier === "SPI" ? "" : next.carrier,
      spiTypeKey: next.spiTypeKey.trim(),
      url: next.url.trim(),
      method: next.method.trim(),
      timeoutMs: timeoutNumber ?? "",
      retryCount: retryNumber ?? "",
      requestMapping: next.requestMapping.trim(),
      responseMapping: next.responseMapping.trim(),
      failureMode: failureMode === "ROUTE" ? "ROUTE" : "",
    });
    if (Object.keys(attrs).length === 0) {
      if (readKortexExtension(businessObject, "kortex:ServiceTask") !== undefined) {
        removeKortexExtension(modeler, element, "kortex:ServiceTask");
      }
      return;
    }
    writeKortexExtension(modeler, element, "kortex:ServiceTask", attrs);
  };

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelServiceTask")}</span>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceCarrier")}</span>
        <Segmented<Carrier>
          size="sm"
          value={carrier}
          ariaLabel={t("flowForms.panelServiceCarrier")}
          onChange={(next) => {
            setCarrier(next);
            commit(snapshot({ carrier: next }));
          }}
          options={[
            { value: "SPI", label: "SPI" },
            { value: "HTTP", label: "HTTP" },
          ]}
        />
      </div>
      {carrier === "SPI" && (
        <div {...stylex.props(styles.fieldCol)}>
          <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceSpiKey")}</span>
          <Input
            value={spiTypeKey}
            onChange={setSpiTypeKey}
            mono
            ariaLabel={t("flowForms.panelServiceSpiKey")}
            onBlur={() => commit(snapshot())}
          />
          {spiTypeKey.trim() === "" && (
            <FieldHint tone="danger">{t("flowForms.panelServiceSpiKeyRequired")}</FieldHint>
          )}
        </div>
      )}
      {carrier === "HTTP" && (
        <>
          <div {...stylex.props(styles.fieldCol)}>
            <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceUrl")}</span>
            <Input
              value={url}
              onChange={setUrl}
              mono
              ariaLabel={t("flowForms.panelServiceUrl")}
              onBlur={() => commit(snapshot())}
            />
            {url.trim() === "" && (
              <FieldHint tone="danger">{t("flowForms.panelServiceUrlRequired")}</FieldHint>
            )}
          </div>
          <div {...stylex.props(styles.fieldCol)}>
            <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceMethod")}</span>
            <Input
              value={method}
              onChange={setMethod}
              mono
              placeholder="POST"
              ariaLabel={t("flowForms.panelServiceMethod")}
              onBlur={() => commit(snapshot())}
            />
          </div>
        </>
      )}
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceTimeout")}</span>
        <Input
          value={timeoutMs}
          onChange={setTimeoutMs}
          mono
          invalid={timeoutInvalid}
          placeholder={String(TIMEOUT_DEFAULT)}
          ariaLabel={t("flowForms.panelServiceTimeout")}
          onBlur={() => commit(snapshot())}
        />
        {timeoutInvalid && (
          <FieldHint tone="danger">{t("flowForms.panelServiceTimeoutInvalid")}</FieldHint>
        )}
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceRetry")}</span>
        <Input
          value={retryCount}
          onChange={setRetryCount}
          mono
          invalid={retryInvalid}
          placeholder="0"
          ariaLabel={t("flowForms.panelServiceRetry")}
          onBlur={() => commit(snapshot())}
        />
        {retryInvalid && (
          <FieldHint tone="danger">{t("flowForms.panelServiceRetryInvalid")}</FieldHint>
        )}
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceRequestMapping")}</span>
        <Input
          value={requestMapping}
          onChange={setRequestMapping}
          mono
          ariaLabel={t("flowForms.panelServiceRequestMapping")}
          onBlur={() => commit(snapshot())}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceResponseMapping")}</span>
        <Input
          value={responseMapping}
          onChange={setResponseMapping}
          mono
          ariaLabel={t("flowForms.panelServiceResponseMapping")}
          onBlur={() => commit(snapshot())}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelServiceFailureMode")}</span>
        <Segmented<"CONTINUE" | "ROUTE">
          size="sm"
          value={failureMode}
          ariaLabel={t("flowForms.panelServiceFailureMode")}
          onChange={() => {
            // ROUTE 随错误边界批启用；本批只读展示，不提供写面
          }}
          options={[
            { value: "CONTINUE", label: t("flowForms.panelServiceFailureContinue") },
            {
              value: "ROUTE",
              label: t("flowForms.panelServiceFailureRoute"),
              disabled: true,
            },
          ]}
        />
        {failureMode === "ROUTE" && (
          <FieldHint tone="danger">{t("flowForms.panelServiceFailureHint")}</FieldHint>
        )}
        <FieldHint>{t("flowForms.panelServiceDefaults")}</FieldHint>
      </div>
    </div>
  );
}
