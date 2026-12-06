package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkAcquisition;
import com.pinpop.placeresolution.domain.bookmarkimport.BookmarkSource;
import com.pinpop.placeresolution.domain.bookmarkimport.BookmarkText;
import com.pinpop.placeresolution.domain.bookmarkimport.NaverBookmarkPlace;
import java.util.ArrayList;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.pinpop.placeresolution.domain.bookmarkimport.BookmarkSource.*;

/** The observed public-share wire only. Alias/memo/profile/placeInfo never become matching evidence. */
public final class BookmarkPageDecoder {
    private final JsonMapper syntax = JsonMapper.builder().build();
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public Page decode(byte[] bytes) {
        try {
            if (bytes.length > 1_048_576) throw failed(BookmarkAcquisition.FailureKind.TOO_LARGE);
            // A syntactically broken JSON page contributes no rows. Previously verified pages
            // may remain usable; duplicate fields/trailing values and structural conflicts may not.
            try { syntax.readTree(bytes); }
            catch (tools.jackson.core.exc.StreamReadException malformed) {
                int first = 0;
                while (first < bytes.length && (bytes[first] == ' ' || bytes[first] == '\n'
                        || bytes[first] == '\r' || bytes[first] == '\t')) first++;
                if (first < bytes.length && bytes[first] == '{')
                    throw failed(BookmarkAcquisition.FailureKind.MALFORMED_PAGE);
                throw invalid(); // HTML/login/challenge or an unknown representation is never usable.
            }
            var root = json.readTree(bytes);
            if (!root.isObject() || !root.path("removed").isBoolean()) throw invalid();
            if (root.path("removed").booleanValue()) throw failed(BookmarkAcquisition.FailureKind.ACCESS_DENIED);
            var folder = root.path("folder"); var list = root.path("bookmarkList");
            if (!folder.isObject() || !list.isArray() || list.size() > 20) throw invalid();
            var countNode = folder.path("bookmarkCount");
            Integer count = countNode.isMissingNode() || countNode.isNull() ? null : integer(countNode);
            String marker = null;
            // lastUseTime is only an observed change signal, not an atomic snapshot version.
            var time = folder.path("lastUseTime");
            if (time.isIntegralNumber() && time.canConvertToLong() && time.longValue() >= 0) marker = time.asText();
            else if (!time.isMissingNode() && !time.isNull()) throw invalid();
            var rows = new ArrayList<Row>();
            for (var node : list) {
                if (!node.isObject()) throw invalid();
                var id = node.path("bookmarkId");
                if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) throw invalid();
                String name = text(node.path("name"), 1024), address = text(node.path("address"), 2048);
                Eligibility eligibility = Eligibility.NEEDS_CHECK; ItemReason reason = ItemReason.FIELD_UNVERIFIED;
                String type = node.path("type").isString() ? node.path("type").stringValue() : null;
                String sid = node.path("sid").isString() ? node.path("sid").stringValue() : null;
                if (node.path("available").isBoolean() && !node.path("available").booleanValue()) {
                    eligibility = Eligibility.UNAVAILABLE; reason = ItemReason.UNAVAILABLE;
                } else if ("address".equals(type)) { eligibility = Eligibility.ADDRESS_ONLY; reason = ItemReason.ADDRESS_ONLY; }
                else if ("place".equals(type) && node.path("available").isBoolean() && node.path("available").booleanValue()
                        && NaverBookmarkPlace.validSid(sid)
                        && name != null && address != null) {
                    var mismatch = node.path("bookmarkMismatchInfo");
                    if (mismatch.path("isMatched").isBoolean() && mismatch.path("isMatched").booleanValue()
                            && availableDetails(mismatch.path("details"))) { eligibility = Eligibility.IMPORTABLE; reason = null; }
                    else if (mismatch.path("isMatched").isBoolean() && !mismatch.path("isMatched").booleanValue()) reason = ItemReason.MISMATCHED;
                }
                rows.add(new Row(id.asText(), name == null ? "이름 확인 필요" : name, address, eligibility, reason,
                        eligibility == Eligibility.IMPORTABLE ? sid : null));
            }
            return new BookmarkSource.Page(text(folder.path("name"), 1024), count, marker, rows, bytes.length);
        } catch (BookmarkAcquisition.Failed failure) { throw failure; }
        catch (RuntimeException malformed) { throw invalid(); }
    }
    private static boolean availableDetails(JsonNode value) {
        return value.isArray() && value.size() == 1 && value.get(0).isString() && "AVAILABLE".equals(value.get(0).stringValue());
    }
    private static Integer integer(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) throw invalid();
        return value.intValue();
    }
    private static String text(JsonNode value, int cap) {
        if (!value.isString()) return null;
        try { return BookmarkText.bounded(value.stringValue(), cap); }
        catch (IllegalArgumentException invalid) { return null; }
    }
    private static BookmarkAcquisition.Failed invalid() { return failed(BookmarkAcquisition.FailureKind.INVALID_SOURCE); }
    private static BookmarkAcquisition.Failed failed(BookmarkAcquisition.FailureKind kind) { return new BookmarkAcquisition.Failed(kind); }
}
