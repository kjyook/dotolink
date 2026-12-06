package com.pinpop.placeresolution.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.*;
import com.pinpop.placeresolution.application.service.bookmarkimport.NaverBookmarkImportService;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.domain.bookmarkimport.*;
import com.pinpop.placeresolution.infrastructure.bookmarkimport.BookmarkPageDecoder;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase.*;

class BookmarkImportObservationTest {
    private final UUID owner = UUID.randomUUID(), epoch = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-09T00:00:00Z"), ZoneOffset.UTC);
    private final AtomicLong nanos = new AtomicLong(System.nanoTime());
    private final NeutralPlaceAccessUseCase access = mock(NeutralPlaceAccessUseCase.class);
    private final NaverMapPlaceSearchUseCase searches = mock(NaverMapPlaceSearchUseCase.class);
    private final NaverSelectionProofUseCase proofs = mock(NaverSelectionProofUseCase.class);
    private final NaverBookmarkImportTokenService tokens = new NaverBookmarkImportTokenService(
            PlaceSaveProofKeyring.parse("test=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]), "test"),
            clock, new SecureRandom(), "fixture.v1");
    private final List<Integer> starts = new ArrayList<>();
    private NaverBookmarkImportService service(BiFunction<Integer,Integer,BookmarkSource.Page> pages) {
        when(access.state(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(epoch, 1, true, false));
        return new NaverBookmarkImportService(() -> true, "fixture.v1", new BookmarkAcquisition() {
            public String shareId(BookmarkTarget target, long deadline, Runnable check) { check.run(); return "a".repeat(32); }
            public BookmarkSource.Page page(String share, int start, int cap, long deadline, Runnable check) {
                check.run(); starts.add(start); return pages.apply(start, starts.size());
            }
        }, tokens, access, searches, proofs, clock, nanos::get, millis -> nanos.addAndGet(millis * 1_000_000L));
    }
    private Preview preview(NaverBookmarkImportService service) {
        return service.preview(owner, "https://map.naver.com/p/favorite/myPlace/folder/" + "a".repeat(32),
                nanos.get() + 120_000_000_000L, () -> false);
    }
    private static BookmarkSource.Page page(int count, int start) {
        var rows = new ArrayList<BookmarkSource.Row>();
        for (int i = start; i < Math.min(start + 20, count); i++) rows.add(new BookmarkSource.Row(Integer.toString(i + 1),
                "합성 장소 " + i, "서울특별시 합성로 " + i, BookmarkSource.Eligibility.IMPORTABLE, null));
        return new BookmarkSource.Page("합성 목록", count, "123", rows, 1000);
    }
    @ParameterizedTest @ValueSource(ints = {0, 1, 20, 21, 100, 1000})
    void collectsEveryObservedRowAndProbesFirstPage(int count) {
        var result = preview(service((start, call) -> page(count, start)));
        assertEquals(count, result.collectedCount()); assertEquals(count, result.items().size());
        assertEquals(SelectionScope.COMPLETE_LIST, result.selectionScope());
        assertEquals(Completeness.COMPLETE, result.completeness());
        assertEquals(Math.max(1, (count + 19) / 20) + 1, starts.size()); assertEquals(0, starts.getLast());
        assertEquals(count, result.items().stream().map(Item::itemId).distinct().count());
        for (int i = 0; i < count; i++) {
            var item = result.items().get(i); assertEquals(i, item.position());
            assertEquals(result.snapshotId(), tokens.open(owner, item.itemToken(), System.nanoTime() + 1_000_000_000L).snapshotId());
        }
        verifyNoInteractions(searches, proofs);
    }
    @Test void nextPageFailureReturnsUsableObservedRowsAfterBoundedRetries() {
        var result = preview(service((start, call) -> {
            if (start == 20) throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.RETRYABLE);
            return page(22, 0);
        }));
        assertEquals(List.of(0, 20, 20, 20), starts); assertEquals(20, result.collectedCount());
        assertEquals(22, result.reportedCount()); assertEquals(SelectionScope.OBSERVED_ROWS, result.selectionScope());
        assertEquals(CoverageReason.FETCH_INCOMPLETE, result.reason());
        assertNotNull(result.items().getFirst().itemToken());
    }
    @Test void moreRowsThanReportedCountLocksSelectionBeforeAppendingInconsistentPage(){
        for(int count:List.of(0,1,21)){
            starts.clear();var result=preview(service((start,call)->new BookmarkSource.Page("합성 목록",count,"fixed",page(count==0?1:count==1?2:40,start).rows(),1000)));
            assertEquals(SelectionScope.NONE,result.selectionScope());assertEquals(CoverageReason.SOURCE_CHANGED,result.reason());assertEquals(count==21?20:0,result.collectedCount());assertTrue(result.items().stream().allMatch(i->i.itemToken()==null));
        }
    }
    @Test void discardedFailedBodiesConsumeReservedAggregateBytesBeforeFurtherDispatch(){
        var perOffset=new HashMap<Integer,Integer>();var result=preview(service((start,call)->{
            int attempt=perOffset.merge(start,1,Integer::sum);
            if(attempt<3)throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.RETRYABLE);
            return page(1000,start);
        }));
        assertEquals(SelectionScope.OBSERVED_ROWS,result.selectionScope());assertEquals(CoverageReason.FETCH_INCOMPLETE,result.reason());assertTrue(result.collectedCount()>0&&result.collectedCount()<1000);assertTrue(starts.size()<30);
    }
    @Test void shortPageAndMissingCountDoNotInventOffsetsOrCompleteness() {
        var shortResult = preview(service((start, call) -> new BookmarkSource.Page("합성", 22, "123", page(10,0).rows(), 1000)));
        assertEquals(CoverageReason.COUNT_MISMATCH, shortResult.reason()); assertEquals(List.of(0), starts);
        starts.clear();
        var unknown = preview(service((start, call) -> new BookmarkSource.Page(null, null, null, page(3,0).rows(), 1000)));
        assertNull(unknown.reportedCount()); assertEquals(CoverageReason.COUNT_UNVERIFIED, unknown.reason());
        assertEquals(SelectionScope.OBSERVED_ROWS, unknown.selectionScope()); assertEquals(List.of(0), starts);
    }
    @Test void changedCountAndDuplicateIdsLockAllSelection() {
        var changed = preview(service((start, call) -> page(call == 1 ? 22 : 23, start)));
        assertEquals(SelectionScope.NONE, changed.selectionScope());
        assertTrue(changed.items().stream().allMatch(row -> row.itemToken() == null));
        starts.clear();
        var duplicates = preview(service((start, call) -> page(22, 0)));
        assertEquals(SelectionScope.NONE, duplicates.selectionScope()); assertEquals(20, duplicates.collectedCount());
    }
    @Test void firstPageProbeDetectsSameCountReplacement() {
        var result = preview(service((start, call) -> {
            if (call == 2) return new BookmarkSource.Page("합성", 1, "123",
                    List.of(new BookmarkSource.Row("2", "변경 장소", "합성로 2", BookmarkSource.Eligibility.IMPORTABLE, null)), 1000);
            return page(1, 0);
        }));
        assertEquals(CoverageReason.SOURCE_CHANGED, result.reason()); assertEquals(SelectionScope.NONE, result.selectionScope());
    }
    @Test void accessFailureCannotDowngradeToSelectablePartial() {
        var failure = assertThrows(Rejected.class, () -> preview(service((start, call) -> {
            if (start == 20) throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.ACCESS_DENIED);
            return page(22, 0);
        })));
        assertEquals(Code.IMPORT_ACCESS_DENIED, failure.code()); assertEquals(List.of(0,20), starts);
    }
    @Test void oversizedKnownListDoesNotReturnTheFirstThousandAsSuccess() {
        assertEquals(Code.LIST_LIMIT_EXCEEDED, assertThrows(Rejected.class,
                () -> preview(service((start, call) -> page(1001, start)))).code());
        assertEquals(List.of(0), starts);
    }
    @Test void rateLimitLargerThanRemainingDeadlineEndsWithoutAnotherDispatch() {
        var result = preview(service((start, call) -> {
            if (start > 0) throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.RATE_LIMITED, 120);
            return page(22, 0);
        }));
        assertEquals(SelectionScope.OBSERVED_ROWS, result.selectionScope()); assertEquals(List.of(0,20), starts);
    }
    @ParameterizedTest @ValueSource(strings = {"http://naver.me/abcdefgh", "https://naver.me/abcdefg", "https://naver.me/abcdefgh?x=1",
        "https://naver.me/abcdefgh#x", "https://user@naver.me/abcdefgh", "https://naver.me:444/abcdefgh",
        "https://naver.me/%61bcdefgh", "https://naver.me/abcdefgh/", "https://127.0.0.1/abcdefgh", "https://naver.me.evil.example/abcdefgh"})
    void onlyObservedExactHttpsPathsAreAccepted(String url) { assertThrows(BookmarkTarget.Invalid.class, () -> BookmarkTarget.parse(url)); }

    @Test void decoderExcludesAliasMemoAndUnknownProvenance() {
        String wire = """
            {"folder":{"name":"합성 목록","bookmarkCount":2,"lastUseTime":123},"removed":false,"bookmarkList":[
            {"bookmarkId":1,"name":"원래 장소","displayName":"사용자 별명","address":"서울 합성로 1","memo":"개인 메모","type":"place","sid":"123","available":true,"bookmarkMismatchInfo":{"isMatched":true,"details":["AVAILABLE"]}},
            {"bookmarkId":2,"displayName":"별명뿐","address":"서울 합성로 2","type":"place","sid":"124","available":true,"bookmarkMismatchInfo":{"isMatched":true,"details":["AVAILABLE"]}}]}
            """;
        var result = new BookmarkPageDecoder().decode(wire.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("원래 장소", result.rows().getFirst().name()); assertEquals(BookmarkSource.Eligibility.IMPORTABLE, result.rows().getFirst().eligibility());
        assertEquals(BookmarkSource.Eligibility.NEEDS_CHECK, result.rows().getLast().eligibility());
        assertFalse(result.toString().contains("개인 메모")); assertFalse(result.rows().toString().contains("원래 장소"));
        assertThrows(BookmarkAcquisition.Failed.class, () -> new BookmarkPageDecoder().decode(wire.replace("\"removed\":false", "\"removed\":false,\"removed\":true").getBytes()));
    }
    @Test void directEvidenceKeepsTheFullAddressAndRejectsUnverifiedRows() {
        String wire = """
            {"folder":{"name":"합성 목록","bookmarkCount":1},"removed":false,"bookmarkList":[
            {"bookmarkId":1,"name":"합성 장소","address":"서울 중구 합성동 1-2 2층 201호","type":"place","sid":"123",
             "available":true,"bookmarkMismatchInfo":{"isMatched":true,"details":["AVAILABLE"]}}]}
            """;
        var decoder = new BookmarkPageDecoder();
        var place = NaverBookmarkPlace.from(decoder.decode(wire.getBytes(java.nio.charset.StandardCharsets.UTF_8)).rows().getFirst()).orElseThrow();
        assertEquals("123", place.sid());
        assertEquals("서울 중구 합성동 1-2 2층 201호", place.identity().fullAddress());
        assertEquals(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.AddressKind.LOT, place.identity().addressKind());
        for (var invalid : List.of(
                wire.replace("\"123\"", "\"0123\""),
                wire.replace("\"123\"", "\"1".concat("2".repeat(32)).concat("\"")),
                wire.replace("\"place\"", "\"address\""),
                wire.replace("\"available\":true", "\"available\":false"),
                wire.replace("\"isMatched\":true", "\"isMatched\":false"),
                wire.replace("\"AVAILABLE\"", "\"AVAILABLE\",\"AVAILABLE\""),
                wire.replace("2층 201호", "2층 3층"),
                wire.replace("서울 중구 합성동 1-2 2층 201호", "주소 확인 필요"))) {
            var row = decoder.decode(invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)).rows().getFirst();
            assertTrue(NaverBookmarkPlace.from(row).isEmpty());
        }
    }

    @Test void firstPageProbeDetectsChangedEvidenceWithStableBookmarkId() {
        var result = preview(service((start, call) -> new BookmarkSource.Page("합성", 1, "123",
                List.of(new BookmarkSource.Row("1", "합성 장소", "서울 합성로 1",
                        BookmarkSource.Eligibility.IMPORTABLE, null, call == 1 ? "12" : "13")), 1000)));
        assertEquals(SelectionScope.NONE, result.selectionScope());
        assertEquals(CoverageReason.SOURCE_CHANGED, result.reason());
        assertNull(result.items().getFirst().itemToken());
    }
    @Test void ineligibleDecodedRowsKeepTheirPositionsAndDoNotDiscardValidSiblings(){
        String wire="""
            {"folder":{"name":"합성 목록","bookmarkCount":5},"removed":false,"bookmarkList":[
            {"bookmarkId":1,"name":"정상","address":"서울 합성로 1","type":"place","sid":"1","available":true,"bookmarkMismatchInfo":{"isMatched":true,"details":["AVAILABLE"]}},
            {"bookmarkId":2,"name":"비공개","available":false},
            {"bookmarkId":3,"name":"주소","type":"address","address":"서울 합성로 3"},
            {"bookmarkId":4,"name":"변경","address":"서울 합성로 4","type":"place","sid":"4","available":true,"bookmarkMismatchInfo":{"isMatched":false}},
            {"bookmarkId":5,"displayName":"개인별명","type":"place","sid":"5","available":true}]}
            """;
        var decoded=new BookmarkPageDecoder().decode(wire.getBytes(java.nio.charset.StandardCharsets.UTF_8));var result=preview(service((start,call)->decoded));
        assertEquals(List.of(Eligibility.IMPORTABLE,Eligibility.UNAVAILABLE,Eligibility.ADDRESS_ONLY,Eligibility.NEEDS_CHECK,Eligibility.NEEDS_CHECK),result.items().stream().map(Item::eligibility).toList());assertEquals(List.of(0,1,2,3,4),result.items().stream().map(Item::position).toList());assertNotNull(result.items().getFirst().itemToken());assertTrue(result.items().subList(1,5).stream().allMatch(i->i.itemToken()==null));assertEquals(ItemReason.MISMATCHED,result.items().get(3).reason());assertEquals("이름 확인 필요",result.items().get(4).name());
    }
}
