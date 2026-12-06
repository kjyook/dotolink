package com.pinpop.placeidentity.application.port.in;

import java.text.Normalizer;
import java.util.Map;
import java.util.UUID;
import java.math.BigDecimal;

/** Full tuple equality accompanies the digest index. No branch stripping or coordinate rounding. */
public final class NeutralIdentityKeys {
    public enum AddressKind { ROAD,LOT }
    public record Tuple(UUID owner,String name,AddressKind addressKind,String addressTuple) {
        public Tuple {java.util.Objects.requireNonNull(owner);java.util.Objects.requireNonNull(addressKind);name=normalizeName(name);addressTuple=normalizeAddress(addressTuple);if(!completeAddress(addressKind,addressTuple))throw new IllegalArgumentException("incomplete identity address");}
        public String identityDigest(){return NeutralSelectionDigests.hash(out->{for(String v:java.util.List.of("identity-binding.v1",owner.toString(),"NAVER",name,addressKind.name(),addressTuple))NeutralSelectionDigests.field(out,v);});}
        /** Caller supplies the observed complete building address, without floor/unit; never a query hint. */
        public String rewardDigest(String observedBuildingAddress){String building=normalizeAddress(observedBuildingAddress);if(!completeAddress(addressKind,building))throw new IllegalArgumentException("incomplete reward address");return NeutralSelectionDigests.hash(out->{for(String v:java.util.List.of("reward-key.v1",owner.toString(),name,addressKind.name(),building))NeutralSelectionDigests.field(out,v);});}
    }
    private static final Map<String,String> CITIES=Map.ofEntries(
        Map.entry("서울","서울특별시"),Map.entry("부산","부산광역시"),Map.entry("대구","대구광역시"),Map.entry("인천","인천광역시"),Map.entry("광주","광주광역시"),Map.entry("대전","대전광역시"),Map.entry("울산","울산광역시"),Map.entry("세종","세종특별자치시"),Map.entry("경기","경기도"),Map.entry("강원","강원특별자치도"),Map.entry("강원도","강원특별자치도"),Map.entry("충북","충청북도"),Map.entry("충남","충청남도"),Map.entry("전북","전북특별자치도"),Map.entry("전라북도","전북특별자치도"),Map.entry("전남","전라남도"),Map.entry("경북","경상북도"),Map.entry("경남","경상남도"),Map.entry("제주","제주특별자치도"),Map.entry("제주도","제주특별자치도"));
    private NeutralIdentityKeys(){}
    private static boolean completeAddress(AddressKind kind,String address){
        if(address.indexOf('/')>=0)return false;
        String[] parts=address.split(" ");
        if(parts.length<3||!CITIES.containsValue(parts[0]))return false;
        if(!"세종특별자치시".equals(parts[0])&&(parts.length<4||!parts[1].matches("[가-힣0-9]+(?:시|군|구)")))return false;
        String locator=kind==AddressKind.ROAD?"[가-힣A-Za-z0-9·.]+(?:대로|로|길)":"[가-힣0-9]+(?:동|리|가)";
        return address.matches(".+\\s"+locator+"\\s(?:산\\s*)?[0-9]+(?:-[0-9]+)?(?:\\s.*)?");
    }
    public static String normalizeName(String raw){
        if(raw==null)throw new IllegalArgumentException("invalid identity name");
        // Only the provider's highlight tags are presentation markup; punctuation remains identity.
        String name=raw.replaceAll("(?i)</?b>","");name=decodeOnce(name);return canonical(name,1024);
    }
    public static String normalizeAddress(String raw){String address=canonical(raw,2048);int boundary=address.indexOf(' ');String city=boundary<0?address:address.substring(0,boundary);return CITIES.getOrDefault(city,city)+(boundary<0?"":address.substring(boundary));}
    private static String canonical(String raw,int cap){if(raw==null)throw new IllegalArgumentException("invalid identity text");String value=Normalizer.normalize(raw,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+"," ").strip();NeutralPlaceContracts.text(value,cap);return value;}
    private static String decodeOnce(String raw){
        var matcher=java.util.regex.Pattern.compile("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|amp|lt|gt|quot|apos|nbsp);").matcher(raw);var out=new StringBuilder();
        while(matcher.find()){String v=matcher.group(1);String replacement=switch(v){case "amp"->"&";case "lt"->"<";case "gt"->">";case "quot"->"\"";case "apos"->"'";case "nbsp"->" ";default->numeric(v);};matcher.appendReplacement(out,java.util.regex.Matcher.quoteReplacement(replacement));}return matcher.appendTail(out).toString();
    }
    private static String numeric(String value){try{int cp=value.matches("#[xX].*")?Integer.parseInt(value.substring(2),16):Integer.parseInt(value.substring(1));if(!Character.isValidCodePoint(cp)||(cp>=0xd800&&cp<=0xdfff))throw new NumberFormatException();return new String(Character.toChars(cp));}catch(NumberFormatException invalid){throw new IllegalArgumentException("invalid identity entity");}}
    public static boolean automaticReuseAllowed(NeutralPlaceContracts.Match floor,NeutralPlaceContracts.Match unit,
            BigDecimal oldLongitude,BigDecimal oldLatitude,NeutralPlaceContracts.CoordinateKind oldKind,
            BigDecimal newLongitude,BigDecimal newLatitude,NeutralPlaceContracts.CoordinateKind newKind){
        if(floor==NeutralPlaceContracts.Match.CONFLICTED||unit==NeutralPlaceContracts.Match.CONFLICTED)return false;
        if(oldLongitude==null||oldLatitude==null||newLongitude==null||newLatitude==null)return true;
        if(oldKind!=newKind)return false;
        double x1=Math.toRadians(oldLatitude.doubleValue()),x2=Math.toRadians(newLatitude.doubleValue());
        double dlat=x2-x1,dlng=Math.toRadians(newLongitude.subtract(oldLongitude).doubleValue());
        double hav=Math.pow(Math.sin(dlat/2),2)+Math.cos(x1)*Math.cos(x2)*Math.pow(Math.sin(dlng/2),2);
        return 6371008.8*2*Math.asin(Math.min(1,Math.sqrt(hav)))<=30;
    }
}
