package com.musebeauty.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class CatalogImportFileParserTest {
  private final CatalogImportFileParser parser = new CatalogImportFileParser();

  @Test void parsesCsvWithBeautyHeadersAndQuotedMultilineFields() {
    String csv = "brand,name,Slug,category,badge,description,ingredients,image_url,price,stock,option_name,option_value\n"
        + "Beauty of Joseon,Relief Sun,relief-sun,Sun care,SPF50+,\"First line\nSecond line\",Water,https://example.test/sun.jpg,10,4,Size,50ml\n";
    var file = new MockMultipartFile("file", "beauty.csv", "text/csv", csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));

    var rows = parser.parse(file);

    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).rowNumber()).isEqualTo(2);
    assertThat(rows.get(0).brand()).isEqualTo("Beauty of Joseon");
    assertThat(rows.get(0).category()).isEqualTo("Sun care");
    assertThat(rows.get(0).description()).isEqualTo("First line\nSecond line");
    assertThat(rows.get(0).optionName()).isEqualTo("Size");
    assertThat(rows.get(0).optionValue()).isEqualTo("50ml");
  }

  @Test void parsesSuppliedStyleXlsxAndSelectsProductsSheet() throws Exception {
    byte[] bytes;
    try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
      var products = workbook.createSheet("Products");
      var headers = products.createRow(0);
      String[] names = {"brand","name","Slug","category","ingredients","price","stock","option_name","option_value"};
      for (int i=0; i<names.length; i++) headers.createCell(i).setCellValue(names[i]);
      var row = products.createRow(1);
      String[] values = {"Beauty of Joseon","Relief Sun","relief-sun","Sun care","Rice extract", "10.00", "4", "Size", "50ml"};
      for (int i=0; i<values.length; i++) row.createCell(i).setCellValue(values[i]);
      var guide = workbook.createSheet("Guide");
      guide.createRow(0).createCell(0).setCellValue("not product data");
      workbook.write(out);
      bytes = out.toByteArray();
    }
    var file = new MockMultipartFile("file", "beauty.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);

    var rows = parser.parse(file);

    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).brand()).isEqualTo("Beauty of Joseon");
    assertThat(rows.get(0).ingredients()).isEqualTo("Rice extract");
    assertThat(rows.get(0).price()).isEqualTo("10.00");
  }

  @Test void rejectsPetHeaderAndUnsupportedFilesOrMissingHeaders() {
    var petHeader = new MockMultipartFile("file", "old-template.csv", "text/csv",
        "pet,name,slug,price,stock\nDog food,Product,product,1,2\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThatThrownBy(() -> parser.parse(petHeader)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("brand");
    assertThatThrownBy(() -> parser.parse(new MockMultipartFile("file", "products.xls", "", new byte[] {1})))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Only .csv and .xlsx");
    var missing = new MockMultipartFile("file", "bad.csv", "text/csv", "name,price\nProduct,1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThatThrownBy(() -> parser.parse(missing)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("brand");
  }
}
