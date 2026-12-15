package dev.dimo.paperwebconsole.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

final class ServiceMemory {
    private final Path directory;

    private ServiceMemory(Path directory) {
        this.directory = directory;
    }

    static ServiceMemory currentProcess() {
        try {
            return discover(Path.of("/sys/fs/cgroup"), Files.readAllLines(Path.of("/proc/self/cgroup")));
        } catch (IOException | SecurityException exception) {
            return new ServiceMemory(null);
        }
    }

    static ServiceMemory discover(Path root, List<String> membership) {
        Path base = root.toAbsolutePath().normalize();
        for (String line : membership) {
            if (line.startsWith("0::/")) {
                Path target = base.resolve(line.substring(4)).normalize();
                return new ServiceMemory(target.startsWith(base) ? target : null);
            }
        }
        return new ServiceMemory(null);
    }

    Usage read() {
        if (directory == null) {
            return null;
        }
        try {
            long used = Long.parseLong(Files.readString(directory.resolve("memory.current")).trim());
            String rawLimit = Files.readString(directory.resolve("memory.max")).trim();
            if (used < 0) {
                return null;
            }
            if ("max".equals(rawLimit)) {
                return new Usage(used, null);
            }
            long limit = Long.parseLong(rawLimit);
            return limit > 0 ? new Usage(used, limit) : null;
        } catch (IOException | IllegalArgumentException | SecurityException exception) {
            return null;
        }
    }

    record Usage(long usedBytes, Long limitBytes) {}
}
