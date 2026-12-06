package com.pinpop.placeresolution.domain.region;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** Observed administrative tokens; no inferred city, town equivalence or substring matching. */
public final class NaverAddressEvidence {
    private NaverAddressEvidence() { }
    public static NaverRegionComparison.Evidence parse(String value, boolean legalAddress) {
        if(value==null||value.isBlank())return null;
        var tokens=Normalizer.normalize(value,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+"," ").strip().split(" ");
        int at=0;String first=RegionConstraintV1.canonicalizeFirstLevel(tokens[at]).orElse(null);if(first!=null)at++;
        var lower=new ArrayList<String>();
        if(at<tokens.length&&tokens[at].matches("[가-힣0-9]+(?:시|군)"))lower.add(tokens[at++]);
        if(at<tokens.length&&tokens[at].matches("[가-힣0-9]+구"))lower.add(tokens[at++]);
        String town=at<tokens.length&&tokens[at].matches("[가-힣0-9]+(?:동|읍|면|가)")?tokens[at]:null;
        return new NaverRegionComparison.Evidence(first,lower,town,legalAddress?NaverRegionComparison.TownKind.LEGAL:NaverRegionComparison.TownKind.UNKNOWN);
    }
    public static NaverRegionComparison.Evidence source(String sourceAddress,String sourceRegion) {
        var address=parse(sourceAddress,true);var region=parse(sourceRegion,false);
        var upper=parse(NaverNamedQueryPlan.administrativePrefix(sourceAddress,sourceRegion),false);
        if(upper==null&&address==null&&region==null)return null;
        var town=address!=null&&address.town()!=null?address:region;
        if(address!=null&&region!=null&&NaverRegionComparison.compare(
                new NaverRegionComparison.Evidence(address.firstLevel(),address.cityDistrict(),null,address.townKind()),
                new NaverRegionComparison.Evidence(region.firstLevel(),region.cityDistrict(),null,region.townKind()),false)==NaverRegionComparison.Match.CONFLICTED)town=address;
        return new NaverRegionComparison.Evidence(upper==null?null:upper.firstLevel(),upper==null?List.of():upper.cityDistrict(),town==null?null:town.town(),town==null?NaverRegionComparison.TownKind.UNKNOWN:town.townKind());
    }
    public static String collectionAndEntry(String entry,String collection) {
        if(entry==null||entry.isBlank())return collection;
        if(collection==null||collection.isBlank())return entry;
        var local=parse(entry,false);var common=parse(collection,false);
        if(local!=null&&common!=null&&NaverRegionComparison.compare(local,common,false)==NaverRegionComparison.Match.CONFLICTED)return entry;
        String administrative=NaverNamedQueryPlan.administrativePrefix(entry,collection);
        String town=local!=null&&local.town()!=null?local.town():common==null?null:common.town();
        if(administrative.isEmpty())return entry;
        if(town!=null&&!administrative.equals(town))return administrative+" "+town;
        return administrative;
    }
    public static NaverRegionComparison.Match compare(String sourceAddress,String sourceRegion,String candidateRoad,String candidateLot) {
        var source=source(sourceAddress,sourceRegion);if(source==null)return NaverRegionComparison.Match.NOT_CONSTRAINED;
        var lot=parse(candidateLot,true);var road=parse(candidateRoad,false);
        var compared=NaverRegionComparison.compare(source,lot==null?road:lot,false);
        // A complete observed building address is stronger evidence than a town
        // nickname. Keep upper-level conflicts and floor/unit checks independent.
        if(sameObservedBuilding(sourceAddress,source,candidateRoad,candidateLot,road,lot))
            return NaverRegionComparison.Match.MATCHED;
        if(compared==NaverRegionComparison.Match.UNVERIFIABLE&&road!=null) {
            var roadComparison=NaverRegionComparison.compare(source,road,false);
            if(roadComparison==NaverRegionComparison.Match.CONFLICTED)return roadComparison;
        }
        return compared;
    }
    /** Same numbered road/lot address; explicit floor/unit evidence must also agree. */
    public static boolean exactAddressMatch(String sourceAddress,String candidateRoad,String candidateLot) {
        var expected=NaverBuildingAddress.parse(sourceAddress);
        if(expected.isEmpty()||compare(sourceAddress,null,candidateRoad,candidateLot)!=NaverRegionComparison.Match.MATCHED)return false;
        if(!precise(floor(sourceAddress,candidateRoad,candidateLot,false))||!precise(floor(sourceAddress,candidateRoad,candidateLot,true)))return false;
        for(String raw:new String[]{candidateRoad,candidateLot}) {
            var actual=NaverBuildingAddress.parse(raw);
            if(actual.isPresent()&&expected.orElseThrow().road()==actual.orElseThrow().road()
                    &&expected.orElseThrow().sameBuilding(actual.orElseThrow()))return true;
        }
        return false;
    }
    public static boolean hasLocalAddressConstraint(String address) {
        return hasLocalAddressConstraint(address,null);
    }
    public static boolean hasLocalAddressConstraint(String address,String region) {
        if(address==null||address.isBlank())return false;
        var evidence=source(address,region);
        return roadName(address)!=null||evidence!=null&&evidence.town()!=null;
    }
    /** Fallback evidence is the observed road name or legal town, never district alone. */
    public static boolean looseAddressMatch(String sourceAddress,String candidateRoad,String candidateLot) {
        return looseAddressMatch(sourceAddress,null,candidateRoad,candidateLot);
    }
    public static boolean looseAddressMatch(String sourceAddress,String sourceRegion,String candidateRoad,String candidateLot) {
        if(compare(sourceAddress,sourceRegion,candidateRoad,candidateLot)==NaverRegionComparison.Match.CONFLICTED)return false;
        String street=roadName(sourceAddress);
        if(street!=null&&street.equals(roadName(candidateRoad)))return true;
        var source=source(sourceAddress,sourceRegion);var lot=parse(candidateLot,true);
        return source!=null&&source.town()!=null&&lot!=null&&source.town().equals(lot.town());
    }
    private static boolean precise(NaverRegionComparison.Match value) {
        return value==NaverRegionComparison.Match.MATCHED||value==NaverRegionComparison.Match.NOT_CONSTRAINED;
    }
    private static String roadName(String address) {
        if(address==null)return null;
        String normalized=Normalizer.normalize(address,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+"," ").strip()
                .replaceAll("(대로|로) ([0-9]+(?:번)?길)","$1$2");
        String found=null;
        for(String token:normalized.split(" "))if(token.matches("[가-힣0-9·]+(?:대로|로|길)"))found=token;
        return found;
    }
    private static boolean sameObservedBuilding(String raw,NaverRegionComparison.Evidence source,
            String candidateRoad,String candidateLot,NaverRegionComparison.Evidence road,NaverRegionComparison.Evidence lot) {
        var expected=NaverBuildingAddress.parse(raw);
        if(expected.isEmpty())return false;
        var upper=new NaverRegionComparison.Evidence(source.firstLevel(),source.cityDistrict(),null,source.townKind());
        for(var actual:new NaverRegionComparison.Evidence[]{road,lot}) {
            if(actual!=null&&NaverRegionComparison.compare(upper,
                    new NaverRegionComparison.Evidence(actual.firstLevel(),actual.cityDistrict(),null,actual.townKind()),false)
                    ==NaverRegionComparison.Match.CONFLICTED)return false;
        }
        for(String actual:new String[]{candidateRoad,candidateLot}) {
            var building=NaverBuildingAddress.parse(actual);
            if(building.isPresent()&&expected.orElseThrow().road()==building.orElseThrow().road()
                    &&expected.orElseThrow().sameBuilding(building.orElseThrow()))return true;
        }
        return false;
    }
    public static NaverRegionComparison.Match floor(String sourceAddress,String road,String lot,boolean unit) {
        var source=NaverBuildingAddress.parse(sourceAddress);
        if(source.isEmpty())return NaverRegionComparison.Match.NOT_CONSTRAINED;
        String required=unit?source.orElseThrow().unit():source.orElseThrow().floor();
        if(required==null)return NaverRegionComparison.Match.NOT_CONSTRAINED;
        String observed=null;
        for(String address:new String[]{road,lot}) {
            var parsed=NaverBuildingAddress.parse(address);if(parsed.isEmpty())continue;
            String value=unit?parsed.orElseThrow().unit():parsed.orElseThrow().floor();
            if(value!=null) {
                if(observed!=null&&!observed.equals(value))return NaverRegionComparison.Match.UNVERIFIABLE;
                observed=value;
            }
        }
        return observed==null?NaverRegionComparison.Match.UNVERIFIABLE:required.equals(observed)?NaverRegionComparison.Match.MATCHED:NaverRegionComparison.Match.CONFLICTED;
    }
}
