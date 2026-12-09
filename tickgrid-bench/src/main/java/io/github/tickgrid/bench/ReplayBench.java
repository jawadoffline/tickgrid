package io.github.tickgrid.bench;

import io.github.tickgrid.bench.ReplayDecoder.Trade;
import io.github.tickgrid.ingress.ConflatingIngress;
import io.github.tickgrid.ingress.RowExtractor;
import io.github.tickgrid.render.GridColumn;
import io.github.tickgrid.render.GridTheme;
import io.github.tickgrid.render.TickGridView;
import io.github.tickgrid.store.ColumnSpec;
import io.github.tickgrid.store.ColumnStore;
import io.github.tickgrid.store.Schema;
import io.github.tickgrid.view.SortSpec;
import io.github.tickgrid.view.ViewModel;
import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.HdrHistogram.Histogram;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** A TickReplay producer process feeding the real TickGrid control on a JavaFX desktop. */
public final class ReplayBench {
    private static final String VERSION = "1.1.4";
    private static final String RELEASE = "https://github.com/jawadoffline/tickreplay/releases/download/v"
            + VERSION + "/tickreplay.jar";
    private static final String SHA256 = "bdf5b7794314630ce805d43cbcce5c63f61b8d60a0d471ea5df4a6700dcf93f0";
    private static final Map<String, String> BASELINES = Map.of(
            "021fc2fcdd2227e0f88fba3b355167201da22285233ce4616ac9132da58f1ead", "1.1.3",
            "1bf39df2ceece4ec455ad983997ff5ec686e0c600cc7b1b434ae54446562b391", "1.1.2",
            "6a104477454b6c9d11f4e7df2a6b1397f095300342997dd8e9f4a59f25d066ba", "1.1.1",
            "c69aba604edf3aaa0f2f878c0d3acd91453e340281df7cd0acbf50355ea2a1ef", "1.1.0");
    private static final int FIRST_BURST_MS = 2400;
    private static final int BURSTS = 4;
    private static final int BURST_INTERVAL_MS = 900;

    public static void main(String[] args) throws Exception {
        Benchmark.prepare();
        if (Benchmark.config.target.equals("decode")) {
            Benchmark decoder = new Benchmark();
            decoder.feed(null);
            if (Benchmark.failure != null || !decoder.completeFeed()) {
                throw new IOException("decoder did not complete the replay", Benchmark.failure);
            }
            String result = String.format(Locale.ROOT, """
                    {"target":"decode","decoder":"%s","tickreplay":"%s","received":%d,"receiver_lag_max_ms":%.3f}
                    """, Benchmark.config.decoder, Benchmark.config.jar.version, decoder.received,
                    decoder.burstLagNanos / 1e6);
            Files.writeString(Benchmark.config.output.resolve("summary.json"), result);
            System.out.print(result);
            return;
        }
        Application.launch(Benchmark.class);
        if (!Benchmark.completed) {
            throw new IllegalStateException("replay benchmark failed", Benchmark.failure);
        }
    }

    public static final class Benchmark extends Application {
        private static Config config;
        private static volatile boolean completed;
        private static volatile Exception failure;
        private volatile Process producer;
        private volatile long measureFrom;
        private volatile long endedAt;
        private volatile boolean measuring;
        private volatile boolean sorting = true;
        private long received;
        private int burstTails;
        private long burstLagNanos;
        private Thread sorter;

        static void prepare() throws Exception {
            int symbols = Integer.parseInt(System.getProperty("replay.rows", "120000"));
            if (symbols < 2 || symbols > 500_000) {
                throw new IllegalArgumentException("replayRows must be between 2 and 500000");
            }
            String order = System.getProperty("replay.sort", "symbol");
            SortSpec sort = switch (order) {
                case "none" -> SortSpec.none();
                case "symbol" -> SortSpec.ascending(0);
                case "price" -> SortSpec.ascending(1);
                default -> throw new IllegalArgumentException("replaySort must be none, symbol, or price");
            };
            String flush = System.getProperty("replay.flush", "buffered");
            if (!flush.equals("buffered") && !flush.equals("each")) {
                throw new IllegalArgumentException("replayFlush must be buffered or each");
            }
            String target = System.getProperty("replay.target", "grid");
            if (!target.equals("grid") && !target.equals("decode")) {
                throw new IllegalArgumentException("replayTarget must be grid or decode");
            }
            String decoder = System.getProperty("replay.decoder", "bytes");
            if (!decoder.equals("bytes") && !decoder.equals("lines")) {
                throw new IllegalArgumentException("replayDecoder must be bytes or lines");
            }
            String ingress = System.getProperty("replay.ingress", "fixed");
            if (!ingress.equals("fixed") && !ingress.equals("keyed")) {
                throw new IllegalArgumentException("replayIngress must be fixed or keyed");
            }
            Path output = Path.of(System.getProperty("replay.output")).toAbsolutePath();
            Files.createDirectories(output);
            Path csv = output.resolve("trades.csv");
            String[] names = new String[symbols];
            try (var writer = Files.newBufferedWriter(csv, StandardCharsets.US_ASCII)) {
                writer.write(ReplayDecoder.HEADER + "\n");
                for (int i = 0; i < symbols; i++) {
                    names[i] = "S" + Integer.toString(1_000_000 + i).substring(1);
                    writer.write(i * 1600L / symbols + "," + names[i] + "," + price(i, 0) + ",3\n");
                }
                for (int burst = 0; burst < BURSTS; burst++) {
                    int timestamp = FIRST_BURST_MS + burst * BURST_INTERVAL_MS;
                    for (int i = 0; i < symbols; i++) {
                        writer.write(timestamp + "," + names[i] + "," + price(i, burst + 1) + ",3\n");
                    }
                }
            }
            config = new Config(sort, order, flush, target, decoder, ingress, output, ensureReplayJar(output), csv, names);
        }

        @Override
        public void start(Stage stage) {
            int symbols = config.names.length;
            var schema = Schema.builder().add(ColumnSpec.dict("symbol"))
                    .add(ColumnSpec.scaled("last", 2).flashOnChange())
                    .add(ColumnSpec.longs("quantity")).build();
            var store = new ColumnStore(symbols, schema, symbols * 2);
            var ingress = makeIngress(store, symbols);
            var view = new ViewModel(store);
            view.sortBy(config.sort);
            var grid = new TickGridView(store, view, ingress, GridTheme.dark(), List.of(
                    GridColumn.text(0, "SYMBOL").width(160).leftAligned(),
                    GridColumn.fixed(1, "LAST", 2).width(140),
                    GridColumn.grouped(2, "QUANTITY").width(160)));
            var viewTimes = new Histogram(3);
            var frameTimes = new Histogram(3);
            List<String> frames = new ArrayList<>();
            sorter = Thread.ofPlatform().daemon().name("tickgrid-view-recompute").start(() -> {
                // Match BackgroundRecomputer's 8 ms check interval and the default sort policy.
                while (sorting) {
                    boolean sample = measuring;
                    long start = System.nanoTime();
                    if (view.maybeRecompute(start) && sample) {
                        viewTimes.recordValue(System.nanoTime() - start);
                    }
                    LockSupport.parkNanos(8_000_000);
                }
            });
            stage.setTitle("TickGrid / TickReplay benchmark");
            stage.setScene(new Scene(grid, 560, 420));
            stage.show();
            grid.start();
            Thread.ofPlatform().daemon().name("tickreplay-adapter").start(() -> feed(ingress));
            new AnimationTimer() {
                private final long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
                private long previous;
                private long firstExpirations = -1;
                private int peakPending;

                @Override public void handle(long pulse) {
                    long now = System.nanoTime();
                    if (now > deadline) {
                        failure = new IOException("benchmark did not finish within 45 seconds");
                        stop();
                        grid.stop();
                        Platform.exit();
                        return;
                    }
                    if (measuring) {
                        if (previous != 0) {
                            long gap = now - previous;
                            frameTimes.recordValue(gap);
                            int pending = ingress.backlog();
                            peakPending = Math.max(peakPending, pending);
                            frames.add((now - measureFrom) + "," + gap + "," + pending + ","
                                    + ingress.appliedCount() + "," + ingress.budgetExpiredCount());
                        } else {
                            firstExpirations = ingress.budgetExpiredCount();
                        }
                        previous = now;
                    }
                    if (endedAt == 0 || now - endedAt < 400_000_000) return;
                    if (ingress.backlog() > 0 && now - endedAt < 3_000_000_000L) return;
                    stop();
                    grid.stop();
                    try {
                        stopSorter();
                        if (failure != null) return;
                        if (!completeFeed() || received != ingress.submittedCount()
                                || ingress.backlog() != 0 || ingress.rejectedCount() != 0
                                || store.rowCount() != symbols || viewTimes.getTotalCount() == 0
                                || frameTimes.getTotalCount() == 0) {
                            throw new IOException("incomplete recording, drain, or frame metrics");
                        }
                        frames.addFirst("offset_ns,frame_gap_ns,pending,applied,drain_timeouts");
                        Files.write(config.output.resolve("frames.csv"), frames);
                        String result = String.format(Locale.ROOT, """
                                {"sort":"%s","flush":"%s","ingress":"%s","decoder":"%s","tickreplay":"%s",\
                                "received":%d,"applied":%d,\
                                "peak_pending":%d,"drain_timeouts":%d,"receiver_lag_max_ms":%.3f,\
                                "frame_p95_ms":%.3f,"view_samples":%d,"view_p50_ms":%.3f,"view_p95_ms":%.3f}
                                """, config.order, config.flush, config.ingress, config.decoder, config.jar.version,
                                received, ingress.appliedCount(),
                                peakPending, ingress.budgetExpiredCount() - firstExpirations, burstLagNanos / 1e6,
                                frameTimes.getValueAtPercentile(95) / 1e6, viewTimes.getTotalCount(),
                                viewTimes.getValueAtPercentile(50) / 1e6, viewTimes.getValueAtPercentile(95) / 1e6);
                        Files.writeString(config.output.resolve("summary.json"), result);
                        completed = true;
                        System.out.print(result);
                    } catch (IOException | InterruptedException exception) {
                        failure = exception;
                    } finally {
                        Platform.exit();
                    }
                }
            }.start();
        }

        private static ConflatingIngress<Trade, ?> makeIngress(ColumnStore store, int symbols) {
            if (config.ingress.equals("fixed")) {
                int[] ordinals = new int[symbols];
                for (int i = 0; i < symbols; i++) ordinals[i] = store.dictionary().intern(config.names[i]);
                return ConflatingIngress.fixedSlots(symbols, store.columnCount(), new ConflatingIngress.FixedSlotExtractor<>() {
                    @Override public int slot(Trade trade) { return trade.instrument; }

                    @Override public void extract(Trade trade, long[] row, int base) {
                        writeTrade(trade, row, base, ordinals[trade.instrument]);
                    }
                });
            }
            return new ConflatingIngress<>(symbols, store.columnCount(), new RowExtractor<Trade, String>() {
                @Override public String key(Trade trade) { return config.names[trade.instrument]; }

                @Override public void extract(Trade trade, long[] row, int base) {
                    writeTrade(trade, row, base, store.dictionary().intern(config.names[trade.instrument]));
                }
            });
        }

        private static void writeTrade(Trade trade, long[] row, int base, int ordinal) {
            row[base] = ordinal;
            row[base + 1] = trade.price * 100;
            row[base + 2] = trade.quantity;
        }

        private void feed(ConflatingIngress<Trade, ?> ingress) {
            var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            var command = new ArrayList<>(List.of(java));
            String recording = System.getProperty("replay.producerJfr");
            if (recording != null) {
                command.add("-Xlog:jfr+startup=off");
                command.add("-XX:StartFlightRecording=filename=" + recording + ",settings=profile,dumponexit=true");
            }
            command.addAll(List.of("-jar", config.jar.path.toString(), "--report"));
            if (config.flush.equals("each")) command.add("--flush-each");
            String readAhead = System.getProperty("replay.readAheadMiB");
            if (readAhead != null) command.addAll(List.of("--read-ahead-mib", readAhead));
            command.add(config.csv.toString());
            try {
                producer = new ProcessBuilder(command)
                        .redirectError(config.output.resolve("tickreplay.json").toFile()).start();
                var trade = new Trade();
                long origin = 0;
                try (var input = producer.getInputStream()) {
                    ReplayDecoder reader = ReplayDecoder.open(input, config.decoder.equals("bytes"));
                    while (reader.next(trade)) {
                        if (received == 0) origin = System.nanoTime();
                        if (trade.timestamp >= FIRST_BURST_MS) {
                            if (!measuring) {
                                measureFrom = System.nanoTime();
                                measuring = true;
                            }
                            // Arrival time is monotonic within a shared timestamp. The fixture
                            // emits instruments in order, so the final ID is the worst lag.
                            if (trade.instrument == config.names.length - 1) {
                                long now = System.nanoTime();
                                long expected = FIRST_BURST_MS + (long) burstTails * BURST_INTERVAL_MS;
                                long expectedRow = (burstTails + 2L) * config.names.length - 1;
                                if (burstTails >= BURSTS || trade.timestamp != expected || received != expectedRow) {
                                    throw new IOException("unexpected replay burst tail at timestamp " + trade.timestamp);
                                }
                                burstLagNanos = Math.max(burstLagNanos, now - origin - trade.timestamp * 1_000_000);
                                burstTails++;
                            }
                        }
                        if (ingress != null && !ingress.submit(trade)) {
                            throw new IOException("rejected input line " + (received + 2));
                        }
                        received++;
                    }
                }
                if (!producer.waitFor(2, TimeUnit.SECONDS) || producer.exitValue() != 0) {
                    throw new IOException("TickReplay failed, see " + config.output.resolve("tickreplay.json"));
                }
            } catch (Exception exception) {
                failure = exception;
            } finally {
                if (producer != null && producer.isAlive()) producer.destroyForcibly();
                endedAt = System.nanoTime();
            }
        }

        private boolean completeFeed() {
            return received == (long) config.names.length * (1 + BURSTS) && burstTails == BURSTS;
        }

        private void stopSorter() throws InterruptedException {
            sorting = false;
            LockSupport.unpark(sorter);
            sorter.join();
        }

        @Override public void stop() throws InterruptedException {
            if (producer != null) producer.destroyForcibly();
            if (sorter != null) stopSorter();
        }
    }

    private static int price(int symbol, int burst) {
        return 10_000 + Math.floorMod(symbol * 7919 + burst * (symbol % 5 + 1), 100_001);
    }

    private static ReplayJar ensureReplayJar(Path output) throws Exception {
        String local = System.getProperty("replay.jar");
        Path jar = local == null ? output.resolve("tickreplay-v" + VERSION + ".jar") : Path.of(local).toAbsolutePath();
        if (local == null && !Files.exists(jar)) {
            try (var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(10)).build()) {
                var request = HttpRequest.newBuilder(URI.create(RELEASE)).timeout(Duration.ofSeconds(30)).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200) throw new IOException("TickReplay download: " + response.statusCode());
                verifyJar(response.body(), false);
                Files.write(jar, response.body());
            }
        }
        return new ReplayJar(jar, verifyJar(Files.readAllBytes(jar), local != null));
    }

    private static String verifyJar(byte[] content, boolean allowBaseline) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        if (SHA256.equals(hash)) return VERSION;
        String baseline = allowBaseline ? BASELINES.get(hash) : null;
        if (baseline != null) return baseline;
        throw new IOException("TickReplay checksum mismatch for v" + VERSION
                + (allowBaseline ? " or a supported baseline release" : ""));
    }

    private record Config(SortSpec sort, String order, String flush, String target, String decoder,
                          String ingress, Path output,
                          ReplayJar jar, Path csv, String[] names) {}

    private record ReplayJar(Path path, String version) {}

}
