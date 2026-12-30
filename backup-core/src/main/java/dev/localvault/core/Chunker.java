package dev.localvault.core;

import java.io.*;
import java.util.Arrays;

public enum Chunker {
  FIXED,
  CDC;
  public static final int MIN = 64 * 1024, TARGET = 256 * 1024, MAX = 1024 * 1024;
  private static final long[] GEAR = new long[256];

  static {
    long state = 0x4c564531L;
    for (int i = 0; i < GEAR.length; i++) {
      state += 0x9E3779B97F4A7C15L;
      long z = state;
      z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
      z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
      GEAR[i] = z ^ (z >>> 31);
    }
  }

  @FunctionalInterface
  public interface Sink {
    void accept(byte[] bytes) throws IOException;
  }

  public void chunk(InputStream in, Sink sink) throws IOException {
    byte[] buffer = new byte[32768], block = new byte[this == CDC ? MAX : TARGET];
    int used = 0, count;
    long hash = 0;
    while ((count = in.read(buffer)) != -1) {
      for (int i = 0; i < count; i++) {
        byte b = buffer[i];
        block[used++] = b;
        if (this == CDC) hash = (hash << 1) + GEAR[b & 255];
        if (used == block.length || (this == CDC && used >= MIN && (hash & (TARGET - 1)) == 0)) {
          sink.accept(Arrays.copyOf(block, used));
          used = 0;
          hash = 0;
        }
      }
    }
    if (used > 0) sink.accept(Arrays.copyOf(block, used));
  }
}
