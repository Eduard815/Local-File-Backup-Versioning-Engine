package dev.localvault.bench;

import com.sun.jna.*;
import com.sun.jna.platform.win32.*;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.*;

/** Samples this benchmark JVM only. Unavailable RSS is reported as -1. */
final class MemorySampler implements AutoCloseable {
  private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
  private final Memory counters = new Memory(8L + 8L * Native.SIZE_T_SIZE);
  private volatile long heap;
  private volatile long rss = -1;

  private interface ProcessMemory extends StdCallLibrary {
    ProcessMemory API = Native.load("psapi", ProcessMemory.class);

    boolean GetProcessMemoryInfo(WinNT.HANDLE handle, Pointer counters, int size);
  }

  MemorySampler() {
    sample();
    sampler.scheduleAtFixedRate(this::sample, 25, 25, TimeUnit.MILLISECONDS);
  }

  private long residentBytes() {
    if (Platform.isWindows()) {
      counters.setInt(0, (int) counters.size());
      if (!ProcessMemory.API.GetProcessMemoryInfo(
          Kernel32.INSTANCE.GetCurrentProcess(), counters, (int) counters.size())) return -1;
      // PROCESS_MEMORY_COUNTERS starts with two DWORDs, PeakWorkingSetSize and WorkingSetSize.
      return Native.SIZE_T_SIZE == 8
          ? counters.getLong(16)
          : Integer.toUnsignedLong(counters.getInt(12));
    }
    if (Platform.isLinux())
      try {
        for (String line : Files.readAllLines(Path.of("/proc/self/status")))
          if (line.startsWith("VmRSS:")) return Long.parseLong(line.split("\\s+")[1]) * 1024;
      } catch (IOException ignored) {
        return -1;
      }
    return -1;
  }

  private void sample() {
    heap = Math.max(heap, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
    rss = Math.max(rss, residentBytes());
  }

  long heap() {
    return heap;
  }

  long rss() {
    return rss;
  }

  @Override
  public void close() {
    sampler.close();
    sample();
    counters.close();
  }
}
