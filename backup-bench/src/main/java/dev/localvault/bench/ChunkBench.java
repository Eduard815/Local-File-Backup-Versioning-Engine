package dev.localvault.bench;

import dev.localvault.core.Chunker;
import java.io.*;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 1, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class ChunkBench {
  @Param({"FIXED", "CDC"})
  public String profile;

  private final byte[] input = new byte[1 << 20];

  @Setup
  public void fill() {
    new Random(27).nextBytes(input);
  }

  @Benchmark
  public void chunk(Blackhole bh) throws IOException {
    Chunker.valueOf(profile).chunk(new ByteArrayInputStream(input), bh::consume);
  }
}
