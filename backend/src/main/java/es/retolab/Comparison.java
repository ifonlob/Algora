package es.retolab;

final class Comparison {
    static final String VERSION = "lf-exacto-v1";

    record Difference(int line, int column, String expectedLine, String actualLine, String expectedChar, String actualChar) {}

    private Comparison() {}

    static Difference firstDifference(String expected, String actual) {
        String left = expected.replace("\r\n", "\n");
        String right = actual.replace("\r\n", "\n");
        int index = 0;
        int line = 1;
        int column = 1;
        int start = 0;
        while (index < left.length() && index < right.length()) {
            int a = left.codePointAt(index);
            if (a != right.codePointAt(index)) break;
            index += Character.charCount(a);
            if (a == '\n') {
                line++;
                column = 1;
                start = index;
            } else {
                column++;
            }
        }
        if (index == left.length() && index == right.length()) return null;
        return new Difference(line, column, lineText(left, start), lineText(right, start),
                characterAt(left, index), characterAt(right, index));
    }

    private static String characterAt(String text, int index) {
        return index == text.length() ? null : new String(Character.toChars(text.codePointAt(index)));
    }

    private static String lineText(String text, int start) {
        int end = text.indexOf('\n', start);
        return text.substring(start, end < 0 ? text.length() : end);
    }
}
