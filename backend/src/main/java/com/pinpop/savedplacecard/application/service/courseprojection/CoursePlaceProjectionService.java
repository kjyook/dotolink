package com.pinpop.savedplacecard.application.service.courseprojection;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecard.application.port.out.courseprojection.CoursePlaceProjectionRepository;

public final class CoursePlaceProjectionService implements CoursePlaceProjectionUseCase {
    private static final Pattern PREVIEW = Pattern.compile("^https://([^/?#:]+)(?::443)?/[^#]*$", Pattern.CASE_INSENSITIVE);
    private final CoursePlaceProjectionRepository repository;
    private final com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport neutral;
    public CoursePlaceProjectionService(CoursePlaceProjectionRepository repository){this(repository,null);}
    public CoursePlaceProjectionService(CoursePlaceProjectionRepository repository,com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport neutral){this.repository=Objects.requireNonNull(repository);this.neutral=neutral;}
    @Override public java.util.UUID dataEpoch(java.util.UUID owner){if(neutral==null)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);return neutral.dataEpoch(owner);}

    @Override public java.util.UUID retainRights(Request request,java.time.Instant now){
        project(request);
        try{return neutral.retain(request.ownerId(),request.dataEpoch(),repository.read(request.ownerId(),request.cardIds(),false,true).stream().filter(row->"NAVER".equals(row.origin())&&row.active()).map(CoursePlaceProjectionRepository.Card::neutral).toList(),now);}catch(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable denied){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,denied);}
    }
    @Override public void requireRetainedRights(java.util.UUID owner,java.util.UUID epoch,java.util.UUID rights){if(neutral==null)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);neutral.requireRetained(owner,epoch,rights);}
    @Override public List<Card> project(Request request) {
        try {
            var rows=repository.read(request.ownerId(),request.cardIds(),request.lock(),request.dataEpoch()!=null,request.tiktok());
            for(var row:rows)if("NAVER".equals(row.origin())){
                if(request.dataEpoch()==null)throw new Failure(Failure.Kind.PLACE_CONTRACT_REQUIRED,null);
                if(!request.dataEpoch().equals(row.dataEpoch()))throw new Failure(Failure.Kind.PLACE_DATA_EPOCH_EXPIRED,null);
                if(row.active()&&row.neutral()==null)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);
            }else if(request.dataEpoch()!=null&&"KAKAO".equals(row.origin()))throw new Failure(Failure.Kind.PLACE_DATA_EPOCH_EXPIRED,null);
            java.util.Map<java.util.UUID,com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView> neutralViews=java.util.Map.of();
            if(request.dataEpoch()!=null){if(neutral==null)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);neutralViews=neutral.authorize(request.ownerId(),request.dataEpoch(),rows.stream().filter(row->row.active()&&"NAVER".equals(row.origin())).map(CoursePlaceProjectionRepository.Card::neutral).toList());}
            var authorized=neutralViews;
            return rows.stream().map(row -> {
                if (!request.cardIds().contains(row.id())) throw new IllegalStateException("projection identity mismatch");
                if (!row.active()) return new Card(row.id(), false, null, null, null, null, null, null, null, null, null);
                var source = row.sourcePlatform() == null ? null
                        : com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport
                            .source(row.sourcePlatform(), row.sourceUrl(), row.preview());
                if("NAVER".equals(row.origin())){
                    var view=Objects.requireNonNull(authorized.get(row.id()));if("neutral-v1".equals(request.placeContract())&&"NAVER_LOCAL_PUBLIC_V1".equals(view.identityScheme()))throw new Failure(Failure.Kind.PLACE_CONTRACT_REQUIRED,null);preview(row.preview(),source);
                    return new Card(row.id(),true,"NAVER",view.name(),view.roadAddress()==null?view.lotAddress():view.roadAddress(),view.roadAddress(),view.lotAddress(),view.providerCategoryRaw(),null,null,row.preview(),narrow(view),source);
                }
                text(row.name(), 1024, false);
                boolean personal = "USER_CONFIRMED".equals(row.origin());
                if (!personal && !"KAKAO".equals(row.origin())) throw new IllegalStateException("projection origin mismatch");
                if (personal) {
                    text(row.privateAddress(), 1024, false);
                    return new Card(row.id(), true, "USER_CONFIRMED", row.name(), row.privateAddress(),
                            null, null, null, null, null, null,null,source);
                }
                text(row.road(), 1024, true); text(row.lot(), 1024, true);
                text(row.category(), 1024, true); text(row.groupCode(), 64, true); text(row.groupName(), 256, true);
                preview(row.preview(),source);
                return new Card(row.id(), true, "KAKAO", row.name(), row.road() != null ? row.road() : row.lot(),
                        row.road(), row.lot(), row.category(), row.groupCode(), row.groupName(), row.preview());
            }).toList();
        } catch(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable denied){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,denied);}
        catch(Failure denied){throw denied;}

        catch (CoursePlaceProjectionRepository.Failure failure) {
            throw new Failure(failure.temporary() ? Failure.Kind.TEMPORARILY_UNAVAILABLE : Failure.Kind.INTERNAL, failure);
        } catch (RuntimeException failure) { throw new Failure(Failure.Kind.INTERNAL, failure); }
    }
    private static Neutral narrow(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView v){return new Neutral(v.cardId(),v.placeId(),v.dataEpoch(),v.origin(),v.identityStatus(),v.rewardGroupId(),v.visitAvailability(),v.name(),v.roadAddress(),v.lotAddress(),v.providerCategoryRaw(),new Category(v.category().name(),null,null),v.libraryCategory(),v.displayCategoryLabel(),v.categoryPolicyVersion(),v.location()==null?null:new Location(v.location().longitude(),v.location().latitude()),v.coordinateKind(),new MapAction(v.mapAction().provider(),v.mapAction().mode().name(),v.mapAction().url(),v.mapAction().provenance().name()),v.revision(),v.identityScheme());}
    private static void text(String value, int maxBytes, boolean nullable) {
        if (value == null) { if (nullable) return; throw new IllegalStateException("missing projection text"); }
        if (value.getBytes(StandardCharsets.UTF_8).length > maxBytes || value.codePointCount(0, value.length()) < 1)
            throw new IllegalStateException("projection bounds exceeded");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isLowSurrogate(ch)) throw new IllegalStateException("invalid projection text");
            if (Character.isHighSurrogate(ch) && (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))))
                throw new IllegalStateException("invalid projection text");
        }
    }
    private static void preview(String value, Source source) {
        if (value == null) return;
        if (source != null && "TIKTOK".equals(source.platform())) return;
        text(value, 4096, false);
        if (Pattern.compile("[\\x{0000}-\\x{001f}\\p{Z}\\x{007f}-\\x{009f}\"<>\\\\^`{|}\\[\\]]").matcher(value).find()
                || Pattern.compile("%(?![0-9a-fA-F]{2})").matcher(value).find())
            throw new IllegalStateException("invalid preview URL");
        var match = PREVIEW.matcher(value);
        if (!match.matches()) throw new IllegalStateException("invalid preview URL");
        String host = match.group(1).toLowerCase(Locale.ROOT);
        if (host.contains("@") || !(host.equals("cdninstagram.com") || host.endsWith(".cdninstagram.com")
                || host.equals("fbcdn.net") || host.endsWith(".fbcdn.net")))
            throw new IllegalStateException("invalid preview origin");
    }

}
