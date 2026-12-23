import type { ReactNode } from "react";

export interface GridColumn {
  name: string;
  type?: string;
  key?: boolean;
}

interface Props {
  columns: GridColumn[];
  rows: (string | null)[][];
  /** Cells that were shortened (long text, binary) – shown faded. */
  cut?: boolean[][];
  sort?: string | null;
  descending?: boolean;
  onSort?: (column: string) => void;
  onRow?: (index: number) => void;
  empty?: ReactNode;
}

/** A plain table of database values: NULL shown as such, long values cut, wide tables scroll sideways. */
export default function DataGrid({ columns, rows, cut, sort, descending, onSort, onRow, empty }: Props) {
  return (
    <div className="table-wrap data-grid">
      <table className="table">
        <thead>
          <tr>
            {columns.map((c) => (
              <th key={c.name} title={c.type}>
                {onSort ? (
                  <button className="sort" onClick={() => onSort(c.name)}>
                    {c.key && <span className="pk" title="Primärschlüssel">#</span>}
                    {c.name}
                    {sort === c.name && <span className="dir">{descending ? " ↓" : " ↑"}</span>}
                  </button>
                ) : (
                  c.name
                )}
                {c.type && <span className="col-type">{c.type}</span>}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 && (
            <tr>
              <td colSpan={Math.max(1, columns.length)} className="muted">
                {empty ?? "Keine Zeilen"}
              </td>
            </tr>
          )}
          {rows.map((row, i) => (
            <tr key={i} className={onRow ? "clickable" : undefined} onClick={onRow ? () => onRow(i) : undefined}>
              {row.map((value, j) => (
                <td key={j} className={value === null ? "null" : cut?.[i]?.[j] ? "cut" : undefined} title={value ?? "NULL"}>
                  {value === null ? "NULL" : value.length > 120 ? value.slice(0, 120) + "…" : value}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
