package com.musebeauty.api;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
class CatalogImportFileParser {
  List<ProductImportService.Row> parse(MultipartFile file) {
    if (file == null || file.isEmpty()) throw new IllegalArgumentException("Choose a non-empty CSV or XLSX file.");
    String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
    try {
      if (name.endsWith(".csv")) return parseCsv(file.getBytes());
      if (name.endsWith(".xlsx")) return parseXlsx(file.getBytes());
    } catch (IOException e) {
      throw new IllegalArgumentException("The uploaded file could not be read.");
    }
    throw new IllegalArgumentException("Only .csv and .xlsx files are supported.");
  }

  private List<ProductImportService.Row> parseCsv(byte[] bytes) throws IOException {
    try (CSVParser parser = CSVFormat.DEFAULT.builder().setIgnoreEmptyLines(true).setTrim(false).get()
        .parse(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
      var records = parser.getRecords();
      if (records.isEmpty()) throw new IllegalArgumentException("The file has no header row.");
      List<String> headers = new ArrayList<>();
      records.get(0).forEach(headers::add);
      Map<String,Integer> columns = columns(headers);
      List<ProductImportService.Row> rows = new ArrayList<>();
      for (int i=1; i<records.size(); i++) {
        var record = records.get(i);
        List<String> cells = new ArrayList<>();
        for (int c=0; c<headers.size(); c++) cells.add(c < record.size() ? record.get(c) : "");
        if (cells.stream().allMatch(String::isBlank)) continue;
        rows.add(row(i+1, columns, cells));
      }
      return rows;
    }
  }

  private List<ProductImportService.Row> parseXlsx(byte[] bytes) throws IOException {
    try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
      if (workbook.getNumberOfSheets() == 0) throw new IllegalArgumentException("The workbook has no sheets.");
      var sheet = workbook.getSheet("Products") != null ? workbook.getSheet("Products") : workbook.getSheetAt(0);
      Row header = sheet.getRow(sheet.getFirstRowNum());
      if (header == null) throw new IllegalArgumentException("The worksheet has no header row.");
      DataFormatter formatter = new DataFormatter(Locale.ROOT);
      List<String> headers = new ArrayList<>();
      for (int c=0; c<header.getLastCellNum(); c++) headers.add(formatter.formatCellValue(header.getCell(c)));
      Map<String,Integer> columns = columns(headers);
      List<ProductImportService.Row> rows = new ArrayList<>();
      for (int r=header.getRowNum()+1; r<=sheet.getLastRowNum(); r++) {
        Row source = sheet.getRow(r);
        if (source == null) continue;
        List<String> cells = new ArrayList<>();
        for (int c=0; c<headers.size(); c++) cells.add(formatter.formatCellValue(source.getCell(c)));
        if (cells.stream().allMatch(String::isBlank)) continue;
        rows.add(row(r+1, columns, cells));
      }
      return rows;
    }
  }

  private Map<String,Integer> columns(List<String> headers) {
    Map<String,Integer> columns = new HashMap<>();
    for (int i=0; i<headers.size(); i++) columns.put(normalize(headers.get(i)), i);
    if (!columns.containsKey("brand") || !columns.containsKey("name")
        || !columns.containsKey("slug") || !columns.containsKey("price") || !columns.containsKey("stock")) {
      throw new IllegalArgumentException("The file must include brand, name, Slug, price, and stock columns.");
    }
    return columns;
  }

  private ProductImportService.Row row(int rowNumber, Map<String,Integer> columns, List<String> cells) {
    return new ProductImportService.Row(rowNumber, get(cells,columns,"slug"), get(cells,columns,"name"),
        get(cells,columns,"description"), get(cells,columns,"brand"), get(cells,columns,"category"),
        get(cells,columns,"price"), get(cells,columns,"stock"), get(cells,columns,"weight grams","weight_grams"),
        get(cells,columns,"badge"), get(cells,columns,"featured"), get(cells,columns,"image url","image_url"),
        get(cells,columns,"image alt","image_alt"), get(cells,columns,"ingredients"),
        get(cells,columns,"option name","option_name"), get(cells,columns,"option value","option_value"));
  }

  private String get(List<String> cells, Map<String,Integer> columns, String... names) {
    for (String name : names) {
      Integer index = columns.get(normalize(name));
      if (index != null && index < cells.size()) return cells.get(index);
    }
    return "";
  }
  private String normalize(String value) { return value == null ? "" : value.replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT).replaceAll("[ _]+", " "); }
}
