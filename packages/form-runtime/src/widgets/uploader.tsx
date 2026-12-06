/**
 * 附件字段（attachment 默认组件）：注入 fileTransfer 端口时提供文件选取 → 上传
 * （约束取 fieldConfig 的 maxCount / maxSizeMB / allowedExtensions，M11 §4.4 声明）；
 * 未注入或只读视角退化为纯附件清单，不白屏。
 */

import * as stylex from "@stylexjs/stylex";
import { Input, LinkButton } from "@kortex/ui";
import { useRef } from "react";
import type { UploadedFileMeta, WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { widgetStyles } from "./widget-layout";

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
  const fileRef = useRef<HTMLInputElement>(null);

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
    <div data-kx-widget="uploader" {...stylex.props(widgetStyles.column)}>
      <ul {...stylex.props(widgetStyles.fileList)}>
        {files.map((file) => (
          <li
            key={file.fileKey}
            data-kx-file={file.fileKey}
            {...stylex.props(widgetStyles.fileItem)}
          >
            {file.fileName}
            {editable && (
              <LinkButton
                tone="danger"
                aria-label={message("common.delete")}
                onClick={() => {
                  ctx.onChange(files.filter((item) => item.fileKey !== file.fileKey));
                  ctx.onBlur();
                }}
              >
                {message("common.delete")}
              </LinkButton>
            )}
          </li>
        ))}
      </ul>
      {editable && (
        // 隐藏的文件选择位：经程序化 click 唤起；选中即读 files 并复位（同一文件可重选）
        <Input
          ref={fileRef}
          type="file"
          accept={accept}
          ariaLabel={ctx.field.label}
          value=""
          className={stylex.props(widgetStyles.hidden).className}
          onChange={() => {
            const file = fileRef.current?.files?.[0];
            if (fileRef.current) fileRef.current.value = "";
            if (file) void pick(file);
          }}
        />
      )}
    </div>
  );
}
