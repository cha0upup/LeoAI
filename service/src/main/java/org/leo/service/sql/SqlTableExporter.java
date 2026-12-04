package org.leo.service.sql;

import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import org.leo.core.agent.capability.SqlCapable;
import org.springframework.stereotype.Service;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 将分页结果写入工作簿，不管理导出任务的状态。 */
@Service
public final class SqlTableExporter {
    private static final int PAGE_SIZE = 1000;
    private static final int ROW_WINDOW_SIZE = 100;
    private static final int MAX_CELL_TEXT_LENGTH = 32_767;
    private static final Pattern INVALID_XML_TEXT = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uFFFE\\uFFFF]");
    private final AgentNodeSqlService sql;

    public SqlTableExporter(AgentNodeSqlService sql) {
        this.sql = sql;
    }

    public interface Progress {
        boolean stopped();
        void rowsWritten(long rows, long expectedTotal);
    }

    public long writeWorkbook(OutputStream output, SqlCapable node, Map<String, Object> connection,
                              SqlObjectRef table, List<Map<String, Object>> columns, Progress progress) throws Exception {
        if (progress.stopped()) return 0L;
        // 写入库会在关闭时生成完整工作簿。先写临时文件，暂停或失败时不发布半成品。
        Path temporary = Files.createTempFile("leo-xlsx-", ".tmp");
        try {
            long total;
            try (OutputStream staged = new BufferedOutputStream(Files.newOutputStream(temporary));
                 Workbook workbook = new Workbook(staged, "LeoAI", null)) {
                total = writeRows(node, connection, table, columns, progress, new WorkbookRows(workbook));
            }
            if (!progress.stopped()) Files.copy(temporary, output);
            return total;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @SuppressWarnings("unchecked")
    private long writeRows(SqlCapable node, Map<String, Object> connection, SqlObjectRef table,
                           List<Map<String, Object>> columns, Progress progress, WorkbookRows writer) throws Exception {
        List<String> header = columnNames(columns);
        if (!header.isEmpty()) writer.writeHeader(header);
        long totalRows = 0L;
        long expectedTotal = 0L;
        for (int page = 1; ; page++) {
            if (progress.stopped()) return totalRows;
            Map<String, Object> result = sql.queryTable(node, connection, table, page, PAGE_SIZE,
                    header, Collections.emptyList(), Collections.emptyList(), page == 1, null);
            List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
            Map<String, Object> pagination = (Map<String, Object>) result.get("pagination");
            if (pagination != null && pagination.get("total") != null) expectedTotal = longValue(pagination.get("total"));
            if (header.isEmpty()) {
                header.addAll(columnNames((List<Map<String, Object>>) result.get("columns")));
                if (!header.isEmpty() && totalRows == 0L) writer.writeHeader(header);
            }
            if (rows == null || rows.isEmpty()) break;
            for (Map<String, Object> row : rows) {
                writer.writeDataRow(header, row);
                totalRows++;
            }
            if (expectedTotal > 0L) progress.rowsWritten(totalRows, expectedTotal);
            if (rows.size() < PAGE_SIZE) break;
        }
        return totalRows;
    }

    private static List<String> columnNames(List<Map<String, Object>> columns) {
        List<String> names = new ArrayList<>();
        if (columns == null) return names;
        for (Map<String, Object> column : columns) {
            Object name = column.get("label");
            if (name == null || String.valueOf(name).isBlank()) name = column.get("name");
            if (name != null && !String.valueOf(name).isBlank()) names.add(String.valueOf(name));
        }
        return names;
    }

    private static final class WorkbookRows {
        private final Workbook workbook;
        private Worksheet sheet;
        private List<String> header = List.of();
        private int sheetNumber;
        private int nextRow;

        private WorkbookRows(Workbook workbook) {
            this.workbook = workbook;
            addSheet();
        }

        private void writeHeader(List<String> columns) throws IOException {
            header = List.copyOf(columns);
            appendHeader();
        }

        private void writeDataRow(List<String> columns, Map<String, Object> values) throws IOException {
            if (nextRow == Worksheet.MAX_ROWS) {
                sheet.finish();
                addSheet();
                appendHeader();
            }
            int row = createRow(columns.size());
            for (int column = 0; column < columns.size(); column++) {
                Object value = values.get(columns.get(column));
                writeText(row, column, value == null ? "" : String.valueOf(value));
            }
        }

        private void addSheet() {
            sheetNumber++;
            sheet = workbook.newWorksheet(sheetNumber == 1 ? "数据" : "数据 " + sheetNumber);
            nextRow = 0;
        }

        private void appendHeader() throws IOException {
            int row = createRow(header.size());
            for (int column = 0; column < header.size(); column++) {
                writeText(row, column, header.get(column));
            }
        }

        private int createRow(int columnCount) throws IOException {
            if (columnCount > Worksheet.MAX_COLS) {
                throw new IllegalArgumentException("导出列数超过 XLSX 工作表上限");
            }
            if (nextRow != 0 && nextRow % ROW_WINDOW_SIZE == 0) sheet.flush();
            int row = nextRow++;
            if (columnCount == 0) sheet.inlineString(row, 0, (String) null);
            return row;
        }

        private void writeText(int row, int column, String text) {
            if (text.length() > MAX_CELL_TEXT_LENGTH) {
                throw new IllegalArgumentException("The maximum length of cell contents (text) is "
                        + MAX_CELL_TEXT_LENGTH + " characters");
            }
            // 沿用旧导出的非法字符替换规则；内联文本保留精度，且不会被解释成公式。
            sheet.inlineString(row, column, INVALID_XML_TEXT.matcher(text).replaceAll("?"));
        }
    }

    private static long longValue(Object value) {
        if (value instanceof Number number) return number.longValue();
        try { return Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException ignored) { return 0L; }
    }
}
