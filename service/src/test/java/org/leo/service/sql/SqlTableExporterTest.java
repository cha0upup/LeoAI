package org.leo.service.sql;

import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.leo.core.agent.capability.SqlCapable;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SqlTableExporterTest {
    private final AgentNodeSqlService sql = mock(AgentNodeSqlService.class);
    private final SqlCapable node = mock(SqlCapable.class);
    private final SqlObjectRef table = SqlObjectRef.table("app", "public", "orders");
    private final SqlTableExporter exporter = new SqlTableExporter(sql);
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final RecordingProgress progress = new RecordingProgress();

    @Test void preservesColumnLabelsOrderingUnicodeAndEmptyCells() throws Exception {
        var columns = List.<Map<String, Object>>of(Map.of("label", " ", "name", "id"),
                Map.of("label", "display", "name", "hidden"), Map.of("name", "empty"), Map.of("ignored", true));
        var row = new LinkedHashMap<String, Object>();
        row.put("display", "中文,\"quoted\"\nnext"); row.put("id", 7); row.put("empty", null);
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of("rows", List.of(row), "pagination", Map.of("total", "1")));
        assertEquals(1, exporter.writeWorkbook(output, node, Map.of(), table, columns, progress));
        try (var workbook = readWorkbook()) {
            var sheet = workbook.getSheetAt(0);
            assertEquals("id", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("display", sheet.getRow(0).getCell(1).getStringCellValue());
            assertEquals("empty", sheet.getRow(0).getCell(2).getStringCellValue());
            assertEquals("7", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("中文,\"quoted\"\nnext", sheet.getRow(1).getCell(1).getStringCellValue());
            assertEquals("", sheet.getRow(1).getCell(2).getStringCellValue());
        }
        assertEquals(List.of(List.of(1L, 1L)), progress.updates);
        verify(sql).queryTable(node, Map.of(), table, 1, 1000, List.of("id", "display", "empty"),
                List.of(), List.of(), true, null);
    }

    @Test void learnsMissingHeadersFromTheFirstPageExactlyOnce() throws Exception {
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of("columns", List.of(Map.of("name", "id")), "rows", List.of(Map.of("id", 1))));
        assertEquals(1, exporter.writeWorkbook(output, node, Map.of(), table, null, progress));
        try (var workbook = readWorkbook()) {
            var sheet = workbook.getSheetAt(0);
            assertEquals("id", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("1", sheet.getRow(1).getCell(0).getStringCellValue());
        }
        assertTrue(progress.updates.isEmpty());
    }

    @Test void preservesTextPrecisionFormulaLikeValuesAndWhitespace() throws Exception {
        var rows = List.of(Map.of("value", " \t中文\r\n😀 <>& \"  "), Map.of("value", 9007199254740993L),
                Map.of("value", "000123"), Map.of("value", "=1+1"), Map.of("value", "a\0b"));
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of("rows", rows));
        assertEquals(5, exporter.writeWorkbook(output, node, Map.of(), table, List.of(Map.of("name", "value")), progress));
        try (var workbook = readWorkbook()) {
            var sheet = workbook.getSheetAt(0);
            var expected = List.of(" \t中文\r\n😀 <>& \"  ", "9007199254740993", "000123", "=1+1", "a?b");
            for (int i = 0; i < expected.size(); i++) {
                var cell = sheet.getRow(i + 1).getCell(0);
                assertEquals(CellType.STRING, cell.getCellType());
                assertEquals(expected.get(i), cell.getStringCellValue());
            }
        }
    }

    @Test void rejectsOverlongCellTextWithoutPublishingOutput() throws Exception {
        var oversizedText = "x".repeat(SpreadsheetVersion.EXCEL2007.getMaxTextLength() + 1);
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of("rows", List.of(Map.of("value", oversizedText))));
        assertThrows(IllegalArgumentException.class,
                () -> exporter.writeWorkbook(output, node, Map.of(), table, List.of(Map.of("name", "value")), progress));
        assertEquals(0, output.size());
    }

    @Test void streamsFullPagesAndRequestsTheTotalOnlyOnTheFirstPage() throws Exception {
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenAnswer(call -> call.<Integer>getArgument(3) == 1
                        ? Map.of("rows", Collections.nCopies(1000, Map.of("id", 1)), "pagination", Map.of("total", 1001))
                        : Map.of("rows", List.of(Map.of("id", 2))));
        assertEquals(1001, exporter.writeWorkbook(output, node, Map.of(), table, List.of(Map.of("name", "id")), progress));
        try (var workbook = readWorkbook()) {
            var sheet = workbook.getSheetAt(0);
            assertEquals(1002, sheet.getPhysicalNumberOfRows());
            assertEquals("2", sheet.getRow(1001).getCell(0).getStringCellValue());
        }
        assertEquals(List.of(List.of(1000L, 1001L), List.of(1001L, 1001L)), progress.updates);
        verify(sql).queryTable(node, Map.of(), table, 1, 1000, List.of("id"), List.of(), List.of(), true, null);
        verify(sql).queryTable(node, Map.of(), table, 2, 1000, List.of("id"), List.of(), List.of(), false, null);
    }

    @Test void emitsHeadersForAnEmptyTable() throws Exception {
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of());
        assertEquals(0, exporter.writeWorkbook(output, node, Map.of(), table, List.of(Map.of("name", "id")), progress));
        try (var workbook = readWorkbook()) {
            var sheet = workbook.getSheetAt(0);
            assertEquals(1, sheet.getPhysicalNumberOfRows());
            assertEquals("id", sheet.getRow(0).getCell(0).getStringCellValue());
        }
    }

    @Test void startsAnotherSheetAtTheExcelRowLimitAndRepeatsTheHeader(@TempDir Path tempDir) throws Exception {
        int maxRows = SpreadsheetVersion.EXCEL2007.getMaxRows();
        var fullPage = Collections.nCopies(1000, Map.of("id", "row"));
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenAnswer(call -> {
                    int page = call.getArgument(3);
                    if (page <= maxRows / 1000) return Map.of("rows", fullPage);
                    var lastPage = new ArrayList<>(Collections.nCopies(maxRows % 1000 - 1, Map.of("id", "row")));
                    lastPage.add(Map.of("id", "next sheet"));
                    return Map.of("rows", lastPage);
                });
        Path file = tempDir.resolve("large.xlsx");
        try (var stream = Files.newOutputStream(file)) {
            assertEquals(maxRows, exporter.writeWorkbook(stream, node, Map.of(), table,
                    List.of(Map.of("name", "id")), progress));
        }
        try (var zip = new ZipFile(file.toFile())) {
            var xmlFactory = XMLInputFactory.newFactory();
            try (var first = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml"))) {
                // 逐行读取边界测试的文件，避免在测试中把百万行工作表全部加载到内存。
                var reader = xmlFactory.createXMLStreamReader(first);
                try {
                    int lastRow = 0;
                    while (reader.hasNext()) {
                        if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals("row")) {
                            lastRow = Integer.parseInt(reader.getAttributeValue(null, "r"));
                        }
                    }
                    assertEquals(maxRows, lastRow);
                } finally {
                    reader.close();
                }
            }
            try (var second = zip.getInputStream(zip.getEntry("xl/worksheets/sheet2.xml"))) {
                var reader = xmlFactory.createXMLStreamReader(second);
                try {
                    var cells = new ArrayList<String>();
                    while (reader.hasNext()) {
                        if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals("t")) {
                            cells.add(reader.getElementText());
                        }
                    }
                    assertEquals(List.of("id", "next sheet"), cells);
                } finally {
                    reader.close();
                }
            }
        }
    }

    @Test void observesPauseBeforeQueryingOrRequestingTheNextPage() throws Exception {
        progress.stopped = true;
        assertEquals(0, exporter.writeWorkbook(output, node, Map.of(), table, List.of(), progress));
        verifyNoInteractions(sql);
        progress.stopped = false; progress.stopAfterUpdate = true;
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of("rows", Collections.nCopies(1000, Map.of("id", 1)), "pagination", Map.of("total", 2000)));
        assertEquals(1000, exporter.writeWorkbook(output, node, Map.of(), table, List.of(Map.of("name", "id")), progress));
        assertEquals(0, output.size());
        verify(sql, times(1)).queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull());
    }

    @Test void propagatesQueryFailuresWithoutPublishingAlreadyWrittenRows() throws Exception {
        var failure = new IllegalStateException("fixture query failed");
        when(sql.queryTable(any(), anyMap(), any(), anyInt(), anyInt(), anyList(), anyList(), anyList(), anyBoolean(), isNull()))
                .thenReturn(Map.of("rows", Collections.nCopies(1000, Map.of("id", 1))))
                .thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> exporter.writeWorkbook(output, node, Map.of(), table, List.of(Map.of("name", "id")), progress)));
        assertTrue(progress.updates.isEmpty());
        assertEquals(0, output.size());
    }

    private Workbook readWorkbook() throws Exception {
        return WorkbookFactory.create(new ByteArrayInputStream(output.toByteArray()));
    }

    private static final class RecordingProgress implements SqlTableExporter.Progress {
        boolean stopped, stopAfterUpdate;
        final List<List<Long>> updates = new ArrayList<>();
        @Override public boolean stopped() { return stopped; }
        @Override public void rowsWritten(long rows, long expectedTotal) {
            updates.add(List.of(rows, expectedTotal));
            if (stopAfterUpdate) stopped = true;
        }
    }
}
