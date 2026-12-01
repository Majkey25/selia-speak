package cz.localvoice.formatqa;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class FormatterProbe {
    private static final char SPACE = '▁';
    private static final Pattern WORDS = Pattern.compile("[^\\u0009-\\u000D\\u001C-\\u0020\\u0085\\p{Z}]+");
    private static final int MAX_TOKENS = 512;
    private static final int CASES = 342;

    private final Map<Integer, Integer> chars = new HashMap<>(32768);
    private final int[] bytes = new int[256];
    private final long[] keys;
    private final int[] ranks;
    private final int[] results;
    private final Map<String, Integer> added = new HashMap<>();
    private final Map<String, Boolean> strip = new HashMap<>();
    private final Pattern addedPattern;
    private final String[] labels;

    private static final class Token {
        final int id;
        final int end;
        Token(int id, int end) { this.id = id; this.end = end; }
    }

    private FormatterProbe(DataInputStream input) throws IOException {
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

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }

    private static long key(int left, int right) {
        return ((long) left << 32) | Integer.toUnsignedLong(right);
    }

    private List<Token> tokens(String text) {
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

    private String format(String input, boolean done, List<Token> tokens, int[] classes) {
        require(tokens.size() == classes.length, "Label length");
        // Case conversion can expand a code point and move every subsequent offset.
        if (input.length() != input.toLowerCase(Locale.ROOT).length()) return input;
        Map<Integer, String> byEnd = new HashMap<>();
        for (int i = 0; i < classes.length; i++) {
            if (tokens.get(i).end != 0) byEnd.put(tokens.get(i).end, labels[classes[i]]);
        }
        Matcher matcher = WORDS.matcher(input);
        StringBuilder text = new StringBuilder(input.length());
        int position = 0;
        while (matcher.find()) {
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
        return text.append(input, position, input.length()).toString();
    }

    private static native long open(String model, int threads);
    private static native int[] classify(long session, int[] tokens);
    private static native void close(long session);

    public static final class EditorFormatter implements AutoCloseable {
        private final FormatterProbe tokenizer;
        private long session;

        public EditorFormatter(Path directory) throws IOException {
            System.loadLibrary("selia_vox_lid");
            try (DataInputStream table = new DataInputStream(new BufferedInputStream(
                    Files.newInputStream(directory.resolve("tokenizer.pack"))))) {
                tokenizer = new FormatterProbe(table);
            }
            session = open(directory.resolve("model_quantized.onnx").toString(), 2);
            require(session != 0, "Could not open formatter");
        }

        public synchronized String apply(String input, boolean finished) {
            if (session == 0 || input.length() > 200) return input;
            List<Token> tokens = tokenizer.tokens(input.toLowerCase(Locale.ROOT));
            if (tokens.size() > 64) return input;
            int[] ids = tokens.stream().mapToInt(x -> x.id).toArray();
            return tokenizer.format(input, finished, tokens, classify(session, ids));
        }

        @Override public synchronized void close() {
            if (session == 0) return;
            FormatterProbe.close(session);
            session = 0;
        }
    }

    private static String decode(String encoded) {
        return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
    }

    private static int[] values(String line) {
        return Arrays.stream(line.split(",")).mapToInt(Integer::parseInt).toArray();
    }

    private static double ms(long nanos) { return nanos / 1_000_000.0; }

    private static void memory(String stage) throws IOException {
        Path rollup = Paths.get("/proc/self/smaps_rollup");
        if (!Files.isReadable(rollup)) return;
        try (BufferedReader reader = Files.newBufferedReader(rollup, StandardCharsets.UTF_8)) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith("Pss:")) System.out.println("memory " + stage + " " + line.trim());
            }
        }
    }

    public static void main(String[] args) throws IOException {
        Path root = Paths.get(args[0]);
        boolean tokenizerOnly = args.length == 1;
        long start = System.nanoTime();
        FormatterProbe probe;
        memory("before");
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(root.resolve("tokenizer.pack"))))) {
            probe = new FormatterProbe(input);
        }
        System.out.printf(Locale.ROOT, "tokenizer_load_ms=%.3f%n", ms(System.nanoTime() - start));
        memory("tokenizer");
        long session = 0;
        if (!tokenizerOnly) {
            System.load(root.resolve("libformatprobe.so").toString());
            start = System.nanoTime();
            session = open(root.resolve("model_quantized.onnx").toString(), Integer.parseInt(args[1]));
            require(session != 0, "Could not open model");
            System.out.printf(Locale.ROOT, "model_load_ms=%.3f%n", ms(System.nanoTime() - start));
            memory("model");
        }
        int parity = 0;
        int accepted = 0;
        List<Double> durations = new ArrayList<>();
        List<Double> tokenDurations = new ArrayList<>();
        try (BufferedReader cases = Files.newBufferedReader(root.resolve("cases.txt"), StandardCharsets.US_ASCII)) {
            for (String line; (line = cases.readLine()) != null; ) {
                String[] parts = line.split("\t", -1);
                String text = decode(parts[1]);
                String lower = text.toLowerCase(Locale.ROOT);
                List<Token> tokens = probe.tokens(lower);
                int[] ids = tokens.stream().mapToInt(x -> x.id).toArray();
                int[] ends = tokens.stream().mapToInt(x -> x.end).toArray();
                int[] expectedIds = values(parts[4]);
                int[] expectedEnds = values(parts[5]);
                if (!Arrays.equals(ids, expectedIds) || !Arrays.equals(ends, expectedEnds)) {
                    System.out.printf("mismatch case=%s input=%s ids=%s expected_ids=%s ends=%s expected_ends=%s%n", parts[0],
                        parts[1], Arrays.toString(ids), Arrays.toString(expectedIds), Arrays.toString(ends), Arrays.toString(expectedEnds));
                    continue;
                }
                parity++;
                int caseNumber = Integer.parseInt(parts[0]);
                require(caseNumber == parity - 1, "Missing or repeated fixture ID");
                if (tokenizerOnly) continue;
                if (caseNumber == 38) {
                    require(lower.length() != text.length() && probe.format(text, true, tokens, new int[ids.length]).equals(text),
                        "Length-changing lowercase must preserve the input");
                }
                if (caseNumber >= 18) continue;
                String result = null;
                for (int trial = 0; trial < 3; trial++) {
                    start = System.nanoTime();
                    tokens = probe.tokens(text.toLowerCase(Locale.ROOT));
                    ids = tokens.stream().mapToInt(x -> x.id).toArray();
                    long encoded = System.nanoTime();
                    String rendered = probe.format(text, parts[3].equals("1"), tokens, classify(session, ids));
                    tokenDurations.add(ms(encoded - start));
                    durations.add(ms(System.nanoTime() - start));
                    require(result == null || result.equals(rendered), "Nondeterministic output");
                    result = rendered;
                }
                String reference = decode(parts[2]);
                if (caseNumber == 0) {
                    require("Přijdeš dnes večer.".equals(result), "Previously measured punctuation outcome changed");
                    System.out.printf("format_miss case=%s output=%s%n", parts[0], result);
                } else {
                    require(reference.equals(result), "Unexpected formatting in supplied case " + caseNumber);
                    accepted++;
                }
            }
            memory("after");
        } finally {
            if (session != 0) close(session);
        }
        System.out.printf("token_and_offset_parity=%d/%d formatted_exact=%d%n", parity, CASES, accepted);
        if (!durations.isEmpty()) {
            durations.remove(0);
            tokenDurations.remove(0);
            durations.sort(Double::compareTo);
            tokenDurations.sort(Double::compareTo);
            System.out.printf(Locale.ROOT, "warm_trials=%d token_p50_ms=%.3f text_p50_ms=%.3f text_p95_ms=%.3f%n",
                durations.size(), tokenDurations.get(durations.size() / 2), durations.get(durations.size() / 2),
                durations.get((int) Math.ceil(durations.size() * .95) - 1));
        }
        require(parity == CASES, "Tokenizer parity");
        if (!tokenizerOnly) require(accepted == 17, "Formatting parity");
    }
}
