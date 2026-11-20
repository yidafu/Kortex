import { t } from "@kortex/i18n";

/** 导入失败画布覆盖层（导入失败/空画布不再静默空白；文案 i18n 键，样式 theme.css） */
export function CanvasImportError(): React.ReactElement {
  return (
    <div role="alert" className="kx-bpmn-import-error">
      {t("bpmn.canvas.loadFailed")}
    </div>
  );
}
