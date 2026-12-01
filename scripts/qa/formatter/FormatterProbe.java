package cz.localvoice.app;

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
import java.util.List;
import java.util.Locale;

import static cz.localvoice.app.DictationFormatter.require;

public final class FormatterProbe {
    private static final int CASES = 342;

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
        DictationFormatter probe;
        memory("before");
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(root.resolve("tokenizer.pack"))))) {
            probe = new DictationFormatter(input);
        }
        System.out.printf(Locale.ROOT, "tokenizer_load_ms=%.3f%n", ms(System.nanoTime() - start));
        memory("tokenizer");
        long session = 0;
        if (!tokenizerOnly) {
            System.load(root.resolve("libformatprobe.so").toString());
            start = System.nanoTime();
            session = DictationFormatter.open(root.resolve("model_quantized.onnx").toString(), Integer.parseInt(args[1]));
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
                List<DictationFormatter.Token> tokens = probe.tokens(lower);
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
                    tokens = probe.tokens(lower);
                    ids = tokens.stream().mapToInt(x -> x.id).toArray();
                    long encoded = System.nanoTime();
                    String rendered = probe.format(text, parts[3].equals("1"), tokens, DictationFormatter.classify(session, ids));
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
            if (session != 0) DictationFormatter.close(session);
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
