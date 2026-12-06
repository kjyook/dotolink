package com.pinpop.placeenrichment.application.port.out;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.RetrievalMethod;

/** Search10 and one Select3 acquisition; original URLs are retained only by this delivery-local bundle. */
public interface NeutralWebSourcePort extends AutoCloseable {
    Bundle search(TargetProfile target, Set<Field> missing, NeutralEnrichmentDispatch authorization);
    Bundle acquire(TargetProfile target, List<SearchSource> selected, NeutralEnrichmentDispatch authorization);
    @Override void close();
    record Stamp(RetrievalMethod method, String origin, String pageDigest, Instant observedAt, Instant publishedAt) { }
    final class Bundle implements AutoCloseable {
        private SearchAcquisition search;
        private List<SourceAcquisition> sources;
        private List<NaverDirectImageCandidates.Page> pages;
        private Map<String, Stamp> stamps;
        public Bundle(SearchAcquisition search, List<SourceAcquisition> sources, List<NaverDirectImageCandidates.Page> pages, Map<String, Stamp> stamps) {
            this.search = search; this.sources = List.copyOf(sources); this.pages = List.copyOf(pages); this.stamps = Map.copyOf(stamps);
        }
        public SearchAcquisition search() { return search; } public List<SourceAcquisition> sources() { return sources; }
        public List<NaverDirectImageCandidates.Page> pages() { return pages; } public Map<String, Stamp> stamps() { return stamps; }
        @Override public void close() { pages.forEach(NaverDirectImageCandidates.Page::close); search = null; sources = List.of(); pages = List.of(); stamps = Map.of(); }
        @Override public String toString() { return "NeutralWebBundle[<redacted>]"; }
    }
}
