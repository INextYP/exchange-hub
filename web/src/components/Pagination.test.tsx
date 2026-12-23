import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Pagination } from "./Pagination";

describe("Pagination", () => {
  it("shows the exact count and the number of pages", () => {
    render(<Pagination page={0} totalPages={3} totalElements={42} onPage={() => {}} />);
    expect(screen.getByTestId("pagination-info").textContent).toBe("Страница 1 из 3 · всего 42");
  });

  it("with a capped count says 'at least', never a page total, and still goes forward", () => {
    const onPage = vi.fn();
    render(<Pagination page={49} totalPages={51} totalElements={1001} totalExact={false} onPage={onPage} />);
    expect(screen.getByTestId("pagination-info").textContent).toBe("Страница 50 · всего не менее 1001");
    fireEvent.click(screen.getByText(/Вперёд/));
    expect(onPage).toHaveBeenCalledWith(50);
  });

  it("does not go past the last page of an exact list", () => {
    render(<Pagination page={2} totalPages={3} totalElements={42} onPage={() => {}} />);
    expect((screen.getByText(/Вперёд/) as HTMLButtonElement).disabled).toBe(true);
  });
});
