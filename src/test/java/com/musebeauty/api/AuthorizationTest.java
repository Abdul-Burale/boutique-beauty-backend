package com.musebeauty.api;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;

@WebMvcTest(ApiController.class)
@Import({SecurityConfig.class,ApiErrors.class})
@TestPropertySource(properties={"app.supabase.issuer-uri=https://project-ref.supabase.co/auth/v1","app.supabase.jwks-uri=https://project-ref.supabase.co/auth/v1/.well-known/jwks.json","app.supabase.audience=authenticated"})
class AuthorizationTest {
  @Autowired MockMvc mvc;
  @MockBean JdbcTemplate db;
  @MockBean CustomerProfileService profiles;
  @MockBean JwtDecoder decoder;
  @MockBean SupabaseStorageService storage;
  @MockBean ProductImportService productImport;

  @Test void customerDataRequiresSupabaseToken() throws Exception { mvc.perform(get("/api/account/me")).andExpect(status().isUnauthorized()); }
  @Test void adminEndpointsRequireSupabaseToken() throws Exception { mvc.perform(get("/api/admin/products")).andExpect(status().isUnauthorized()); }
  @Test void adminContentEndpointsRequireSupabaseToken() throws Exception {
    mvc.perform(get("/api/admin/content/pages")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/admin/content/pages").contentType("application/json").content("{}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(put("/api/admin/content/storefront").contentType("application/json").content("{}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(delete("/api/admin/content/pages/1")).andExpect(status().isUnauthorized());
  }
  @Test @WithMockUser(roles="CUSTOMER") void customerCannotAccessAdminContent() throws Exception {
    mvc.perform(get("/api/admin/content/pages")).andExpect(status().isForbidden());
    mvc.perform(post("/api/admin/content/pages").contentType("application/json").content("{}"))
        .andExpect(status().isForbidden());
    mvc.perform(put("/api/admin/content/storefront").contentType("application/json").content("{}"))
        .andExpect(status().isForbidden());
  }
  @Test void publicContentPagesDoNotRequireAuthentication() throws Exception {
    org.mockito.Mockito.doReturn(List.of()).when(db).query(anyString(), any(RowMapper.class));
    mvc.perform(get("/api/content/pages")).andExpect(status().isOk());
  }
  @Test @WithMockUser(roles="ADMIN") void contentPageRejectsHtmlMarkup() throws Exception {
    mvc.perform(post("/api/admin/content/pages").contentType("application/json")
        .content("{\"title\":\"Ingredients\",\"slug\":\"ingredients\",\"body\":\"<script>alert(1)</script>\",\"published\":false,\"displayOrder\":0}"))
        .andExpect(status().isBadRequest());
  }
  @Test @WithMockUser(roles="CUSTOMER") void customerCannotAccessAdminCatalog() throws Exception { mvc.perform(get("/api/admin/products")).andExpect(status().isForbidden()); }
  @Test void catalogueImportRequiresAdminToken() throws Exception {
    mvc.perform(post("/api/admin/products/import").contentType("application/json").content("{\"rows\":[]}"))
        .andExpect(status().isUnauthorized());
  }
  @Test @WithMockUser(roles="CUSTOMER") void customerCannotImportCatalogue() throws Exception {
    mvc.perform(post("/api/admin/products/import").contentType("application/json").content("{\"rows\":[]}"))
        .andExpect(status().isForbidden());
  }
  @Test void fileImportRequiresAdminToken() throws Exception {
    var file = new MockMultipartFile("file", "products.csv", "text/csv", "brand,name,slug,price,stock\nBrand,Name,name,1,0\n".getBytes());
    mvc.perform(multipart("/api/admin/products/import-file").file(file)).andExpect(status().isUnauthorized());
  }
  @Test @WithMockUser(roles="CUSTOMER") void customerCannotUploadCatalogueFile() throws Exception {
    var file = new MockMultipartFile("file", "products.csv", "text/csv", "brand,name,slug,price,stock\nBrand,Name,name,1,0\n".getBytes());
    mvc.perform(multipart("/api/admin/products/import-file").file(file)).andExpect(status().isForbidden());
  }
  @Test @WithMockUser(roles="ADMIN") void adminCanUploadCatalogueFile() throws Exception {
    var file = new MockMultipartFile("file", "products.csv", "text/csv", "brand,name,slug,price,stock\nBrand,Name,name,1,0\n".getBytes());
    when(productImport.importRows(anyList())).thenReturn(List.of());
    mvc.perform(multipart("/api/admin/products/import-file").file(file)).andExpect(status().isOk());
    verify(productImport).importRows(argThat(rows -> rows.size() == 1 && rows.get(0).brand().equals("Brand")));
  }
  @Test @WithMockUser(roles="ADMIN") void jsonImportAcceptsBeautyBrandContractAndReturnsPerRowResult() throws Exception {
    when(productImport.importRows(anyList())).thenReturn(List.of(new ProductImportService.Result(
        2,"success","123456789012",42L,"https://storage.example/products/image.png",List.of())));
    mvc.perform(post("/api/admin/products/import").contentType("application/json").content("""
        {"rows":[{"rowNumber":2,"slug":"rose-serum","name":"Rose Serum","description":"Hydrating",
        "brand":"Muse Beauty","category":"serums","price":"19.95","stock":"12","weightGrams":"50",
        "badge":"New","featured":"true","imageUrl":"https://images.example/rose.png","imageAlt":"Bottle"}]}
        """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.results[0].status").value("success"))
        .andExpect(jsonPath("$.results[0].sku").value("123456789012"))
        .andExpect(jsonPath("$.results[0].productId").value(42))
        .andExpect(jsonPath("$.results[0].imageUrl").value("https://storage.example/products/image.png"))
        .andExpect(jsonPath("$.results[0].errors").isArray());
    verify(productImport).importRows(argThat(rows -> rows.size() == 1 && rows.get(0).brand().equals("Muse Beauty")
        && rows.get(0).category().equals("serums") && rows.get(0).weightGrams().equals("50")));
  }
  @Test @WithMockUser(roles="CUSTOMER") void customerCannotRequestProductImageUpload() throws Exception {
    mvc.perform(post("/api/admin/storage/product-images/upload-url").contentType("application/json").content("{\"contentType\":\"image/png\"}")).andExpect(status().isForbidden());
  }
  @Test @WithMockUser(roles="ADMIN") void adminCanRequestProductImageUpload() throws Exception {
    when(storage.createProductImageUpload("image/png")).thenReturn(java.util.Map.of("bucket","product-images","path","products/example.png","signedUrl","https://example/signed"));
    mvc.perform(post("/api/admin/storage/product-images/upload-url").contentType("application/json").content("{\"contentType\":\"image/png\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.path").value("products/example.png"));
  }
  @Test @WithMockUser(roles="ADMIN") void unsupportedImageTypesAreRejected() throws Exception {
    mvc.perform(post("/api/admin/storage/product-images/upload-url").contentType("application/json").content("{\"contentType\":\"image/svg+xml\"}"))
        .andExpect(status().isBadRequest());
  }
  @Test @WithMockUser(roles="CUSTOMER") void customerCannotEditProductVariant() throws Exception {
    mvc.perform(put("/api/admin/products/7/variants/15").contentType("application/json")
        .content("{\"optionName\":\"Size\",\"optionValue\":\"30ml\",\"priceMinor\":1299}"))
        .andExpect(status().isForbidden());
  }
  @Test @WithMockUser(roles="ADMIN") void adminCanEditVariantWithoutChangingBackendSku() throws Exception {
    when(db.queryForList(contains("select sku from product_variants"), any(Object[].class))).thenReturn(List.of(java.util.Map.of("sku","123456789012")));
    when(db.update(contains("update product_variants set option_name="), any(Object[].class))).thenReturn(1);
    mvc.perform(put("/api/admin/products/7/variants/15").contentType("application/json")
        .content("{\"sku\":\"999999999999\",\"optionName\":\"Size\",\"optionValue\":\"30ml\",\"priceMinor\":1299}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.variantId").value(15))
        .andExpect(jsonPath("$.sku").value("123456789012"))
        .andExpect(jsonPath("$.priceMinor").value(1299));
  }
  @Test @WithMockUser(roles="ADMIN") void invalidVariantUpdateIsRejected() throws Exception {
    mvc.perform(put("/api/admin/products/7/variants/15").contentType("application/json")
        .content("{\"optionName\":\"\",\"optionValue\":\"30ml\",\"priceMinor\":1299}"))
        .andExpect(status().isBadRequest());
  }
  @Test @WithMockUser(roles="ADMIN") void adminsCanReadAdminCatalog() throws Exception {
    when(db.queryForList(anyString(),any(Object[].class))).thenReturn(List.of());
    when(db.queryForObject(contains("select count(*) from products"),eq(Long.class))).thenReturn(0L);
    mvc.perform(get("/api/admin/products")).andExpect(status().isOk());
  }
}
