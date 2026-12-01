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
            System.loadLibrary("selia_vox_lid");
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
        if (!tokenizerOnly) {
            require(accepted == 17, "Formatting parity");
            try (DictationFormatter formatter = DictationFormatter.load(root)) {
                verifyLongDictation(formatter);
            }
        }
    }

    private static void verifyLongDictation(DictationFormatter formatter) {
        String[] passages = {
            "jana žije v brně ale pracuje v praze. ráno vstává velmi brzy a vlakem jezdí přes celé město. "
                + "zítra má schůzku v kanceláři kde bude s kolegy plánovat cestu. domluvili se že přinesou mapu "
                + "a společně projdou všechny zastávky. po skončení schůzky mi prosím pošli krátkou zprávu",
            "anna lives in bristol but works in london. she wakes up every morning before six and takes "
                + "the train across the city. tomorrow she will meet her colleagues at the office. "
                + "they are taking a map so they can plan all the stops. please call anna after the meeting",
        };
        for (String passage : passages) {
            require(passage.length() > 200, "Fixture must cross the former character limit");
            String opening = passage.substring(0, passage.indexOf(". ") + 1);
            Runnable checkpoint = () -> {};
            String shortPreview = formatter.apply(opening, false, checkpoint);
            require(Character.isUpperCase(shortPreview.charAt(0)), "Short preview capitalization");
            long start = System.nanoTime();
            String preview = formatter.apply(passage, false, checkpoint);
            require(Character.isUpperCase(preview.charAt(0)), "Lost capitalization in longer preview");
            require(words(preview).equals(words(passage)), "Preview changed dictated words");
            require(!preview.matches("(?s).*[.,?:-]$"), "Preview added terminal punctuation");
            String revised = passage.replace("brně", "olomouci").replace("bristol", "york");
            String finalText = formatter.apply(revised, true, checkpoint);
            require(words(finalText).equals(words(revised)), "Final reused revised words");
            require(finalText.endsWith(".") && Character.isUpperCase(finalText.charAt(0)), "Long final formatting");
            require(finalText.equals(formatter.apply(revised, true, checkpoint)), "Long final is not stable");
            System.out.printf(Locale.ROOT, "long_format chars=%d steps_ms=%.3f%n", passage.length(), ms(System.nanoTime() - start));
        }

        String longSource = String.join(". ", java.util.Collections.nCopies(6, passages[1]));
        String extension = longSource + ". send me the address when you can";
        int[] windows = {0};
        Runnable count = () -> windows[0]++;
        long start = System.nanoTime();
        String draft = formatter.apply(longSource, false, count);
        double initialMs = ms(System.nanoTime() - start);
        int initialWindows = windows[0];
        windows[0] = 0;
        start = System.nanoTime();
        String extended = formatter.apply(extension, false, count);
        double updateMs = ms(System.nanoTime() - start);
        require(words(extended).equals(words(extension)), "Extended preview changed dictated words");
        require(extended.startsWith(draft.substring(0, 1000)), "Unchanged opening lost formatting");
        require(windows[0] <= 3 && windows[0] < initialWindows, "Extension reformatted the entire recording");
        System.out.printf(Locale.ROOT,
                "long_update chars=%d initial_windows=%d update_windows=%d initial_ms=%.3f update_ms=%.3f%n",
                extension.length(), initialWindows, windows[0], initialMs, updateMs);

        String unsplittable = String.join("", java.util.Collections.nCopies(100, "ž😊"));
        String dense = String.join(" ", java.util.Collections.nCopies(95, "x"));
        for (String source : new String[]{unsplittable, dense}) {
            String surrounded = "anna lives in bristol.\n\u00a0" + source + "   please call anna";
            String finalText = formatter.apply(surrounded, true, () -> {});
            require(words(finalText).equals(words(surrounded)), "Bounded tokenization changed source words");
            require(finalText.startsWith("Anna") && finalText.endsWith("."),
                    "Unusual input prevented formatting adjacent words");
            if (source == unsplittable) require(finalText.contains(source), "Oversized word was changed");
        }
    }

    private static String words(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[.,?:-]", "").replaceAll(" +", " ");
    }
}
