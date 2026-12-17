# TickGrid

TickGrid is a virtualized JavaFX grid for streaming market data. When several quotes for the same instrument arrive between frames, the grid can apply the latest quote once. This is useful for a price blotter where the current bid and ask matter more than displaying every intermediate tick.

![TickGrid blotter displaying streaming quotes](docs/blotter.png)

## Run the demo

Use JDK 21 and a desktop session. The Gradle wrapper downloads the build tools and dependencies on the first run. The synthetic feed runs without an exchange account or market-data connection.

```sh
git clone https://github.com/jawadoffline/tickgrid.git
cd tickgrid
./gradlew :tickgrid-demo:run
```

On Windows, run `.\gradlew.bat :tickgrid-demo:run` from PowerShell in the cloned directory. A blotter window opens with simulated market updates. To use public Binance data instead, run `./gradlew :tickgrid-demo:binance`.

## Performance

In a five-second synthetic benchmark with 200 instruments at one million messages per second, TickGrid and a batched JavaFX `TableView` both averaged **59.9 fps**. TickGrid combined **41.7 incoming updates per applied update** and used **2.22 CPU cores** on average. The batched table used **2.82 cores**. The measurement used an Intel HD 620 laptop, JDK 21, and about 45 visible rows. The benefit depends on how often updates revisit the same instruments between frames. [Measurements, baselines, and limitations](BENCHMARKS.md#tableview-benchmark)

## Use the library

The core module contains the column store, ingestion queue, sorted view, and canvas renderer. For a complete integration example, see how the synthetic blotter defines its columns, connects the feed, and creates the view. [BlotterDemo.java](tickgrid-demo/src/main/java/io/github/tickgrid/demo/BlotterDemo.java) · [API documentation](https://jawadoffline.github.io/tickgrid/)

To try the current snapshot in a separate project, publish it to your local Maven repository and run the included consumer:

```sh
./gradlew :tickgrid-core:publishToMavenLocal
./gradlew -p consumer-check run
```

The consumer's Gradle file shows the dependency coordinate, JavaFX modules, and repository configuration. [Example build](consumer-check/build.gradle.kts)

## Build and benchmark

| Goal | Command |
|---|---|
| Build and run the tests | `./gradlew build` |
| Build on headless Linux with Xvfb installed | `xvfb-run --auto-servernum ./gradlew build` |
| Compare frame time and CPU against TableView | `./gradlew :tickgrid-bench:bench --no-parallel` |
| Replay recorded trade bursts | `./gradlew :tickgrid-bench:replayBench` |
| Run JMH microbenchmarks | `./gradlew :tickgrid-bench:jmh` |

## Scope and limitations

TickGrid is a read-only market-data display. Its canvas renderer draws visible rows and keeps selection and hover separate from quote updates. Screen readers currently see the canvas as a single node. Cell editing, clipboard copy, and column resizing are also outside the current implementation.

For threading contracts, slot reuse, memory costs, and rendering decisions, see the [engineering notes](docs/engineering.md). For replay methodology and reproduction commands, see the [benchmark guide](BENCHMARKS.md).

[Apache License 2.0](LICENSE)
