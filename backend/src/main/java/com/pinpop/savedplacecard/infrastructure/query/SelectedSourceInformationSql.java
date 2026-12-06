package com.pinpop.savedplacecard.infrastructure.query;

import com.pinpop.extraction.application.port.in.SocialSourceContract;

/** Bounded lateral projection after owner/card filtering; source selection precedes history limits. */
public final class SelectedSourceInformationSql {
    private SelectedSourceInformationSql() { }
    public static String lateral(String card) {
        if (!java.util.Set.of("card", "page").contains(card)) throw new IllegalArgumentException("Unexpected SQL alias");
        return """
            left join lateral (
                select source.normalized_url as selected_source_url, source.platform as selected_source_platform, context.place_context::text as selected_context
                from pinpop.user_place_card_sources link
                join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
                left join pinpop.source_place_contexts context on context.source_context_snapshot_id=link.source_context_snapshot_id
                    and context.place_context_id=link.source_place_context_id
                where link.user_id=%1$s.user_id and link.card_id=%1$s.card_id and %1$s.place_origin='KAKAO'
                    and (%1$s.selected_source_information_source_id is not null and source.id=%1$s.selected_source_information_source_id
                      or %1$s.selected_source_information_source_id is null and context.place_context->>'status'='AVAILABLE')
                order by case when source.id=%1$s.representative_source_id then 0 else 1 end, link.linked_at desc, source.id desc
                limit 1
            ) selected_info on true
            """.formatted(card);
    }
    public static java.util.List<String> keywords(java.sql.ResultSet row) throws java.sql.SQLException {
        return keywords(row, false);
    }
    public static java.util.List<String> keywords(java.sql.ResultSet row, boolean tiktok) throws java.sql.SQLException {
        return keywords(row, SocialSourceContract.tiktok(tiktok));
    }
    public static java.util.List<String> keywords(java.sql.ResultSet row, SocialSourceContract contract)
            throws java.sql.SQLException {
        String platform = row.getString("selected_source_platform");
        if ("TIKTOK".equals(platform) && !contract.includesTikTok()
                || "YOUTUBE".equals(platform) && !contract.includesYoutube()) return java.util.List.of();
        String context = row.getString("selected_context");
        var information = com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository.information(row.getString("selected_source_url"), context);
        if (row.getObject("selected_source_information_source_id") != null && information == null)
            throw new IllegalArgumentException("Selected information is unavailable");
        return com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.selectedInformation(information);
    }
}
