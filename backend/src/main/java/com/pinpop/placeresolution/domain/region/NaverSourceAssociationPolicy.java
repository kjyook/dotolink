package com.pinpop.placeresolution.domain.region;
import java.util.UUID;
/** User-selected private description association is separate from exact identity/reward merging. */
public final class NaverSourceAssociationPolicy {
 public enum RegionComparison {MATCHED,CONFLICTED,UNVERIFIABLE,NOT_CONSTRAINED}
 public record Context(UUID owner,UUID job,long resultRevision,String sourceEntryId){public Context{if(owner==null||job==null||resultRevision<1||resultRevision>9007199254740991L||sourceEntryId==null||!sourceEntryId.matches("pc-(?:[1-9]|10)"))throw new IllegalArgumentException("invalid association context");}}
 private NaverSourceAssociationPolicy(){}
 public static boolean mayAttach(Context source,Context selected,boolean acceptedName,boolean explicitBranchConflict,RegionComparison comparison){
  return source!=null&&source.equals(selected)&&acceptedName&&!explicitBranchConflict&&comparison!=null&&comparison!=RegionComparison.CONFLICTED;
 }
}
