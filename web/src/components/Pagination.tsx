export function Pagination({
  page,
  totalPages,
  totalElements,
  totalExact = true,
  onPage,
}: {
  page: number;
  totalPages: number;
  totalElements: number;
  /** false: the server stopped counting at a cap, `totalElements` is "at least" and there is always a next page. */
  totalExact?: boolean;
  onPage: (p: number) => void;
}) {
  const hasNext = page + 1 < totalPages;
  return (
    <div className="pagination">
      <button type="button" disabled={page <= 0} onClick={() => onPage(page - 1)}>
        ← Назад
      </button>
      <span data-testid="pagination-info">
        {totalExact
          ? `Страница ${page + 1} из ${Math.max(1, totalPages)} · всего ${totalElements}`
          : `Страница ${page + 1} · всего не менее ${totalElements}`}
      </span>
      <button type="button" disabled={!hasNext} onClick={() => onPage(page + 1)}>
        Вперёд →
      </button>
    </div>
  );
}
