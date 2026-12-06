package com.pinpop.savedplacecard.application.query.mappreviewv2;
import static org.assertj.core.api.Assertions.assertThat;
import java.time.*;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.*;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ItemRecord;
import com.pinpop.savedplacecard.application.service.query.mappreviewv2.SavedPlaceMapPreviewQueryService;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.*;
import org.junit.jupiter.api.Test;

class SavedPlaceMapPreviewAddressServiceTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    @Test void selectsStoredOriginalWithoutNormalizingOldFields() {
        String raw = "  서울 Ａ길 12\n";
        assertAddress(row(false, raw, "지번", null), raw);
        assertAddress(row(false, "\u00a0\ufeff\u3000\u0085", "  지번  ", null), "  지번  ");
        assertAddress(row(false, null, null, null), null);
        assertAddress(row(false, "", "\u001c\t", null), null);
        assertAddress(row(true, "도로", "지번", raw), raw);
        assertAddress(row(true, "도로", "지번", "\ufeff "), null);
        assertAddress(row(false, "x".repeat(1024), null, null), "x".repeat(1024));
        assertAddress(row(false, "가".repeat(341) + "a", null, null), "가".repeat(341) + "a");
        assertAddress(row(false, "😀".repeat(256), null, null), "😀".repeat(256));
        assertAddress(row(false, "valid", "\ud800", null), "valid");
    }
    @Test void invalidSelectedAddressFailsWholeV2WithoutFallbackOrV1Impact() {
        for (String invalid : List.of("\ud800", "\udc00", "nul\0text", "a".repeat(1025), "가".repeat(342), "😀".repeat(257))) {
            for (boolean manual : new boolean[] {false, true}) {
                var item = manual ? row(true, "valid", "valid", invalid) : row(false, invalid, "valid fallback", null);
                assertThat(service(List.of(item)).list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, manual, true)))
                    .isEqualTo(new ListSavedPlaceMapPreviewsResult.Failed(ListSavedPlaceMapPreviewsResult.Reason.INTERNAL));
                var v1 = (ListSavedPlaceMapPreviewsResult.Listed) service(List.of(item)).list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, manual));
                assertThat(v1.page().schemaVersion()).isEqualTo(SavedPlaceMapPreviewPage.SCHEMA_VERSION);
                assertThat(v1.page().items().getFirst().displayAddress()).isNull();
            }
        }
    }
    @Test void selectorsReachRepositoryAndCrossVersionCursorFailsBeforeRead() {
        int[] reads = {0};
        SavedPlaceMapPreviewQueryRepository repository = request -> {
            reads[0]++;
            assertThat(request.includeAddress()).isTrue(); assertThat(request.includeUserConfirmed()).isTrue();
            return List.of(row(true, null, null, "저장 주소"));
        };
        var cursor = cursors().issue(OWNER, row(false, null, null, null).position(), true, false);
        var service = new SavedPlaceMapPreviewQueryService(repository, cursors());
        assertThat(service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, cursor, true, true))).isInstanceOf(ListSavedPlaceMapPreviewsResult.InvalidCursor.class);
        assertThat(reads[0]).isZero();
        assertThat(service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, true, true))).isInstanceOf(ListSavedPlaceMapPreviewsResult.Listed.class);
        assertThat(reads[0]).isEqualTo(1);
    }
    private static void assertAddress(ItemRecord row, String address) {
        var listed = (ListSavedPlaceMapPreviewsResult.Listed) service(List.of(row)).list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, row.providerPlaceId() == null, true));
        assertThat(listed.page().schemaVersion()).isEqualTo(SavedPlaceMapPreviewPage.ADDRESS_SCHEMA_VERSION);
        assertThat(listed.page().items()).singleElement().satisfies(item -> {
            assertThat(item.displayAddress()).isEqualTo(address); assertThat(item.displayName()).isEqualTo("\ufeff");
            assertThat(item.displayCategoryLabel()).isEqualTo("기타");
        });
    }
    static ItemRecord row(boolean manual, String road, String lot, String confirmed) {
        return new ItemRecord(OWNER, UUID.fromString("00000000-0000-4000-8000-000000000002"), manual ? null : OWNER,
            "ACTIVE", Instant.parse("2026-09-01T00:00:00Z"), true, "\ufeff", "126.000000000000000", "37.000000000000000",
            null, null, null, List.of(), EnrichmentGraph.absent(), manual ? List.of() : null, road, lot, confirmed);
    }
    private static SavedPlaceMapPreviewQueryService service(List<ItemRecord> rows) { return new SavedPlaceMapPreviewQueryService(request -> rows, cursors()); }
    private static AesGcmSavedPlaceMapPreviewCursorAdapter cursors() {
        return new AesGcmSavedPlaceMapPreviewCursorAdapter(SavedPlaceMapPreviewCursorKeyring.parse(
            "test=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]), "test"), Clock.systemUTC());
    }
}
