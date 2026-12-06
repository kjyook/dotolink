package com.pinpop.opsobservability.infrastructure.price;

import com.pinpop.opsobservability.application.port.out.ProviderPriceLookup;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Bounded strict bootstrap snapshot; a bad override stays invalid, with no default fallback. */
public final class ProviderPriceBook implements ProviderPriceLookup {
    private record Key(String provider,String operation,String model,String unit) { }
    private record Row(Key key,String version,Instant from,Instant until,BigDecimal usd) { }
    private final List<Row> rows;
    private final boolean valid;
    private final Set<String> versions;
    private ProviderPriceBook(List<Row> rows,boolean valid) {
        this.rows=List.copyOf(rows);this.valid=valid;
        var versions=new HashSet<String>();for(var row:rows) versions.add(row.version());this.versions=Set.copyOf(versions);
    }
    public static ProviderPriceBook load(String override) {
        try (InputStream input=override==null || override.isBlank()
                ? ProviderPriceBook.class.getResourceAsStream("/observability/provider-prices.json")
                : Files.newInputStream(Path.of(override))) {
            if(input==null) return invalid();
            return parse(input.readNBytes(65537));
        } catch (Exception ignored) { return invalid(); }
    }
    public static ProviderPriceBook parse(byte[] bytes) {
        try {
            if(bytes.length>65536) return invalid();
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var mapper=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8).maxStringLength(2048).maxNumberLength(64).build()).build()).build();
            JsonNode root;
            try(var parser=mapper.createParser(text)) { root=mapper.readTree(parser);if(parser.nextToken()!=null) return invalid(); }
            if(root==null || !root.isObject() || root.size()!=2 || !root.path("schemaVersion").isIntegralNumber()
                    || !root.path("schemaVersion").canConvertToInt() || root.path("schemaVersion").intValue()!=1 || !root.path("prices").isArray() || root.path("prices").size()>128) return invalid();
            List<Row> rows=new ArrayList<>(); Set<String> versions=new HashSet<>();
            for(JsonNode row:root.get("prices")) {
                if(!row.isObject()) return invalid();
                Set<String> fields=new HashSet<>();row.propertyNames().forEach(fields::add);
                if(!fields.containsAll(Set.of("version","effectiveFrom","provider","operation","model","unit","usdPerUnit","sourceUrl","basis"))
                        || !Set.of("version","effectiveFrom","effectiveUntil","provider","operation","model","unit","usdPerUnit","sourceUrl","basis").containsAll(fields)) return invalid();
                String version=str(row,"version"), provider=str(row,"provider"),op=str(row,"operation"),model=str(row,"model"),unit=str(row,"unit");
                if(!version.matches("[a-z0-9-]{1,32}") || !allowed(provider,op,model,unit)) return invalid();
                if(!Set.of("public_list","account_configured").contains(str(row,"basis"))) return invalid();
                URI source=URI.create(str(row,"sourceUrl"));
                if(!"https".equals(source.getScheme()) || source.getHost()==null || source.getUserInfo()!=null || source.getFragment()!=null) return invalid();
                String price=str(row,"usdPerUnit");if(!price.matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?") || price.length()>64) return invalid();
                BigDecimal usd=new BigDecimal(price);if(!Double.isFinite(usd.doubleValue())) return invalid();
                Instant from=utc(str(row,"effectiveFrom")),until=row.has("effectiveUntil") ? utc(str(row,"effectiveUntil")) : null;
                if(until!=null && !until.isAfter(from)) return invalid();
                rows.add(new Row(new Key(provider,op,model,unit),version,from,until,usd));versions.add(version);
            }
            if(versions.size()>8) return invalid();
            for(int i=0;i<rows.size();i++) for(int j=i+1;j<rows.size();j++) {
                Row a=rows.get(i),b=rows.get(j);
                if(a.key.equals(b.key) && (a.until==null || b.from.isBefore(a.until)) && (b.until==null || a.from.isBefore(b.until))) return invalid();
            }
            return new ProviderPriceBook(rows,true);
        } catch(Exception ignored) { return invalid(); }
    }
    private static String str(JsonNode row,String key) { JsonNode value=row.get(key);if(value==null || !value.isString()) throw new IllegalArgumentException("invalid price field");return value.stringValue(); }
    private static Instant utc(String value) { if(!value.endsWith("Z")) throw new IllegalArgumentException("UTC required");return Instant.parse(value); }
    private static boolean allowed(String p,String op,String model,String unit) {
        return switch(p) {
            case "gemini" -> op.equals("batch_embed_contents")
                    ? Set.of("gemini-embedding-2","other").contains(model)&&unit.equals("input_uncached_token")
                    : op.equals("generate_content") && Set.of("gemini-3.5-flash-lite","other").contains(model)
                    && Set.of("input_uncached_token","input_cached_token","output_token","thinking_token").contains(unit);
            case "tavily" -> Set.of("research_run","search","extract","serp_extract").contains(op) && model.equals("none") && unit.equals("credit");
            case "naver_local" -> op.equals("local_search")&&model.equals("none")&&unit.equals("request");
            case "naver_geocode" -> op.equals("geocode")&&model.equals("none")&&unit.equals("request");
            case "kakao" -> Set.of("keyword_search","address_search","walking_route").contains(op) && model.equals("none") && unit.equals("request");
            case "apify" -> op.equals("actor_run") && model.equals("none") && unit.equals("run"); default -> false;
        };
    }
    private static ProviderPriceBook invalid() { return new ProviderPriceBook(List.of(),false); }
    @Override public boolean valid() { return valid; }
    @Override public Set<String> versions() { return versions; }
    @Override public Map<String,BigDecimal> estimate(String p,String op,String model,Map<String,BigDecimal> units,Instant at) {
        if(!valid) return null;
        Map<String,BigDecimal> result=new HashMap<>();
        for(var unit:units.entrySet()) {
            Key key=new Key(p,op,model,unit.getKey());
            Row price=rows.stream().filter(row -> row.key.equals(key) && !at.isBefore(row.from) && (row.until==null || at.isBefore(row.until))).findFirst().orElse(null);
            if(price==null) return null;
            result.merge(price.version,unit.getValue().multiply(price.usd),BigDecimal::add);
        }
        return Map.copyOf(result);
    }
}
