package prismly;

import java.util.*;
import static prismly.Assert.*;

public class JsonTest {
    static void rejects(String s) { throwsEx(Json.JsonException.class, () -> Json.parse(s)); }

    @Test public void parsesObjectsArraysAndScalars() {
        Map<?, ?> m = (Map<?, ?>) Json.parse("{\"a\":1,\"b\":[true,false,null],\"c\":\"x\",\"d\":1.5,\"e\":{\"f\":-7}}");
        eq(1L, m.get("a"));
        eq(Arrays.asList(true, false, null), m.get("b"));
        eq("x", m.get("c"));
        eq(1.5, m.get("d"));
        eq(-7L, ((Map<?, ?>) m.get("e")).get("f"));
    }

    @Test public void toleratesWhitespace() {
        eq(1L, ((Map<?, ?>) Json.parse(" \n\t{ \"a\" :\r\n 1 }  ")).get("a"));
    }

    @Test public void decodesEscapesAndSurrogatePairs() {
        eq("a\"b\\c/d\b\f\n\r\t", Json.parse("\"a\\\"b\\\\c\\/d\\b\\f\\n\\r\\t\""));
        eq("\uD83D\uDE00", Json.parse("\"\\ud83d\\ude00\""));
        eq("é", Json.parse("\"\\u00e9\""));
    }

    @Test public void rejectsLoneSurrogates() {
        rejects("\"\\ud83d\"");
        rejects("\"\\ude00\"");
        rejects("\"\\ud83dx\"");
    }

    @Test public void rejectsTrailingGarbageAndEmptyInput() {
        rejects("{} x"); rejects("1 2"); rejects(""); rejects("   ");
        throwsEx(Json.JsonException.class, () -> Json.parse(null));
    }

    @Test public void rejectsDuplicateKeys() { rejects("{\"a\":1,\"a\":2}"); }

    @Test public void rejectsTruncatedAndMalformedStructures() {
        for (String s : new String[]{"{", "[", "[1,", "{\"a\"", "{\"a\":", "{\"a\":}", "{a:1}", "[1 2]", "{\"a\":1,}", "[1,]", "\"abc", "tru", "nul", "{'a':1}"})
            rejects(s);
    }

    @Test public void rejectsInvalidNumbers() {
        for (String s : new String[]{"01", "1.", "-", ".5", "NaN", "Infinity", "-Infinity", "+1", "1e", "0x10", "1e999", "--1"})
            rejects(s);
    }

    @Test public void rejectsIntegerOverflow() { rejects("99999999999999999999"); }

    @Test public void rejectsRawControlCharactersInStrings() {
        rejects("\"a\tb\""); rejects("\"a\nb\""); rejects("\"a\u0000b\"");
    }

    @Test public void rejectsBadEscapes() { rejects("\"\\x\""); rejects("\"\\u12\""); rejects("\"\\u12zz\""); rejects("\"\\"); }

    @Test public void limitsNestingDepth() {
        Json.parse("[".repeat(20) + "]".repeat(20));
        rejects("[".repeat(100) + "]".repeat(100));
        rejects("{\"a\":".repeat(100) + "1" + "}".repeat(100));
    }

    @Test public void writerEscapesHtmlAndControlCharacters() {
        String out = Json.write("</script><b>&'\u2028\u0001\"\\");
        for (String bad : new String[]{"<", ">", "&", "'", "\u2028", "\u0001"}) notContains(out, bad);
        contains(out, "\\u003c/script\\u003e");
        eq("</script><b>&'\u2028\u0001\"\\", Json.parse(out));
    }

    @Test public void roundTripsNestedData() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "héllo \"quoted\"\n");
        m.put("n", 42L);
        m.put("d", 2.5);
        m.put("b", true);
        m.put("z", null);
        m.put("l", List.of(1L, "two", List.of(), Map.of()));
        eq(m, Json.parse(Json.write(m)));
    }

    @Test public void writerHandlesNumbersAndSpecialDoubles() {
        eq("[1,2,3,null,2.5]", Json.write(Arrays.asList(1, 2L, 3.0, Double.NaN, 2.5)));
        eq("null", Json.write(Double.POSITIVE_INFINITY));
    }

    @Test public void writerRejectsUnknownTypes() { throwsEx(IllegalArgumentException.class, () -> Json.write(new Object())); }

    @Test public void fuzzNeverThrowsAnythingButJsonException() {
        Random r = new Random(1234);
        String seed = "{\"url\":\"https://example.com/a?b=c\",\"n\":[1,2.5,-3e2,true,null],\"o\":{\"k\":\"\\u00e9\\n\"}}";
        String alphabet = "{}[]\":,\\ \n0123456789.eE+-truefalsn/u\u00e9";
        for (int i = 0; i < 20000; i++) {
            String s;
            if (i % 3 == 0) s = seed.substring(0, r.nextInt(seed.length()));
            else if (i % 3 == 1) { StringBuilder sb = new StringBuilder(seed); sb.setCharAt(r.nextInt(sb.length()), alphabet.charAt(r.nextInt(alphabet.length()))); s = sb.toString(); }
            else { StringBuilder sb = new StringBuilder(); for (int k = r.nextInt(30); k > 0; k--) sb.append(alphabet.charAt(r.nextInt(alphabet.length()))); s = sb.toString(); }
            try { Json.parse(s); } catch (Json.JsonException ignored) { }
        }
    }
}
