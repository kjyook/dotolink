package com.pinpop.savedplacecard.infrastructure.libraryux;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;
import com.pinpop.savedplacecard.domain.neutral.ArchiveVenueFilter;
import com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext;
import com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryCursorCodecTest {

	private static final Instant NOW = Instant.parse("2026-09-11T01:02:03Z");
	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000195");
	private static final UUID CARD = UUID.fromString("10000000-0000-4000-8000-000000000195");
	private static final UUID SNAPSHOT = UUID.fromString("20000000-0000-4000-8000-000000000195");
	private static final String KEY = "active=" + Base64.getUrlEncoder().withoutPadding()
			.encodeToString(new byte[32]);

	@Test
	void roundTripsTheExactEncryptedPositionAndEnvelope() {
		SavedPlaceLibraryCursorCodec codec = codec(NOW);
		Query query = query(OWNER, "서울 맛집", "서울 맛집", Category.FOOD, true,
				Execution.THIS_WEEK, Sort.NAME, 20);
		Week week = new Week(LocalDate.of(2026, 9, 7), LocalDate.of(2026, 9, 14));
		CursorPosition position = new CursorPosition(
				Instant.parse("2026-09-10T10:20:30.123456Z"), CARD, SNAPSHOT);

		String wire = codec.issue(query, week, position);

		assertThat(wire).matches("^pplq1\\.active\\.[A-Za-z0-9_-]{16}\\.[A-Za-z0-9_-]{103}$");
		assertThat(codec.verify(wire, query)).isEqualTo(
				new com.pinpop.savedplacecard.application.port.out.libraryux
						.SavedPlaceLibraryCursorPort.Verified(week, position));
	}

	@Test
	void rejectsTamperingContextChangesUnknownKeysAndExpiry() {
		SavedPlaceLibraryCursorCodec codec = codec(NOW);
		Query query = query(OWNER, null, null, Category.ALL, false,
				Execution.ALL, Sort.RECENT, 20);
		String wire = codec.issue(query,
				new Week(LocalDate.of(2026, 9, 7), LocalDate.of(2026, 9, 14)),
				new CursorPosition(Instant.parse("2026-09-10T10:20:30.123456Z"), CARD, SNAPSHOT));
		String tampered = wire.substring(0, wire.length() - 1)
				+ (wire.endsWith("A") ? "B" : "A");

		assertThat(codec.verify(tampered, query)).isNull();
		assertThat(codec.verify(wire, query(OWNER, null, null, Category.CAFE, false,
				Execution.ALL, Sort.RECENT, 20))).isNull();
		assertThat(codec.verify(wire.replace(".active.", ".retired."), query)).isNull();
		assertThat(codec(NOW.plusSeconds(900)).verify(wire, query)).isNull();
	}

    @Test void bindsPersonalPlaceVisibilityToEveryContinuation() {
        var legacy = query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20);
        var inclusive = new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,true);
        var week = new Week(LocalDate.of(2026,9,7),LocalDate.of(2026,9,14));
        var position = new CursorPosition(NOW.minusSeconds(10),CARD,SNAPSHOT);
        var codec = codec(NOW);
        String old = codec.issue(legacy,week,position), current = codec.issue(inclusive,week,position);
        assertThat(codec.verify(old,legacy)).isNotNull(); assertThat(codec.verify(current,inclusive)).isNotNull();
        assertThat(codec.verify(old,inclusive)).isNull(); assertThat(codec.verify(current,legacy)).isNull();
    }

    @Test void bindsAllFourIndependentMapAndPersonalModes() {
        var codec = codec(NOW);
        var week = new Week(LocalDate.of(2026,9,7),LocalDate.of(2026,9,14));
        var position = new CursorPosition(NOW.minusSeconds(1),CARD,SNAPSHOT);
        for (boolean personal : new boolean[]{false,true}) for (boolean maps : new boolean[]{false,true}) {
            var query = new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,personal,maps);
            var token = codec.issue(query,week,position);
            for (boolean otherPersonal : new boolean[]{false,true}) for (boolean otherMaps : new boolean[]{false,true}) {
                var other = new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,otherPersonal,otherMaps);
                if (personal == otherPersonal && maps == otherMaps) assertThat(codec.verify(token,other)).isNotNull();
                else assertThat(codec.verify(token,other)).isNull();
            }
        }
    }

    @Test void neutralEpochReaderAndCategoryAreBoundWithoutChangingLegacyCursorAuthority(){
        var codec=codec(NOW);var week=new Week(LocalDate.of(2026,9,7),LocalDate.of(2026,9,14));var position=new CursorPosition(NOW.minusSeconds(1),CARD,SNAPSHOT);var epoch=UUID.randomUUID();
        var legacy=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,true,true);
        var context=new com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext(epoch,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader.LIBRARY_UX);
        var neutral=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,true,true,context);
        var old=codec.issue(legacy,week,position);var token=codec.issue(neutral,week,position);assertThat(codec.verify(token,neutral)).isNotNull();assertThat(codec.verify(old,neutral)).isNull();assertThat(codec.verify(token,legacy)).isNull();
        var retired=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,true,true,new com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext(UUID.randomUUID(),context.reader()));
        var category=new Query(OWNER,null,null,Category.CAFE,false,Execution.ALL,Sort.RECENT,20,null,true,true,context);
        var otherReader=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,true,true,new com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext(epoch,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader.CARD_LIST_V2));
        assertThat(codec.verify(token,retired)).isNull();assertThat(codec.verify(token,category)).isNull();assertThat(codec.verify(token,otherReader)).isNull();
    }

    @Test void preservesAnIssuedNeutralCursorAndBindsNewVenueCursorsToTheExactFilter() {
        var epoch = UUID.fromString("30000000-0000-4000-8000-000000000195");
        var oldContext = new NeutralPlaceReadContext(epoch, Reader.LIBRARY_UX, null, "neutral-v2");
        var oldQuery = new Query(OWNER, null, null, Category.ALL, false, Execution.ALL, Sort.RECENT,
                20, null, true, true, oldContext);
        var week = new Week(LocalDate.of(2026, 9, 7), LocalDate.of(2026, 9, 14));
        var position = new CursorPosition(NOW.minusSeconds(1), CARD, SNAPSHOT);
        var codec = codec(NOW);
        // Issued by the pre-venue neutral-v2 writer with this test key and clock.
        String oldCursor = "pplq1.active.l0x--lS9T-0VSDAN."
                + "xvLEe94Ymsg4iE4VZOEdGODzwXbbkXBZqdio1fCrTpIQfRA3RlVzWIl2KMmEyTYo2g9SK67yJzHqRhXQIPD7IO_QLC-pk0bxhqGD99s";
        assertThat(codec.verify(oldCursor, oldQuery)).isNotNull();

        var hotel = venueQuery(OWNER, epoch, null, ArchiveVenueFilter.HOTEL);
        var leisure = venueQuery(OWNER, epoch, null, ArchiveVenueFilter.LEISURE);
        String hotelCursor = codec.issue(hotel, week, position);
        String leisureCursor = codec.issue(leisure, week, position);
        assertThat(codec.verify(hotelCursor, hotel)).isNotNull();
        assertThat(codec.verify(leisureCursor, leisure)).isNotNull();
        assertThat(codec.verify(hotelCursor, leisure)).isNull();
        assertThat(codec.verify(leisureCursor, hotel)).isNull();
        assertThat(codec.verify(hotelCursor, oldQuery)).isNull();
        assertThat(codec.verify(oldCursor, hotel)).isNull();
        assertThat(codec.verify(hotelCursor, venueQuery(UUID.randomUUID(), epoch, null, ArchiveVenueFilter.HOTEL))).isNull();
        assertThat(codec.verify(hotelCursor, venueQuery(OWNER, UUID.randomUUID(), null, ArchiveVenueFilter.HOTEL))).isNull();
        assertThat(codec.verify(hotelCursor, venueQuery(OWNER, epoch, "호텔", ArchiveVenueFilter.HOTEL))).isNull();
    }

    private static Query venueQuery(UUID owner, UUID epoch, String query, ArchiveVenueFilter venue) {
        return new Query(owner, query, query, Category.OTHER, false, Execution.ALL, Sort.RECENT,
                20, null, true, true, new NeutralPlaceReadContext(epoch, Reader.LIBRARY_UX,
                        null, "neutral-v2", null, false, venue));
    }

	private static SavedPlaceLibraryCursorCodec codec(Instant now) {
		return new SavedPlaceLibraryCursorCodec(
				KEY, "active", Clock.fixed(now, ZoneOffset.UTC));
	}

	private static Query query(UUID owner, String normalized, String escaped,
			Category category, boolean favorite, Execution execution, Sort sort, int limit) {
		return new Query(owner, normalized, escaped, category, favorite, execution, sort,
				limit, null);
	}
}
