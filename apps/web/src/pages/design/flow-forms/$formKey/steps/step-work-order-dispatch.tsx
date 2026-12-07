import { ApiError } from "@kortex/api-client";
import { Button, Empty, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  errorCodeOf,
  useWorkOrderDispatchDraft,
  useWorkOrderDispatchMutation,
  type WorkOrderDispatchRequest,
  type WorkOrderDispatchSpec,
} from "../../api";
import { DispatchPipeline, normalizeDispatchSpec } from "./dispatch-pipeline";
import { StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

const styles = stylex.create({
  footer: { display: "flex", gap: 8, justifyContent: "flex-end", paddingTop: 4 },
  editor: { display: "flex", flexDirection: "column", gap: 12 },
  error: {
    border: "1px solid var(--kx-danger)",
    borderRadius: 10,
    color: "var(--kx-danger)",
    padding: "6px 10px",
  },
});

const emptySpec: WorkOrderDispatchSpec = { steps: [] };

export function StepWorkOrderDispatch({ formKey, bound }: { formKey: string; bound: boolean }) {
  const { t } = useTranslation();
  const draft = useWorkOrderDispatchDraft(formKey, bound);
  const loading = draft.isPending || !draft.isFetchedAfterMount;
  if (!bound || loading || draft.data == null) {
    return (
      <StepScaffold
        center={
          <Empty
            text={t(
              !bound
                ? "flowForms.s6WorkOrderUnbound"
                : loading
                  ? "flowForms.wbLoading"
                  : "flowForms.s6WorkOrderLoadError",
            )}
            action={
              bound && !loading ? (
                <Button onClick={() => void draft.refetch()}>
                  {t("flowForms.s6WorkOrderRetry")}
                </Button>
              ) : undefined
            }
          />
        }
      />
    );
  }
  return <WorkOrderDispatchEditor formKey={formKey} initial={draft.data} />;
}

function WorkOrderDispatchEditor({
  formKey,
  initial,
}: {
  formKey: string;
  initial: WorkOrderDispatchRequest;
}) {
  const { t } = useTranslation();
  const save = useWorkOrderDispatchMutation(formKey);
  const [saved, setSaved] = useState(initial);
  const [spec, setSpec] = useState(() => initial.spec && normalizeDispatchSpec(initial.spec));
  const [activeIndex, setActiveIndex] = useState(0);
  const [conditionEdit, setConditionEdit] = useState<string>();
  const [dirty, setDirty] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const condition = spec?.condition?.script;
  const changeCondition = (value: string) => {
    setConditionEdit(value);
    setDirty(true);
    setError(null);
  };
  const clear = () => {
    setSpec(null);
    setConditionEdit(undefined);
    setActiveIndex(0);
    setDirty(saved.spec !== null);
    setError(null);
  };
  const doSave = () => {
    const script = conditionEdit?.trim();
    const payload =
      spec === null || script === undefined
        ? spec
        : { ...spec, condition: script ? { script } : null };
    save.mutate(
      { versionNo: saved.versionNo, spec: payload },
      {
        onSuccess: (result) => {
          setSaved(result);
          setSpec(result.spec && normalizeDispatchSpec(result.spec));
          setConditionEdit(undefined);
          setDirty(false);
          setError(null);
          toast(t("flowForms.s6WorkOrderSaved"), "success");
        },
        onError: (err) => {
          setError(
            errorCodeOf(err) === 40922
              ? t("flowForms.s6WorkOrderConflict")
              : t("flowForms.s6SaveFailed", {
                  message:
                    err instanceof ApiError
                      ? [
                          `${err.message}（${err.code}）`,
                          ...err.issues.map(({ message }) => message),
                        ].join("；")
                      : String(err),
                }),
          );
        },
      },
    );
  };

  return (
    <StepScaffold
      banner={
        error === null ? undefined : (
          <div role="alert" {...stylex.props(styles.error)}>
            {error}
          </div>
        )
      }
      center={
        <>
          <StepIntro
            step={6}
            title={t("flowForms.s6WorkOrderTab")}
            description={t("flowForms.s6WorkOrderPurpose")}
          />
          <div inert={save.isPending} {...stylex.props(styles.editor)}>
            <DispatchPipeline
              spec={spec ?? emptySpec}
              title={t("flowForms.s6Pipeline")}
              activeIndex={Math.min(activeIndex, Math.max(0, (spec?.steps.length ?? 0) - 1))}
              setActiveStep={setActiveIndex}
              patchSpec={(patch) => {
                setSpec((previous) => ({
                  ...(previous ?? emptySpec),
                  ...patch(previous ?? emptySpec),
                }));
                setDirty(true);
                setError(null);
              }}
              conditionValue={conditionEdit ?? (typeof condition === "string" ? condition : "")}
              onConditionChange={changeCondition}
              emptyHint={t("flowForms.s6WorkOrderEmpty")}
              conditionNote={t("flowForms.s6WorkOrderCondition")}
            />
          </div>
        </>
      }
      centerFooter={
        <div {...stylex.props(styles.footer)}>
          <Button disabled={spec === null || save.isPending} onClick={clear}>
            {t("flowForms.s6WorkOrderClear")}
          </Button>
          <Button
            variant="primary"
            disabled={
              save.isPending ||
              !dirty ||
              (spec === null ? saved.spec === null : spec.steps.length === 0)
            }
            onClick={doSave}
          >
            {t("flowForms.s6WorkOrderSave")}
          </Button>
        </div>
      }
    />
  );
}
