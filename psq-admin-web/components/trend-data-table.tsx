import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table';

export function TrendDataTable({
  label,
  rows,
}: {
  label: string;
  rows: Array<{ date: string; value: number }>;
}) {
  if (rows.length === 0) return null;
  const sortedRows = [...rows].sort((left, right) => right.date.localeCompare(left.date));

  return (
    <div className="mt-4 overflow-hidden rounded-xl border border-primary/10 bg-white/25">
      <Table aria-label={`近 14 日${label}明细`}>
        <TableHeader className="bg-primary/[0.04]">
          <TableRow className="border-primary/10 hover:bg-transparent">
            <TableHead className="px-4 text-xs text-muted-foreground" scope="col">
              日期
            </TableHead>
            <TableHead className="px-4 text-right text-xs text-muted-foreground" scope="col">
              {label}
            </TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {sortedRows.map((row) => (
            <TableRow className="border-primary/[0.06] hover:bg-primary/[0.03]" key={row.date}>
              <TableCell className="px-4 py-2 text-xs tabular-nums text-muted-foreground">
                {row.date}
              </TableCell>
              <TableCell className="px-4 py-2 text-right text-sm font-semibold tabular-nums">
                {row.value.toLocaleString('zh-CN')}
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  );
}
