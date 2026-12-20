package dev.dimo.paperwebconsole.analytics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PlanSettingTest {
 @TempDir Path dir;
 @Test void readsOnlyRequestedDirectSettingEvenWithPlanPlaceholders() throws Exception {
    Path f=dir.resolve("test.yml");
    Files.writeString(f,"Other:\n    Type: Wrong\nFormat:\n    Seconds: %seconds%s\nDatabase:\n    MySQL:\n        Type: Wrong\n    Type: 'SQLite' # database selection\nOther2:\n    Type: Wrong");
    assertEquals("SQLite",PlanSetting.scalar(f,"Database","Type"));
    assertNull(PlanSetting.scalar(f,"Server","UUID"));
 }
 @Test void doesNotSilentlyTreatOtherProvidersAsSqlite() throws Exception {
    Path f=dir.resolve("test.yml");Files.writeString(f,"Database:\n  Type: MySQL\nServer:\n  UUID: 95053f76-d600-4f25-a90a-191fbc9bd514");
    assertEquals("MySQL",PlanSetting.scalar(f,"Database","Type"));assertEquals("95053f76-d600-4f25-a90a-191fbc9bd514",PlanSetting.scalar(f,"Server","UUID"));
 }
}
