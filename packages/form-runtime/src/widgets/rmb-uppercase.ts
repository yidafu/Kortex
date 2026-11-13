/** 金额数字 → 人民币大写（组件级展示辅助；负数/零/精度截断到分） */
export function rmbUppercase(amount: number): string {
  if (!Number.isFinite(amount)) return "";
  const digits = "零壹贰叁肆伍陆柒捌玖";
  const units = ["", "拾", "佰", "仟"];
  const groups = ["", "万", "亿", "兆"];

  const negative = amount < 0;
  const scaled = Math.round(Math.abs(amount) * 100);
  const yuan = Math.floor(scaled / 100);
  const jiao = Math.floor(scaled / 10) % 10;
  const fen = scaled % 10;

  if (yuan === 0 && jiao === 0 && fen === 0) return "零元整";

  const groupTexts: string[] = [];
  let rest = yuan;
  let groupIndex = 0;
  while (rest > 0) {
    const group = rest % 10000;
    if (group > 0) {
      let text = "";
      let g = group;
      let u = 0;
      let zeroPending = false;
      while (g > 0) {
        const digit = g % 10;
        if (digit === 0) {
          zeroPending = text !== "";
        } else {
          if (zeroPending) text = "零" + text;
          zeroPending = false;
          text = (digits[digit] ?? "") + (units[u] ?? "") + text;
        }
        g = Math.floor(g / 10);
        u += 1;
      }
      groupTexts.unshift(text + (groups[groupIndex] ?? ""));
    } else {
      const head = groupTexts[0];
      if (head && !head.startsWith("零")) groupTexts.unshift("零");
    }
    rest = Math.floor(rest / 10000);
    groupIndex += 1;
  }
  let text = groupTexts.join("") + "元";

  if (jiao === 0 && fen === 0) {
    text += "整";
  } else {
    if (jiao === 0) text += "零";
    else text += (digits[jiao] ?? "") + "角";
    if (fen > 0) text += (digits[fen] ?? "") + "分";
  }
  return (negative ? "负" : "") + text;
}
