package dev.dimo.paperwebconsole.web;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ServiceMemoryTest {
    @TempDir Path root;

    private ServiceMemory fixture(String current, String max) throws IOException {
        Path service = Files.createDirectories(root.resolve("system.slice/minecraft.service"));
        Files.writeString(service.resolve("memory.current"), current);
        Files.writeString(service.resolve("memory.max"), max);
        return ServiceMemory.discover(root, List.of("0::/system.slice/minecraft.service"));
    }

    @Test void readsExactServiceCap() throws IOException {
        assertEquals(new ServiceMemory.Usage(1627389952L, 2147483648L),
            fixture("1627389952\n", "2147483648\n").read());
    }

    @Test void separatesUnlimitedFromUnavailable() throws IOException {
        assertEquals(new ServiceMemory.Usage(100, null), fixture("100", "max").read());
        assertNull(ServiceMemory.discover(root, List.of("5:memory:/service")).read());
    }

    @Test void ignoresMissingAndMalformedMetrics() throws IOException {
        assertNull(fixture("abc", "max").read());
        assertNull(fixture("-1", "max").read());
        assertNull(fixture("1", "0").read());
        assertNull(ServiceMemory.discover(root, List.of("0::/missing")).read());
    }

    @Test void rejectsEscapeFromCgroupMount() {
        assertNull(ServiceMemory.discover(root, List.of("0::/../system.slice")).read());
    }
}
