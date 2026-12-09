package com.bluegrain.obdscript;

import java.util.*;
import java.nio.*;
import java.nio.charset.*;

/** Bounded strict JSON shared by JVM tooling and Android, including duplicate-key rejection. */
public final class Json {
    private final String input;
    private int at;
    private Json(String input) { this.input = input; }
    public static Object parse(byte[] bytes, int limit) {
        if (bytes.length == 0 || bytes.length > limit) throw new IllegalArgumentException("JSON size");
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            Json parser = new Json(text); Object result = parser.value(0); parser.space();
            if (parser.at != text.length()) throw new IllegalArgumentException("Trailing JSON");
            return result;
        } catch (CharacterCodingException error) { throw new IllegalArgumentException("Invalid UTF-8", error); }
    }
    public static Object parse(String text, int limit) { return parse(text.getBytes(StandardCharsets.UTF_8), limit); }
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Object value) {
        if (!(value instanceof Map)) throw new IllegalArgumentException("Expected object");
        return (Map<String,Object>)value;
    }
    @SuppressWarnings("unchecked") public static List<Object> array(Object value) {
        if (!(value instanceof List)) throw new IllegalArgumentException("Expected array");
        return (List<Object>)value;
    }
    public static String string(Object value) {
        if (!(value instanceof String)) throw new IllegalArgumentException("Expected string"); return (String)value;
    }
    public static long integer(Object value) {
        if (!(value instanceof Long) && !(value instanceof Integer)) throw new IllegalArgumentException("Expected integer");
        return ((Number)value).longValue();
    }
    public static void fields(Map<String,Object> map, String... names) {
        if (!map.keySet().equals(new HashSet<>(Arrays.asList(names)))) throw new IllegalArgumentException("Unexpected JSON fields");
    }
    private void space() { while (at < input.length() && " \t\r\n".indexOf(input.charAt(at)) >= 0) at++; }
    private char take() { if (at >= input.length()) throw new IllegalArgumentException("Incomplete JSON"); return input.charAt(at++); }
    private Object value(int depth) {
        if (depth > 32) throw new IllegalArgumentException("JSON nesting"); space(); char c = take();
        if (c == '"') return quoted();
        if (c == '{') {
            Map<String,Object> map = new LinkedHashMap<>(); space();
            if (at < input.length() && input.charAt(at) == '}') { at++; return map; }
            do { space(); if (take() != '"') throw new IllegalArgumentException("Object key"); String key = quoted();
                space(); if (take() != ':') throw new IllegalArgumentException("Object colon");
                if (map.containsKey(key)) throw new IllegalArgumentException("Duplicate JSON key");
                map.put(key, value(depth + 1)); space(); c = take();
                if (c == '}') return map;
            } while (c == ','); throw new IllegalArgumentException("Object delimiter");
        }
        if (c == '[') {
            List<Object> list = new ArrayList<>(); space();
            if (at < input.length() && input.charAt(at) == ']') { at++; return list; }
            do { list.add(value(depth + 1)); space(); c = take(); if (c == ']') return list;
            } while (c == ','); throw new IllegalArgumentException("Array delimiter");
        }
        at--; int start = at;
        if (input.startsWith("true",at)) { at+=4; return true; }
        if (input.startsWith("false",at)) { at+=5; return false; }
        if (input.startsWith("null",at)) { at+=4; return null; }
        while (at < input.length() && "0123456789eE+-.".indexOf(input.charAt(at)) >= 0) at++;
        String number = input.substring(start,at);
        if (!number.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) throw new IllegalArgumentException("JSON value");
        if (number.indexOf('.') < 0 && number.indexOf('e') < 0 && number.indexOf('E') < 0) return Long.valueOf(number);
        double n = Double.parseDouble(number); if (!Double.isFinite(n)) throw new IllegalArgumentException("Non-finite JSON"); return n;
    }
    private String quoted() {
        StringBuilder out = new StringBuilder(); char c;
        while ((c=take()) != '"') {
            if (c < 32) throw new IllegalArgumentException("Control in JSON string");
            if (c == '\\') {
                c=take(); switch(c) {
                    case '"': case '\\': case '/': break;
                    case 'b': c='\b'; break; case 'f': c='\f'; break;
                    case 'n': c='\n'; break; case 'r': c='\r'; break; case 't': c='\t'; break;
                    case 'u':
                        if (at+4 > input.length()) throw new IllegalArgumentException("Unicode escape");
                        String hex=input.substring(at,at+4); if (!hex.matches("[0-9a-fA-F]{4}")) throw new IllegalArgumentException("Unicode escape");
                        c=(char)Integer.parseInt(hex,16); at+=4; break;
                    default: throw new IllegalArgumentException("JSON escape");
                }
            }
            out.append(c);
        }
        for (int i=0;i<out.length();i++) {
            char s=out.charAt(i);
            if (Character.isHighSurrogate(s)) { if (++i>=out.length() || !Character.isLowSurrogate(out.charAt(i))) throw new IllegalArgumentException("Unpaired surrogate"); }
            else if (Character.isLowSurrogate(s)) throw new IllegalArgumentException("Unpaired surrogate");
        }
        return out.toString();
    }
    public static String write(Object value) {
        if (value == null) return "null";
        if (value instanceof String) {
            StringBuilder out=new StringBuilder("\""); String text=(String)value;
            for (int i=0;i<text.length();i++) { char c=text.charAt(i);
                if (Character.isHighSurrogate(c) && (i+1>=text.length() || !Character.isLowSurrogate(text.charAt(i+1)))) throw new IllegalArgumentException("Unpaired surrogate");
                if (Character.isLowSurrogate(c) && (i==0 || !Character.isHighSurrogate(text.charAt(i-1)))) throw new IllegalArgumentException("Unpaired surrogate");
                if (c=='"' || c=='\\') out.append('\\').append(c);
                else if (c<32 || c=='\u2028' || c=='\u2029') out.append(String.format(Locale.ROOT,"\\u%04x",(int)c));
                else out.append(c);
            } return out.append('"').toString();
        }
        if (value instanceof Boolean) return value.toString();
        if (value instanceof Number) { if (!Double.isFinite(((Number)value).doubleValue())) throw new IllegalArgumentException("Non-finite"); return value.toString(); }
        if (value instanceof Map) {
            List<String> parts=new ArrayList<>(); Map<String,Object> map=map(value);
            for (String key:new TreeSet<>(map.keySet())) parts.add(write(key)+":"+write(map.get(key))); return "{"+String.join(",",parts)+"}";
        }
        if (value instanceof List) { List<String> parts=new ArrayList<>(); for(Object item:array(value)) parts.add(write(item)); return "["+String.join(",",parts)+"]"; }
        throw new IllegalArgumentException("Non-JSON value");
    }
}
