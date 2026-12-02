package cz.localvoice.app;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DictationFormatter implements AutoCloseable {
    private static final char SPACE = '▁';
    private static final Pattern WORDS = Pattern.compile("[^\\u0009-\\u000D\\u001C-\\u0020\\u0085\\p{Z}]+");
    private static final int MAX_TOKENS = 512;
    private static final int WINDOW_CHARS = 200;
    private static final int WINDOW_TOKENS = 64;
    private static final int CONTEXT_CHARS = 32;

    private final Map<Integer, Integer> chars = new HashMap<>(32768);
    private final int[] bytes = new int[256];
    private final long[] keys;
    private final int[] ranks;
    private final int[] results;
    private final Map<String, Integer> added = new HashMap<>();
    private final Map<String, Boolean> strip = new HashMap<>();
    private final Pattern addedPattern;
    private final String[] labels;
    private final List<FormattedPrefix> prefixes = new ArrayList<>();
    private String previousInput = "";
    private int[] lastIds;
    private int[] lastClasses;
    private long session;

    private static final class FormattedPrefix {
        final int end;
        final int contextEnd;
        final String text;

        FormattedPrefix(int end, int contextEnd, String text) {
            this.end = end;
            this.contextEnd = contextEnd;
            this.text = text;
        }
    }

    static final class Token {
        final int id;
        final int end;
        Token(int id, int end) { this.id = id; this.end = end; }
    }

    DictationFormatter(DataInputStream input) throws IOException {
        require(input.readInt() == 0x53465031, "Tokenizer format");
        int singles = input.readInt();
        require(singles == 20722, "Code point count");
        for (int i = 0; i < singles; i++) chars.put(input.readInt(), input.readInt());
        for (int i = 0; i < bytes.length; i++) bytes[i] = input.readInt();
        int pairs = input.readInt();
        require(pairs == 580604, "Merge count");
        keys = new long[pairs];
        ranks = new int[pairs];
        results = new int[pairs];
        for (int i = 0; i < pairs; i++) {
            keys[i] = key(input.readInt(), input.readInt());
            ranks[i] = input.readInt();
            results[i] = input.readInt();
            require(i == 0 || keys[i] > keys[i - 1], "Merge ordering");
        }
        int addedCount = input.readInt();
        require(addedCount == 249, "Added token count");
        for (int i = 0; i < addedCount; i++) {
            int id = input.readInt();
            boolean lstrip = input.readBoolean();
            String text = readText(input);
            added.put(text, id);
            strip.put(text, lstrip);
        }
        List<String> alternatives = new ArrayList<>(added.keySet());
        alternatives.sort((a, b) -> Integer.compare(b.length(), a.length()));
        alternatives.replaceAll(Pattern::quote);
        addedPattern = Pattern.compile(String.join("|", alternatives));
        require(input.readInt() == 18, "Model labels");
        labels = new String[18];
        for (int i = 0; i < labels.length; i++) labels[i] = readText(input);
        require(input.read() == -1, "Trailing tokenizer bytes");
    }

    private static String readText(DataInputStream input) throws IOException {
        int size = input.readInt();
        require(size > 0 && size <= 1024, "Invalid tokenizer string length");
        byte[] data = new byte[size];
        input.readFully(data);
        return new String(data, StandardCharsets.UTF_8);
    }

    static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }

    private static long key(int left, int right) {
        return ((long) left << 32) | Integer.toUnsignedLong(right);
    }

    List<Token> tokens(String text) {
        List<Token> tokens = new ArrayList<>();
        tokens.add(new Token(2, 0));
        Matcher matcher = addedPattern.matcher(text);
        int previous = 0;
        while (matcher.find()) {
            int end = matcher.start();
            if (strip.get(matcher.group())) {
                while (end > previous && addedWhitespace(text.charAt(end - 1))) end--;
            }
            tokenizeOrdinary(text, previous, end, tokens);
            tokens.add(new Token(added.get(matcher.group()), matcher.end()));
            previous = matcher.end();
        }
        tokenizeOrdinary(text, previous, text.length(), tokens);
        if (tokens.size() >= MAX_TOKENS) tokens.subList(MAX_TOKENS - 1, tokens.size()).clear();
        tokens.add(new Token(1, 0));
        return tokens;
    }

    private void tokenizeOrdinary(String text, int start, int end, List<Token> tokens) {
        if (start == end) return;
        List<Token> segment = new ArrayList<>();
        if (!isSpace(text.charAt(start))) {
            int leadingEnd = start + Character.charCount(text.codePointAt(start));
            segment.add(new Token(chars.get((int) SPACE), leadingEnd));
        }
        for (int index = start; index < end; ) {
            int cp = text.codePointAt(index);
            int next = index + Character.charCount(cp);
            if (isSpace(cp)) {
                merge(segment, tokens);
                segment.clear();
                cp = SPACE;
            }
            Integer id = chars.get(cp);
            if (id != null) {
                segment.add(new Token(id, next));
            } else {
                byte[] encoded = text.substring(index, next).getBytes(StandardCharsets.UTF_8);
                boolean known = true;
                for (byte value : encoded) known &= bytes[Byte.toUnsignedInt(value)] >= 0;
                if (known) {
                    for (byte value : encoded) segment.add(new Token(bytes[Byte.toUnsignedInt(value)], next));
                } else if (!segment.isEmpty() && segment.get(segment.size() - 1).id == 3) {
                    segment.set(segment.size() - 1, new Token(3, next));
                } else segment.add(new Token(3, next));
            }
            index = next;
        }
        merge(segment, tokens);
    }

    private static boolean isSpace(int cp) { return cp == ' ' || cp == SPACE; }

    private static boolean addedWhitespace(char value) {
        return value == 0x85 || Character.isSpaceChar(value) ||
                (Character.isWhitespace(value) && (value < 0x1C || value > 0x1F));
    }

    private void merge(List<Token> segment, List<Token> output) {
        for (;;) {
            int position = -1;
            int best = -1;
            for (int i = 0; i < segment.size() - 1; i++) {
                int candidate = Arrays.binarySearch(keys, key(segment.get(i).id, segment.get(i + 1).id));
                if (candidate >= 0 && (best < 0 || ranks[candidate] < ranks[best])) {
                    position = i;
                    best = candidate;
                }
            }
            if (best < 0) break;
            Token right = segment.remove(position + 1);
            segment.set(position, new Token(results[best], right.end));
        }
        output.addAll(segment);
    }

    String format(String input, boolean done, List<Token> tokens, int[] classes) {
        return formatRange(input, done, tokens, classes, 0, input.length());
    }

    private String formatRange(String input, boolean done, List<Token> tokens, int[] classes, int begin, int end) {
        require(tokens.size() == classes.length, "Label length");
        // Case conversion can expand a code point and move every subsequent offset.
        if (input.length() != input.toLowerCase(Locale.ROOT).length()) return input.substring(begin, end);
        Map<Integer, String> byEnd = new HashMap<>();
        for (int i = 0; i < classes.length; i++) {
            if (tokens.get(i).end != 0) byEnd.put(tokens.get(i).end, labels[classes[i]]);
        }
        Matcher matcher = WORDS.matcher(input).region(begin, input.length());
        StringBuilder text = new StringBuilder(end - begin);
        int position = begin;
        while (matcher.find() && matcher.start() < end) {
            text.append(input, position, matcher.start());
            String word = matcher.group();
            position = matcher.end();
            String label = byEnd.get(position);
            if (label != null && word.codePoints().allMatch(Character::isLetter)) {
                if (word.equals(word.toLowerCase(Locale.ROOT))) {
                    if (label.endsWith("|UPPER")) word = word.toUpperCase(Locale.ROOT);
                    else if (label.endsWith("|Cap")) {
                        int first = word.offsetByCodePoints(0, 1);
                        word = word.substring(0, first).toUpperCase(Locale.ROOT) + word.substring(first);
                    }
                }
                text.append(word);
                char mark = label.charAt(0);
                Matcher next = WORDS.matcher(input).region(position, input.length());
                boolean hasNext = next.find();
                boolean marked = hasNext && ".,?!;:—–-…".indexOf(input.charAt(next.start())) >= 0;
                if (mark != '0' && !marked && (done || hasNext)) {
                    if (mark == '-') text.append(' ');
                    text.append(mark);
                }
            } else text.append(word);
        }
        return text.append(input, position, end).toString();
    }

    static native long open(String model, int threads);
    static native int[] classify(long session, int[] tokens);
    static native void close(long session);

    public static DictationFormatter load(Path directory) throws IOException {
        System.loadLibrary("selia_vox_lid");
        DictationFormatter formatter;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                Files.newInputStream(directory.resolve("tokenizer.pack"))))) {
            formatter = new DictationFormatter(input);
        }
        formatter.session = open(directory.resolve("model_quantized.onnx").toString(), 2);
        require(formatter.session != 0, "Could not open formatter");
        return formatter;
    }

    public synchronized String apply(String input, boolean finished, Runnable checkpoint) {
        if (session == 0 || input.isEmpty()) return input;
        StringBuilder result = new StringBuilder(input.length());
        int shared = 0;
        int shorter = Math.min(input.length(), previousInput.length());
        while (shared < shorter && input.charAt(shared) == previousInput.charAt(shared)) shared++;
        previousInput = input;

        int cursor = 0;
        int reusable = 0;
        for (FormattedPrefix prefix : prefixes) {
            if (prefix.contextEnd > shared) break;
            result.append(prefix.text);
            cursor = prefix.end;
            reusable++;
        }
        prefixes.subList(reusable, prefixes.size()).clear();
        while (cursor < input.length()) {
            checkpoint.run();
            int begin = Math.max(0, cursor - CONTEXT_CHARS);
            while (!boundary(input, begin)) begin++;
            int end = boundaryBefore(input, cursor, Math.min(input.length(), begin + WINDOW_CHARS));
            List<Token> tokens = null;
            String window = "";
            while (end > cursor) {
                window = input.substring(begin, end);
                tokens = tokens(window.toLowerCase(Locale.ROOT));
                if (tokens.size() <= WINDOW_TOKENS) break;
                if (begin < cursor) begin = cursor;
                else end = boundaryBefore(input, cursor, cursor + (end - cursor) / 2);
            }
            if (end == cursor) {
                // A single oversized word stays intact. Only format complete words around it.
                end = cursor + 1;
                while (!boundary(input, end)) end++;
                result.append(input, cursor, end);
                if (end < input.length()) {
                    prefixes.add(new FormattedPrefix(end, end + 1, input.substring(cursor, end)));
                }
                cursor = end;
                continue;
            }
            boolean last = end == input.length();
            int next = last ? end : boundaryBefore(input, cursor, Math.max(cursor, end - CONTEXT_CHARS));
            // A word that fills a window has no right context for a punctuation decision.
            if (next == cursor) next = end;
            int[] ids = tokens.stream().mapToInt(token -> token.id).toArray();
            int[] classes;
            if (last && Arrays.equals(lastIds, ids)) {
                classes = lastClasses;
            } else {
                classes = classify(session, ids);
                if (last) {
                    lastIds = ids;
                    lastClasses = classes;
                }
            }
            String formatted = formatRange(window, finished && last, tokens, classes,
                    cursor - begin, next - begin);
            result.append(formatted);
            // Reuse only windows with confirmed following text, including the character at the boundary.
            if (!last) prefixes.add(new FormattedPrefix(next, end + 1, formatted));
            cursor = next;
        }
        return result.toString();
    }

    private static int boundaryBefore(String text, int start, int end) {
        while (end > start && !boundary(text, end)) end--;
        return end;
    }

    private static boolean boundary(String text, int index) {
        return index == 0 || index == text.length() ||
                separator(text.charAt(index - 1)) || separator(text.charAt(index));
    }

    private static boolean separator(char value) {
        return value >= 0x09 && value <= 0x0D || value >= 0x1C && value <= 0x20 ||
                value == 0x85 || Character.isSpaceChar(value);
    }

    @Override public synchronized void close() {
        previousInput = "";
        prefixes.clear();
        lastIds = null;
        lastClasses = null;
        if (session == 0) return;
        close(session);
        session = 0;
    }
}
