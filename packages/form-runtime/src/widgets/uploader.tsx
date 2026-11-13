/**
 * 附件字段（attachment 默认组件）：注入 fileTransfer 端口时提供文件选取 → 上传
 * （约束取 fieldConfig 的 maxCount / maxSizeMB / allowedExtensions，M11 §4.4 声明）；
 * 未注入或只读视角退化为纯附件清单，不白屏。
 */

import type { UploadedFileMeta, WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";

function toMetaList(value: unknown): UploadedFileMeta[] {
  if (!Array.isArray(value)) return [];
  return value.flatMap((item, index): UploadedFileMeta[] => {
    if (typeof item === "string") {
      return [{ fileKey: item, fileName: item, sizeBytes: 0, contentType: "" }];
    }
    if (typeof item === "object" && item !== null) {
      const record = item as Record<string, unknown>;
      const fileKey = record.fileKey;
      if (typeof fileKey !== "string" || fileKey === "") return [];
      return [
        {
          fileKey,
          fileName:
            typeof record.fileName === "string" && record.fileName !== ""
              ? record.fileName
              : message("formRuntime.fileNo", { no: index + 1 }),
          sizeBytes: typeof record.sizeBytes === "number" ? record.sizeBytes : 0,
          contentType: typeof record.contentType === "string" ? record.contentType : "",
        },
      ];
    }
    return [];
  });
}

export function UploaderWidget(ctx: WidgetRenderContext) {
  const files = toMetaList(ctx.value);
  const port = ctx.fileTransfer;
  const config = ctx.config ?? {};
  const editable = port !== undefined && !ctx.readOnly && !ctx.disabled;
  const maxCount = typeof config.maxCount === "number" ? config.maxCount : undefined;

  const accept =
    Array.isArray(config.allowedExtensions) && config.allowedExtensions.length > 0
      ? config.allowedExtensions.map((ext) => `.${String(ext).replace(/^\./, "")}`).join(",")
      : undefined;

  const pick = async (file: File): Promise<void> => {
    if (port === undefined) return;
    if (maxCount !== undefined && files.length >= maxCount) return;
    if (typeof config.maxSizeMB === "number" && file.size > config.maxSizeMB * 1024 * 1024) {
      return;
    }
    const meta = await port.upload(file, { fieldKey: ctx.field.key });
    ctx.onChange([...files, meta]);
    ctx.onBlur();
  };

  if (files.length === 0 && !editable) {
    return <div data-kx-widget="uploader">{message("formRuntime.noAttachment")}</div>;
  }
  return (
    <div data-kx-widget="uploader">
      <ul>
        {files.map((file) => (
          <li key={file.fileKey} data-kx-file={file.fileKey}>
            {file.fileName}
            {editable && (
              <button
                type="button"
                aria-label={message("common.delete")}
                onClick={() => {
                  ctx.onChange(files.filter((item) => item.fileKey !== file.fileKey));
                  ctx.onBlur();
                }}
              >
                {message("common.delete")}
              </button>
            )}
          </li>
        ))}
      </ul>
      {editable && (
        <input
          type="file"
          accept={accept}
          aria-label={ctx.field.label}
          onChange={(event) => {
            const file = event.currentTarget.files?.[0];
            event.currentTarget.value = "";
            if (file) void pick(file);
          }}
        />
      )}
    </div>
  );
}
