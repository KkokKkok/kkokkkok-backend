package com.kkokkkok.backend.client;

import com.kkokkkok.backend.domain.EditSubmission;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the real OpenAI edit pipeline ({@link OpenAiEditClient}: crop, edit, defect retry, focus re-edits, blend) on
 * run folders ({@code original.<ext>}, {@code cues.json}) and writes {@code <stem>.<ext>} into each ({@code EDIT_RESULT_STEM},
 * default {@code result-new}), and the provider's raw response to the first request (and to a defect retry) as
 * {@code <stem>-raw-<n>.png}, so blending can be compared offline on the same output. This calls the paid API: only
 * run when asked. The key comes from {@code OPENAI_API_KEY} and is never printed or logged.
 *
 * <p>Folders run {@code EDIT_PARALLEL} at a time (default 1). Provider calls are counted as they are made; a folder is
 * started only when the calls so far plus the most every running folder and the new one could make
 * ({@value #MAX_CALLS_PER_EDIT} each) stay within {@code EDIT_CALL_BUDGET} (default 20). Folders that already have a
 * result are skipped. Run: {@code ./gradlew editOnlineRun --args="<run folder>..."}.
 */
public final class EditOnlineRun {
    /** First edit, one retry after a defect, and up to {@link EditImagePreparer#MAX_FOCUS_REQUESTS} focus edits. */
    static final int MAX_CALLS_PER_EDIT = 2 + EditImagePreparer.MAX_FOCUS_REQUESTS;
    private static final AtomicInteger CALLS = new AtomicInteger();
    /** The folder an edit runs for, on the thread making its first request (focus requests run on other threads). */
    private static final ThreadLocal<Path> FOLDER = new ThreadLocal<>();
    private static final String STEM = System.getenv().getOrDefault("EDIT_RESULT_STEM", "result-new");

    public static void main(String[] args) throws Exception {
        String key = System.getenv("OPENAI_API_KEY");
        if (key == null || key.isBlank()) throw new IllegalStateException("OPENAI_API_KEY is not set");
        int parallel = Integer.parseInt(System.getenv().getOrDefault("EDIT_PARALLEL", "1"));
        int budget = Integer.parseInt(System.getenv().getOrDefault("EDIT_CALL_BUDGET", "20"));

        var pending = new ArrayList<Path>();
        for (String arg : args) {
            Path folder = Path.of(arg);
            if (Files.exists(folder.resolve(STEM + ".png")) || Files.exists(folder.resolve(STEM + ".jpg"))) continue;
            if (!Files.exists(folder.resolve("cues.json"))) continue;
            pending.add(folder);
        }
        String model = System.getenv().getOrDefault("OPENAI_IMAGE_MODEL", "gpt-image-2.5-sunburst");
        var client = new OpenAiEditClient(key, model, "high", 300, "crop", new EditImagePreparer(), new EditPromptBuilder()) {
            @Override byte[] requestEdit(byte[] imagePng, byte[] maskPng, String prompt) {
                CALLS.incrementAndGet();
                byte[] response = super.requestEdit(imagePng, maskPng, prompt);
                Path folder = FOLDER.get();
                if (folder != null) {
                    try {
                        int n = 0;
                        while (Files.exists(folder.resolve(STEM + "-raw-" + n + ".png"))) n++;
                        Files.write(folder.resolve(STEM + "-raw-" + n + ".png"), response);
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                }
                return response;
            }
        };
        var running = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(Math.max(1, parallel));
        long started = System.nanoTime();
        int skipped = 0;
        for (Path folder : pending) {
            synchronized (EditOnlineRun.class) {
                // Wait while full, or while starting one more could pass the budget if every running edit used
                // its most; skip only when even alone it could pass the budget.
                while (running.get() >= parallel || (running.get() > 0
                        && CALLS.get() + (running.get() + 1) * MAX_CALLS_PER_EDIT > budget))
                    EditOnlineRun.class.wait();
                if (CALLS.get() + MAX_CALLS_PER_EDIT > budget) { skipped++; continue; }
                running.incrementAndGet();
            }
            pool.submit(() -> {
                try {
                    run(client, folder);
                } catch (Exception failure) {
                    String detail = failure instanceof com.kkokkkok.backend.apiPayload.exception.ApiFailure api
                            ? api.status + " " + api.code : failure.getClass().getSimpleName();
                    System.out.println(folder.getFileName() + ": failed " + detail);
                } finally {
                    synchronized (EditOnlineRun.class) {
                        running.decrementAndGet();
                        EditOnlineRun.class.notifyAll();
                    }
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.HOURS);
        System.out.printf("done: %d folders, %d not started (budget), provider calls %d, %ds%n",
                pending.size() - skipped, skipped, CALLS.get(), (System.nanoTime() - started) / 1_000_000_000L);
    }

    @SuppressWarnings("unchecked")
    private static void run(OpenAiEditClient client, Path folder) throws Exception {
        Path originalFile;
        try (var files = Files.list(folder)) {
            originalFile = files.filter(p -> p.getFileName().toString().startsWith("original.")).findFirst().orElseThrow();
        }
        byte[] original = Files.readAllBytes(originalFile);
        String type = original[0] == (byte) 0x89 ? "image/png" : "image/jpeg";
        List<Map<String, Object>> cues = JsonMapper.builder().build().readValue(folder.resolve("cues.json").toFile(), List.class);
        int before = CALLS.get();
        long started = System.nanoTime();
        EditResult result;
        FOLDER.set(folder);
        try {
            result = client.edit(new EditSubmission(UUID.randomUUID(), original, type, cues, "", 50));
        } finally {
            FOLDER.remove();
        }
        String ext = "image/png".equals(result.contentType()) ? "png" : "jpg";
        Files.write(folder.resolve(STEM + "." + ext), result.image());
        System.out.printf("%s: %s %d KiB in %ds (calls so far %d, +%d since start, shared when parallel)%n",
                folder.getFileName(), result.contentType(), result.image().length / 1024,
                (System.nanoTime() - started) / 1_000_000_000L, CALLS.get(), CALLS.get() - before);
    }

    private EditOnlineRun() {}
}
