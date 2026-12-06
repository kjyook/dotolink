package com.pinpop.placeresolution.infrastructure.discovery;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Coordinate;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.CoordinateKind;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Place;
import com.pinpop.placeresolution.domain.NaverCategoryPolicy;
import com.pinpop.placeresolution.domain.NaverCoordinatePolicy;
import com.pinpop.placeresolution.domain.region.NaverBuildingAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Reads only the verified address module, never blog text or an unrelated Place anchor. */
final class AddressPlaceModuleParser {
    private static final Pattern PLACE = Pattern.compile("^\\* \\[(.+)]\\((https://map\\.naver\\.com/p/entry/place/([1-9][0-9]{0,31})(?:\\?[^\\s#]*)?)\\)$");
    private static final Pattern DIRECTIONS = Pattern.compile("^\\[길찾기]\\((https://map\\.naver\\.com/p/directions/[^\\s]+)\\)$");
    record Parsed(List<Place> places, int observed, int rejected, boolean verified) { }
    Parsed parse(String markdown, String sourceAddress) {
        var source = NaverBuildingAddress.parse(sourceAddress);
        if (source.isEmpty() || markdown == null) return new Parsed(List.of(), 0, 0, false);
        String[] lines = markdown.split("\\R", -1);
        List<Place> places = new ArrayList<>(); var ids = new HashSet<String>();
        int observed = 0, rejected = 0, verifiedBlocks = 0;
        for (int module = 0; module < lines.length; module++) {
            if (!lines[module].strip().equals("*이 주소의 장소*")) continue;
            Header header = header(lines, module);
            if (header == null || !header.matches(source.orElseThrow())) continue;
            verifiedBlocks++;
            for (int i = module + 1; i < lines.length;) {
                if (lines[i].isBlank()) { i++; continue; }
                var anchor = PLACE.matcher(lines[i]);
                if (!anchor.matches()) break; // First non-module content closes authority.
                if(observed==5)return new Parsed(List.copyOf(places),observed,rejected,true);
                observed++;
                int end = i + 1;
                while (end < lines.length && (lines[end].isBlank() || lines[end].startsWith("  "))) end++;
                String name = null; boolean addressConflict = false;
                String road = header.road(), lot = header.lot();
                for (int j = i + 1; j < end; j++) {
                    var direction = DIRECTIONS.matcher(lines[j].strip());
                    var candidateAddress = NaverBuildingAddress.parse(lines[j].strip());
                    if (candidateAddress.isPresent()) {
                        var observedAddress = candidateAddress.orElseThrow();
                        if (!observedAddress.sameBuilding(header.primary()) && !observedAddress.sameBuilding(header.alternate())) addressConflict = true;
                        else if (observedAddress.road()) road = lines[j].strip(); else lot = lines[j].strip();
                    }
                    if (!direction.matches()) continue;
                    Direction decoded = direction(direction.group(1));
                    if (decoded != null && decoded.id().equals(anchor.group(3))) {
                        if (name != null && !name.equals(decoded.name())) { name = null; break; }
                        name = decoded.name();
                    }
                }
                String label = DiscoveryJson.text(NaverCategoryPolicy.decodeOnce(anchor.group(1)), 1024);
                if (addressConflict || name == null || label == null || !label.startsWith(name) || !ids.add(anchor.group(3))) rejected++;
                else {
                    String category = label.substring(name.length()).strip();
                    if (category.startsWith("예약")) category = category.substring(2).strip();
                    String raw = NaverCategoryPolicy.project(category).providerCategoryRaw();
                    places.add(new Place(name, road, lot, raw,
                            coordinate(anchor.group(2)), null, anchor.group(2), anchor.group(3)));
                }
                i = end;
            }
        }
        return new Parsed(List.copyOf(places), observed, rejected, verifiedBlocks > 0);
    }
    private record Header(String road, String lot, NaverBuildingAddress primary, NaverBuildingAddress alternate) {
        boolean matches(NaverBuildingAddress source) {
            return source.sameBuilding(primary) || source.sameBuilding(alternate);
        }
    }
    private static Header header(String[] lines, int module) {
        for (int i = module - 1; i >= Math.max(0, module - 20); i--) {
            var parsed = NaverBuildingAddress.parse(lines[i].strip());
            if (parsed.isEmpty()) continue;
            NaverBuildingAddress primary = parsed.orElseThrow();
            boolean corroborated = false; String alternateRaw = null; NaverBuildingAddress alternate = null;
            for (int j = i + 1; j < module; j++) {
                var link = DIRECTIONS.matcher(lines[j].strip());
                if (link.matches()) {
                    var direction = direction(link.group(1));
                    var address = direction == null ? java.util.Optional.<NaverBuildingAddress>empty() : NaverBuildingAddress.parse(direction.name());
                    if (address.isPresent() && primary.sameBuilding(address.orElseThrow())) corroborated = true;
                }
                // Paired road/lot evidence belongs to this same module header only.
                String paired = lines[j].strip();
                for (String marker : List.of("도로명", "지번")) {
                    int at = paired.indexOf(marker);
                    if (at < 0) continue;
                    String value = paired.substring(at + marker.length()).strip();
                    if (value.startsWith("[") && value.endsWith("](#)")) value = value.substring(1, value.length() - 4);
                    var address = NaverBuildingAddress.parse(value);
                    if (address.isPresent() && address.orElseThrow().road() != primary.road()) {
                        if (alternate != null && !alternate.sameBuilding(address.orElseThrow())) return null;
                        alternateRaw = value; alternate = address.orElseThrow();
                    }
                }
            }
            if (!corroborated) return null;
            return new Header(primary.road() ? lines[i].strip() : alternateRaw,
                    primary.road() ? alternateRaw : lines[i].strip(), primary, alternate);
        }
        return null;
    }
    private record Direction(String name, String id) { }
    private static Direction direction(String raw) {
        try {
            URI uri = URI.create(raw);
            if (!"https".equals(uri.getScheme()) || !"map.naver.com".equals(uri.getHost()) || uri.getPort() != -1
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getRawQuery() != null) return null;
            String path = uri.getRawPath();
            var match = Pattern.compile("^/p/directions/-/[^,]+,[^,]+,(.+),([1-9][0-9]{0,31}),PLACE_POI/-/(?:car|walk|transit)$").matcher(path);
            if (!match.matches()) return null;
            String name = DiscoveryJson.text(URLDecoder.decode(match.group(1).replace("+", "%2B"), StandardCharsets.UTF_8), 1024);
            return name == null ? null : new Direction(name, match.group(2));
        } catch (IllegalArgumentException invalid) { return null; }
    }
    private static Coordinate coordinate(String raw) {
        try {
            URI uri = URI.create(raw); String longitude = null, latitude = null;
            if (uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getRawFragment() != null) return null;
            if (uri.getRawQuery() == null) return null;
            for (String part : uri.getRawQuery().split("&", -1)) {
                String[] pair = part.split("=", 2);
                if (pair.length != 2) continue;
                if (pair[0].equals("lng")) { if (longitude != null) return null; longitude = pair[1]; }
                if (pair[0].equals("lat")) { if (latitude != null) return null; latitude = pair[1]; }
            }
            var normalized = NaverCoordinatePolicy.decimalDegrees(longitude, latitude);
            return normalized.pair() == null ? null : new Coordinate(normalized.pair().longitude(), normalized.pair().latitude(), CoordinateKind.NAVER_POI);
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
