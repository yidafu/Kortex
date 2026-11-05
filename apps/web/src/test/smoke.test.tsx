import { initLocale } from "@kortex/i18n";
import { render, screen } from "@testing-library/react";
import { beforeAll, describe, expect, it } from "vitest";
import { HomePage } from "../pages/home";

describe("HomePage 冒烟", () => {
  beforeAll(async () => {
    await initLocale();
  });

  it("渲染标题与脚手架就绪文案", () => {
    render(<HomePage />);
    expect(screen.getByRole("heading", { level: 1 })).toBeInTheDocument();
    expect(screen.getByText(/脚手架就绪/)).toBeInTheDocument();
  });
});
