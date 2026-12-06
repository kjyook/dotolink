package com.pinpop.placeresolution.domain.region;
import java.util.List;
/** Comparisons use observed/evidenced administrative fields; parsing or new geocoding is not this contract. */
public final class NaverRegionComparison {
 public enum Match {MATCHED,CONFLICTED,UNVERIFIABLE,NOT_CONSTRAINED}
 public enum TownKind {LEGAL,ADMINISTRATIVE,UNKNOWN}
 public record Evidence(String firstLevel,List<String> cityDistrict,String town,TownKind townKind){
  public Evidence{cityDistrict=List.copyOf(cityDistrict);if(townKind==null)throw new IllegalArgumentException("invalid town evidence");if(firstLevel!=null)new RegionConstraintV1(firstLevel,cityDistrict);}
 }
 private NaverRegionComparison(){}
 public static Match compare(Evidence source,Evidence candidate,boolean verifiedTownEquivalence){
  if(source==null)return Match.NOT_CONSTRAINED;if(candidate==null||source.firstLevel()==null||candidate.firstLevel()==null)return Match.UNVERIFIABLE;
  if(!source.firstLevel().equals(candidate.firstLevel()))return Match.CONFLICTED;
  boolean missing=false;
  for(String required:source.cityDistrict()) {
   var actual=candidate.cityDistrict().stream().filter(value->level(value)==level(required)).findFirst();
   if(actual.isEmpty())missing=true;else if(!required.equals(actual.orElseThrow()))return Match.CONFLICTED;
  }
  if(missing)return Match.UNVERIFIABLE;
  if(source.town()!=null&&source.cityDistrict().isEmpty()&&!"세종특별자치시".equals(source.firstLevel()))return Match.UNVERIFIABLE;
  if(source.town()==null)return Match.MATCHED;if(candidate.town()==null)return Match.UNVERIFIABLE;
  if(source.town().equals(candidate.town())||verifiedTownEquivalence)return Match.MATCHED;
  return source.townKind()!=TownKind.UNKNOWN&&source.townKind()==candidate.townKind()?Match.CONFLICTED:Match.UNVERIFIABLE;
 }
 private static int level(String token){return token.endsWith("구")?2:1;}
 public static boolean selectable(Match grade){return grade!=null&&grade!=Match.CONFLICTED;}
}
