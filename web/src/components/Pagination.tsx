export function Pagination({
  page,
  totalPages,
  totalElements,
  onPage,
}: {
  page: number;
  totalPages: number;
  totalElements: number;
  onPage: (p: number) => void;
}) {
  return (
    <div className="pagination">
      <button type="button" disabled={page <= 0} onClick={() => onPage(page - 1)}>
        ← Назад
      </button>
      <span>
        Страница {page + 1} из {Math.max(1, totalPages)} · всего {totalElements}
      </span>
      <button type="button" disabled={page + 1 >= totalPages} onClick={() => onPage(page + 1)}>
        Вперёд →
      </button>
    </div>
  );
}
