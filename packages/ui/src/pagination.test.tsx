// Pagination 行为面（服务端分页受控语义——onChange 统一回传 (page, pageSize)，组件无本地
// 页码状态；断言语义/文案/角色而非类名，承 ui.test.tsx 口径）。
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Pagination } from "./pagination";

describe("Pagination——渲染与文案", () => {
  it("渲染 total/pageSize/page 文案与每页条数选中项", () => {
    render(<Pagination page={3} pageSize={20} total={123} onChange={() => {}} />);
    expect(screen.getByText("共 123 条")).toBeTruthy();
    expect(screen.getByText("第 3 / 7 页")).toBeTruthy();
    expect((screen.getByLabelText("每页条数") as HTMLSelectElement).value).toBe("20");
  });
});

describe("Pagination——翻页回调", () => {
  it("下一页/上一页回传 (page±1, pageSize)", () => {
    const onChange = vi.fn();
    render(<Pagination page={3} pageSize={20} total={123} onChange={onChange} />);
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenLastCalledWith(4, 20);
    fireEvent.click(screen.getByRole("button", { name: "上一页" }));
    expect(onChange).toHaveBeenCalledTimes(2);
    expect(onChange).toHaveBeenLastCalledWith(2, 20);
  });

  it("首页上一页禁用——点击不上报（下一页正向对照）", () => {
    const onChange = vi.fn();
    render(<Pagination page={1} pageSize={20} total={123} onChange={onChange} />);
    const prev = screen.getByRole("button", { name: "上一页" }) as HTMLButtonElement;
    expect(prev.disabled).toBe(true);
    fireEvent.click(prev);
    expect(onChange).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    expect(onChange).toHaveBeenCalledWith(2, 20);
  });

  it("末页下一页禁用——点击不上报（上一页正向对照）", () => {
    const onChange = vi.fn();
    render(<Pagination page={7} pageSize={20} total={123} onChange={onChange} />);
    const next = screen.getByRole("button", { name: "下一页" }) as HTMLButtonElement;
    expect(next.disabled).toBe(true);
    fireEvent.click(next);
    expect(onChange).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "上一页" }));
    expect(onChange).toHaveBeenCalledWith(6, 20);
  });
});

describe("Pagination——跳转输入", () => {
  it("非法值回弹不上报——越界/低于下界/非整数（回车与失焦双提交口）", () => {
    const onChange = vi.fn();
    render(<Pagination page={3} pageSize={20} total={123} onChange={onChange} />);
    const input = screen.getByLabelText("页码跳转") as HTMLInputElement;
    // 越界（totalPages = 7）——回车提交口
    fireEvent.change(input, { target: { value: "999" } });
    fireEvent.keyDown(input, { key: "Enter" });
    expect(onChange).not.toHaveBeenCalled();
    expect(input.value).toBe("3");
    // 低于下界——失焦提交口
    fireEvent.change(input, { target: { value: "0" } });
    fireEvent.blur(input);
    expect(onChange).not.toHaveBeenCalled();
    expect(input.value).toBe("3");
    // 非整数
    fireEvent.change(input, { target: { value: "2.5" } });
    fireEvent.blur(input);
    expect(onChange).not.toHaveBeenCalled();
    expect(input.value).toBe("3");
  });

  it("合法值提交——回车与失焦各上报一次，与当前页同值不上报", () => {
    const onChange = vi.fn();
    render(<Pagination page={3} pageSize={20} total={123} onChange={onChange} />);
    const input = screen.getByLabelText("页码跳转") as HTMLInputElement;
    fireEvent.change(input, { target: { value: "5" } });
    fireEvent.keyDown(input, { key: "Enter" });
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenLastCalledWith(5, 20);
    fireEvent.change(input, { target: { value: "2" } });
    fireEvent.blur(input);
    expect(onChange).toHaveBeenCalledTimes(2);
    expect(onChange).toHaveBeenLastCalledWith(2, 20);
    // 与当前页同值——不产生冗余请求
    fireEvent.change(input, { target: { value: "3" } });
    fireEvent.blur(input);
    expect(onChange).toHaveBeenCalledTimes(2);
  });
});

describe("Pagination——条数切换与禁用边界", () => {
  it("pageSize 切换回调 (1, newSize)", () => {
    const onChange = vi.fn();
    render(<Pagination page={3} pageSize={20} total={123} onChange={onChange} />);
    fireEvent.change(screen.getByLabelText("每页条数"), { target: { value: "50" } });
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith(1, 50);
  });

  it("total=0 全禁用——文案保留、点击/改值零回调", () => {
    const onChange = vi.fn();
    render(<Pagination page={1} pageSize={20} total={0} onChange={onChange} />);
    expect(screen.getByText("共 0 条")).toBeTruthy();
    const prev = screen.getByRole("button", { name: "上一页" }) as HTMLButtonElement;
    const next = screen.getByRole("button", { name: "下一页" }) as HTMLButtonElement;
    const input = screen.getByLabelText("页码跳转") as HTMLInputElement;
    const select = screen.getByLabelText("每页条数") as HTMLSelectElement;
    expect(prev.disabled).toBe(true);
    expect(next.disabled).toBe(true);
    expect(input.disabled).toBe(true);
    expect(select.disabled).toBe(true);
    // jsdom 对 disabled select 的 fireEvent.change 不做事件抑制（与真实浏览器不同），
    // 条数控件禁用语义以 disabled 属性断言为准；翻页钮点击抑制可断言
    fireEvent.click(prev);
    fireEvent.click(next);
    expect(onChange).not.toHaveBeenCalled();
  });

  it("单页——翻页钮禁用但跳转/条数控件保留（改条数仍触发父层请求语义）", () => {
    const onChange = vi.fn();
    render(<Pagination page={1} pageSize={10} total={5} onChange={onChange} />);
    expect(screen.getByText("第 1 / 1 页")).toBeTruthy();
    expect((screen.getByRole("button", { name: "上一页" }) as HTMLButtonElement).disabled).toBe(
      true,
    );
    expect((screen.getByRole("button", { name: "下一页" }) as HTMLButtonElement).disabled).toBe(
      true,
    );
    const input = screen.getByLabelText("页码跳转") as HTMLInputElement;
    const select = screen.getByLabelText("每页条数") as HTMLSelectElement;
    expect(input.disabled).toBe(false);
    expect(select.disabled).toBe(false);
    fireEvent.change(select, { target: { value: "20" } });
    expect(onChange).toHaveBeenCalledWith(1, 20);
  });

  it("disabled 属性全禁用", () => {
    const onChange = vi.fn();
    render(<Pagination page={3} pageSize={20} total={123} onChange={onChange} disabled />);
    expect((screen.getByRole("button", { name: "上一页" }) as HTMLButtonElement).disabled).toBe(
      true,
    );
    expect((screen.getByRole("button", { name: "下一页" }) as HTMLButtonElement).disabled).toBe(
      true,
    );
    expect((screen.getByLabelText("页码跳转") as HTMLInputElement).disabled).toBe(true);
    expect((screen.getByLabelText("每页条数") as HTMLSelectElement).disabled).toBe(true);
  });
});
