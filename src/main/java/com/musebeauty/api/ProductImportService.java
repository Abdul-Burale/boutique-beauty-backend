package com.musebeauty.api;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ProductImportService {
  private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/avif");
  private static final SecureRandom SKU_RANDOM = new SecureRandom();
  private final JdbcTemplate db;
  private final SupabaseStorageService storage;
  private final TransactionTemplate transactions;
  private final int maxRows;
  private final int maxImageBytes;

  ProductImportService(JdbcTemplate db, SupabaseStorageService storage, org.springframework.transaction.PlatformTransactionManager transactionManager,
      @Value("${app.catalog-import.max-rows:500}") int maxRows,
      @Value("${app.catalog-import.max-image-bytes:5242880}") int maxImageBytes) {
    this.db = db; this.storage = storage; this.transactions = new TransactionTemplate(transactionManager); this.maxRows = maxRows; this.maxImageBytes=maxImageBytes;
  }

  record Row(int rowNumber, String slug, String name, String description,
      String brand, String category,
      String price, String stock, String weightGrams, String badge, String featured, String imageUrl, String imageAlt,
      String ingredients, String optionName, String optionValue) {
    Row(int rowNumber, String slug, String name, String description, String brand, String category,
        String price, String stock, String weightGrams, String badge, String featured, String imageUrl, String imageAlt) {
      this(rowNumber,slug,name,description,brand,category,price,stock,weightGrams,badge,featured,imageUrl,imageAlt,null,null,null);
    }
  }
  record Error(String field, String code, String message) {}
  record Result(int rowNumber, String status, String sku, Long productId, String imageUrl, List<Error> errors) {}

  List<Result> importRows(List<Row> rows) {
    if (rows == null) throw new IllegalArgumentException("rows is required");
    if (rows.size() > maxRows) throw new IllegalArgumentException("Import contains more than " + maxRows + " rows");
    List<Result> results = new ArrayList<>();
    Set<Integer> rowNumbers = new HashSet<>();
    for (Row row : rows) {
      if (row == null) {
        results.add(new Result(0, "failure", null, null, null, List.of(new Error("row", "ROW_INVALID", "Row is missing."))));
        continue;
      }
      int rowNumber = row.rowNumber() > 0 ? row.rowNumber() : results.size() + 2;
      if (!rowNumbers.add(rowNumber)) {
        results.add(failure(rowNumber, "rowNumber", "ROW_NUMBER_DUPLICATE", "CSV row number is repeated."));
        continue;
      }
      List<Error> errors = validate(row);
      String slug = value(row.slug());
      Long categoryId = resolveCategoryId(row.category(), errors);
      Integer priceMinor = parseMoney(row.price(), errors);
      Integer stock = parseInteger(row.stock(), "stock", 0, 1_000_000, errors);
      Integer weightGrams = optionalInteger(row.weightGrams(), "weightGrams", 0, 1_000_000, errors);
      Boolean featured = parseBoolean(row.featured(), errors);
      if (!errors.isEmpty()) { results.add(new Result(rowNumber,"failure",null,null,null,List.copyOf(errors))); continue; }
      if (db.queryForObject("select count(*) from products where slug=?", Integer.class, slug) > 0) {
        results.add(failure(rowNumber,"slug","DUPLICATE_SLUG","A product with this slug already exists.")); continue;
      }
      String cloudUrl = null;
      if (!value(row.imageUrl()).isBlank()) {
        try {
          DownloadedImage image = downloadImage(value(row.imageUrl()));
          cloudUrl = storage.uploadImportedProductImage(image.bytes(), image.contentType());
        } catch (ImageImportException ex) {
          results.add(failure(rowNumber,"imageUrl",ex.code,ex.getMessage())); continue;
        } catch (IllegalStateException ex) {
          results.add(failure(rowNumber,"imageUrl","IMAGE_STORAGE_FAILED",ex.getMessage())); continue;
        }
      }
      final Long finalCategoryId = categoryId;
      final String finalCloudUrl = cloudUrl;
      try {
        Created created = transactions.execute(status -> {
          Long productId = insertId("insert into products(brand,name,slug,description,ingredients,image_url,image_alt,tag,category_id,weight_grams,featured) values(?,?,?,?,?,?,?,?,?,?,?)",
              value(row.brand()), value(row.name()), slug, blankNull(row.description()), blankNull(row.ingredients()), finalCloudUrl,
              blankNull(row.imageAlt()), blankNull(row.badge()), finalCategoryId, weightGrams, featured);
          String sku = generateUniqueSku();
          Long variant = insertId("insert into product_variants(product_id,sku,option_name,option_value,price_minor) values(?,?,?,?,?)",
              productId, sku, defaultValue(row.optionName(), "Standard"), defaultValue(row.optionValue(), "One size"), priceMinor);
          db.update("insert into inventory(variant_id,quantity) values(?,?)", variant, stock);
          return new Created(productId, sku);
        });
        results.add(new Result(rowNumber,"success",created.sku(),created.productId(),finalCloudUrl,List.of()));
      } catch (DuplicateKeyException ex) {
        boolean slugExists = db.queryForObject("select count(*) from products where slug=?", Integer.class, slug) > 0;
        results.add(slugExists
            ? failure(rowNumber,"slug","DUPLICATE_SLUG","A product with this slug already exists.")
            : failure(rowNumber,"sku","SKU_GENERATION_FAILED","A unique SKU could not be generated for this product. Retry the row."));
      } catch (RuntimeException ex) {
        results.add(failure(rowNumber,"row","PRODUCT_CREATE_FAILED","Product could not be created. Check its values and try again."));
      }
    }
    return results;
  }

  private List<Error> validate(Row row) {
    List<Error> errors = new ArrayList<>();
    required(row.brand(),"brand",100,errors); required(row.name(),"name",180,errors);
    String slug = value(row.slug());
    if (slug.isBlank() || slug.length()>200 || !slug.matches("[a-z0-9]+(?:-[a-z0-9]+)*")) errors.add(new Error("slug","INVALID_SLUG","Slug is required and must use lowercase letters, numbers, and single hyphens."));
    max(row.description(),"description",4000,errors); max(row.ingredients(),"ingredients",4000,errors);
    max(row.imageAlt(),"imageAlt",500,errors); max(row.badge(),"badge",40,errors);
    max(row.optionName(),"optionName",80,errors); max(row.optionValue(),"optionValue",120,errors);
    if (!value(row.imageUrl()).isBlank() && value(row.imageUrl()).length()>2000) errors.add(new Error("imageUrl","FIELD_TOO_LONG","Image URL must be 2000 characters or fewer."));
    return errors;
  }
  private Long resolveCategoryId(String raw, List<Error> errors) {
    String category = value(raw);
    if (category.isBlank()) return null;
    List<Long> ids = List.of();
    if (category.matches("[0-9]+")) {
      try {
        ids = db.query("select id from categories where active=true and id=?", (rs,n)->rs.getLong(1), Long.parseLong(category));
      } catch (NumberFormatException ignored) {
        // An oversized numeric category value cannot be a valid database ID.
      }
    }
    if (ids.isEmpty()) {
      ids = db.query("select id from categories where active=true and (slug=? or lower(name)=lower(?))",
          (rs,n)->rs.getLong(1), category, category);
    }
    if (ids.isEmpty()) {
      errors.add(new Error("category", "CATEGORY_NOT_FOUND", "Category must match an active category ID, name, or slug."));
      return null;
    }
    return ids.get(0);
  }
  private Long insertId(String sql,Object... values) {
    var keyHolder = new org.springframework.jdbc.support.GeneratedKeyHolder();
    db.update(connection -> {
      var statement = connection.prepareStatement(sql, new String[] {"id"});
      for (int i=0;i<values.length;i++) statement.setObject(i+1,values[i]);
      return statement;
    }, keyHolder);
    return java.util.Objects.requireNonNull(keyHolder.getKey()).longValue();
  }
  String generateUniqueSku() {
    for (int attempt=0; attempt<20; attempt++) {
      String sku = generateSku();
      if (db.queryForObject("select count(*) from product_variants where sku=?", Integer.class, sku) == 0) return sku;
    }
    throw new IllegalStateException("Could not generate a unique SKU");
  }
  private void required(String s,String field,int limit,List<Error> errors){if(value(s).isBlank())errors.add(new Error(field,"REQUIRED",field+" is required."));else max(s,field,limit,errors);}
  private void max(String s,String field,int limit,List<Error> errors){if(value(s).length()>limit)errors.add(new Error(field,"FIELD_TOO_LONG",field+" must be "+limit+" characters or fewer."));}
  private Integer parseMoney(String raw,List<Error> errors){try{java.math.BigDecimal amount=new java.math.BigDecimal(value(raw));int minor=amount.movePointRight(2).intValueExact();if(minor<0||minor>10_000_000)throw new ArithmeticException();return minor;}catch(Exception e){errors.add(new Error("price","INVALID_PRICE","Price must be a number from £0 to £100,000 with at most two decimal places."));return null;}}
  private Integer parseInteger(String raw,String field,int min,int max,List<Error> errors){try{int n=Integer.parseInt(value(raw));if(n<min||n>max)throw new NumberFormatException();return n;}catch(Exception e){errors.add(new Error(field,"INVALID_NUMBER",field+" must be a whole number from "+min+" to "+max+"."));return null;}}
  private Integer optionalInteger(String raw,String field,int min,int max,List<Error> errors){if(value(raw).isBlank())return null;return parseInteger(raw,field,min,max,errors);}
  private Boolean parseBoolean(String raw,List<Error> errors){String v=value(raw).toLowerCase(Locale.ROOT);if(v.isBlank()||v.equals("false")||v.equals("0"))return false;if(v.equals("true")||v.equals("1"))return true;errors.add(new Error("featured","INVALID_BOOLEAN","featured must be true or false."));return false;}

  record DownloadedImage(byte[] bytes,String contentType) {}
  private record Created(Long productId,String sku) {}
  static class ImageImportException extends Exception { final String code; ImageImportException(String code,String message){super(message);this.code=code;} }
  DownloadedImage downloadImage(String raw) throws ImageImportException {
    URI uri;
    try { uri=URI.create(raw); } catch(Exception e){throw new ImageImportException("IMAGE_URL_INVALID","Image URL is invalid.");}
    if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getFragment()!=null)
      throw new ImageImportException("IMAGE_URL_HTTPS_REQUIRED","Image URL must be an HTTPS URL without credentials or a fragment.");
    if (uri.getPort() != -1 && uri.getPort() != 443)
      throw new ImageImportException("IMAGE_URL_PORT_REJECTED","Image URL must use the standard HTTPS port.");
    HttpURLConnection connection = null;
    try {
      for(InetAddress address:InetAddress.getAllByName(uri.getHost())) if(!isPublic(address)) throw new ImageImportException("IMAGE_URL_PRIVATE_HOST","Image URL host resolves to a private or internal address.");
      URL url=uri.toURL(); connection=(HttpURLConnection)url.openConnection();
      connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(5000); connection.setReadTimeout(10000); connection.setRequestProperty("Accept","image/jpeg,image/png,image/webp,image/avif");
      int status=connection.getResponseCode();
      if(status>=300&&status<400) throw new ImageImportException("IMAGE_REDIRECT_REJECTED","Image URL redirects are not allowed.");
      if(status<200||status>=300) throw new ImageImportException("IMAGE_FETCH_FAILED","Image URL returned HTTP "+status+".");
      long announced=connection.getContentLengthLong(); if(announced>maxImageBytes) throw new ImageImportException("IMAGE_TOO_LARGE","Image exceeds the configured upload limit of "+maxImageBytes+" bytes.");
      byte[] bytes; try(InputStream in=connection.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buffer=new byte[8192];int count;while((count=in.read(buffer))!=-1){if(out.size()+count>maxImageBytes)throw new ImageImportException("IMAGE_TOO_LARGE","Image exceeds the configured upload limit of "+maxImageBytes+" bytes.");out.write(buffer,0,count);}bytes=out.toByteArray();}
      String type=sniff(bytes); if(type==null||!IMAGE_TYPES.contains(type))throw new ImageImportException("IMAGE_TYPE_UNSUPPORTED","Image content must be JPEG, PNG, WebP, or AVIF.");
      return new DownloadedImage(bytes,type);
    } catch(ImageImportException ex){throw ex;} catch(Exception ex){throw new ImageImportException("IMAGE_FETCH_FAILED","Image could not be fetched over HTTPS.");}
    finally { if (connection != null) connection.disconnect(); }
  }
  static boolean isPublic(InetAddress address){
    if(address.isAnyLocalAddress()||address.isLoopbackAddress()||address.isLinkLocalAddress()||address.isSiteLocalAddress()||address.isMulticastAddress())return false;
    byte[] b=address.getAddress();
    if(b.length==4){int x=b[0]&255,y=b[1]&255,z=b[2]&255;
      if(x==0||x==10||x==127||x>=224||x==169&&y==254||x==172&&y>=16&&y<=31||x==192&&y==168||x==192&&y==0&&(z==0||z==2)||x==192&&y==88&&z==99||x==198&&(y==18||y==19)||x==198&&y==51&&z==100||x==203&&y==0&&z==113||x==100&&y>=64&&y<=127)return false;
    } else {
      int first=b[0]&255, second=b[1]&255;
      if((first&0xe0)!=0x20)return false;
      if(first==0x20&&second==0x01&&((b[2]&255)==0x0d&&(b[3]&255)==0xb8))return false;
    }
    return true;
  }
  static String sniff(byte[] b){
    if(b.length>=3&&(b[0]&255)==0xff&&(b[1]&255)==0xd8&&(b[2]&255)==0xff)return "image/jpeg";
    if(b.length>=8&&(b[0]&255)==137&&b[1]=='P'&&b[2]=='N'&&b[3]=='G'&&b[4]==13&&b[5]==10&&b[6]==26&&b[7]==10)return "image/png";
    if(b.length>=12&&new String(b,0,4,java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")&&new String(b,8,4,java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP"))return "image/webp";
    if(b.length>=12&&new String(b,4,4,java.nio.charset.StandardCharsets.US_ASCII).equals("ftyp")){String brand=new String(b,8,4,java.nio.charset.StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);if(brand.equals("avif")||brand.equals("avis"))return "image/avif";}
    return null;
  }
  static String generateSku(){return String.format(Locale.ROOT,"%012d",SKU_RANDOM.nextLong(1_000_000_000_000L));}
  private static String value(String s){return s==null?"":s.trim();}
  private static String blankNull(String s){String v=value(s);return v.isBlank()?null:v;}
  private static String defaultValue(String s,String d){String v=value(s);return v.isBlank()?d:v;}
  private Result failure(int row,String field,String code,String message){return new Result(row,"failure",null,null,null,List.of(new Error(field,code,message)));}
}
