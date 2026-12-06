package com.pinpop.placeresolution.application.service.proof;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** JDK-only, bounded canonical record codec. No I/O, framework, or mapper dependency in proofs. */
public final class RecoveryJson {
    private RecoveryJson() { }
    public static byte[] encode(Object value, int limit) {
        var writer = new Writer(limit);
        writer.value(value, 0);
        return writer.text.toString().getBytes(StandardCharsets.UTF_8);
    }
    public static Node parse(byte[] bytes) {
        return parse(bytes,135168);
    }
    static Node parse(byte[] bytes,int cap) {
        if(cap<0||cap>262144||bytes.length>cap)throw new TooLarge();
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var parser = new Parser(text);
            Object value = parser.value(0); parser.space();
            if (parser.index != text.length()) throw invalid();
            return new Node(value);
        } catch (java.nio.charset.CharacterCodingException malformed) { throw invalid(); }
    }
    static <T> T convert(Node node, Class<T> type) { return type.cast(convertValue(node.value, type)); }
    private static Object convertValue(Object value, Type type) {
        if (value == null) { if (type instanceof Class<?> c && c.isPrimitive()) throw invalid(); return null; }
        if (type instanceof ParameterizedType generic && generic.getRawType() == List.class) {
            if (!(value instanceof List<?> list)) throw invalid();
            return list.stream().map(item -> convertValue(item, generic.getActualTypeArguments()[0])).toList();
        }
        if (!(type instanceof Class<?> target)) throw invalid();
        if (target.isEnum() && value instanceof String text) {
            for (Object constant : target.getEnumConstants()) if (((Enum<?>)constant).name().equals(text)) return constant;
            throw invalid();
        }
        if (target == String.class) { if (!(value instanceof String)) throw invalid(); return value; }
        if (target == byte[].class) return Base64.getDecoder().decode((String) value);
        if (target == UUID.class) return UUID.fromString((String) value);
        if (target == Instant.class) return Instant.parse((String) value);
        if (target == BigDecimal.class && value instanceof BigDecimal) return value;
        if ((target == long.class || target == Long.class) && value instanceof BigDecimal n) return n.longValueExact();
        if ((target == int.class || target == Integer.class) && value instanceof BigDecimal n) return n.intValueExact();
        if ((target == boolean.class || target == Boolean.class) && value instanceof Boolean) return value;
        if (target.isRecord() && value instanceof Map<?,?> map) {
            var fields = target.getRecordComponents();
            if (fields.length != map.size()) throw invalid();
            var arguments = new Object[fields.length]; var types = new Class<?>[fields.length];
            for (int i=0;i<fields.length;i++) {
                if (!map.containsKey(fields[i].getName())) throw invalid();
                arguments[i] = convertValue(map.get(fields[i].getName()), fields[i].getGenericType());
                types[i] = fields[i].getType();
            }
            try { return target.getDeclaredConstructor(types).newInstance(arguments); }
            catch (ReflectiveOperationException invalid) { throw invalid(); }
        }
        throw invalid();
    }
    public static final class Node {
        private final Object value;
        Node(Object value) { this.value = value; }
        @SuppressWarnings("unchecked") public Map<String,Object> object(){if(!(value instanceof Map<?,?>))throw invalid();return java.util.Collections.unmodifiableMap((Map<String,Object>)value);}
        public boolean isObject() { return value instanceof Map<?,?>; }
        public int size() { return value instanceof Map<?,?> map ? map.size() : 0; }
        public Node path(String key) { return new Node(value instanceof Map<?,?> map ? map.get(key) : null); }
        public int intValue() { if (!(value instanceof BigDecimal number)) throw invalid(); return number.intValueExact(); }
    }
    public static final class TooLarge extends RuntimeException { private static final long serialVersionUID=1L; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid recovery JSON"); }
    private static final class Writer {
        final StringBuilder text = new StringBuilder(); final int limit; int bytes;
        Writer(int limit) { if (limit < 0) throw invalid(); this.limit=limit; }
        void append(String value) {
            int size=value.getBytes(StandardCharsets.UTF_8).length;
            if (size > limit-bytes) throw new TooLarge();
            bytes+=size; text.append(value);
        }
        void string(String value) {
            append("\"");
            for (int i=0;i<value.length();) {
                int cp=value.codePointAt(i); i+=Character.charCount(cp);
                if (cp>=0xD800 && cp<=0xDFFF) throw invalid();
                switch(cp) {
                    case '"' -> append("\\\""); case '\\' -> append("\\\\");
                    case '\b' -> append("\\b"); case '\f' -> append("\\f"); case '\n' -> append("\\n");
                    case '\r' -> append("\\r"); case '\t' -> append("\\t");
                    default -> append(cp<32 ? String.format(java.util.Locale.ROOT,"\\u%04x",cp) : new String(Character.toChars(cp)));
                }
            }
            append("\"");
        }
        void value(Object value, int depth) {
            if(depth>32) throw invalid();
            if(value==null) append("null");
            else if(value instanceof String s) string(s);
            else if(value instanceof UUID || value instanceof Instant || value instanceof Enum<?>) string(value.toString());
            else if(value instanceof byte[] bytes) string(Base64.getEncoder().encodeToString(bytes));
            else if(value instanceof Boolean || value instanceof Integer || value instanceof Long) append(value.toString());
            else if(value instanceof BigDecimal n) append(n.toString());
            else if(value instanceof List<?> list) {
                append("["); for(int i=0;i<list.size();i++){if(i>0)append(",");value(list.get(i),depth+1);} append("]");
            } else if(value.getClass().isRecord()) {
                append("{"); var fields=value.getClass().getRecordComponents();
                for(int i=0;i<fields.length;i++){
                    if(i>0)append(",");string(fields[i].getName());append(":");
                    try {value(fields[i].getAccessor().invoke(value),depth+1);}catch(ReflectiveOperationException failure){throw invalid();}
                } append("}");
            } else throw invalid();
        }
    }
    private static final class Parser {
        final String text; int index;
        Parser(String text){this.text=text;}
        void space(){while(index<text.length() && " \t\r\n".indexOf(text.charAt(index))>=0)index++;}
        boolean take(char c){space();if(index<text.length()&&text.charAt(index)==c){index++;return true;}return false;}
        Object value(int depth){
            if(depth>32)throw invalid(); space();if(index>=text.length())throw invalid();char c=text.charAt(index);
            if(c=='"')return string();
            if(take('{')){
                Map<String,Object> map=new LinkedHashMap<>(); if(take('}'))return map;
                do {space();String key=string();if(map.containsKey(key)||!take(':'))throw invalid();map.put(key,value(depth+1));}while(take(','));
                if(!take('}'))throw invalid();return map;
            }
            if(take('[')){
                List<Object> list=new ArrayList<>();if(take(']'))return list;
                do{list.add(value(depth+1));}while(take(','));if(!take(']'))throw invalid();return list;
            }
            for(String literal:List.of("true","false","null")) if(text.startsWith(literal,index)){index+=literal.length();return literal.equals("null")?null:literal.equals("true");}
            int start=index;while(index<text.length()&&"0123456789eE+-.".indexOf(text.charAt(index))>=0)index++;
            String number=text.substring(start,index);
            if(!number.matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"))throw invalid();
            return new BigDecimal(number);
        }
        String string(){
            if(index>=text.length()||text.charAt(index++)!='"')throw invalid();StringBuilder result=new StringBuilder();
            while(index<text.length()){
                char c=text.charAt(index++);if(c=='"'){
                    String s=result.toString();for(int i=0;i<s.length();i++){char u=s.charAt(i);if(Character.isHighSurrogate(u)){if(++i>=s.length()||!Character.isLowSurrogate(s.charAt(i)))throw invalid();}else if(Character.isLowSurrogate(u))throw invalid();}return s;
                }
                if(c<32)throw invalid();if(c!='\\'){result.append(c);continue;}if(index>=text.length())throw invalid();
                char escaped=text.charAt(index++);switch(escaped){
                    case '"','\\','/' -> result.append(escaped);case 'b'->result.append('\b');case 'f'->result.append('\f');
                    case 'n'->result.append('\n');case 'r'->result.append('\r');case 't'->result.append('\t');
                    case 'u'->{if(index+4>text.length()||!text.substring(index,index+4).matches("[0-9a-fA-F]{4}"))throw invalid();result.append((char)Integer.parseInt(text.substring(index,index+4),16));index+=4;}
                    default->throw invalid();
                }
            }throw invalid();
        }
    }
}
