package lab.flashsale.common.redis;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.redis.core.script.RedisScript;

class LuaScriptsTest {

  /**
   * A script read per call is read under a lock; thousands of virtual threads calling it at once deadlocked the
   * 5,000-reserve test (M3). A loaded script must never touch its file again.
   */
  @Test
  void aLoadedScriptIsReadOnceAndNeverFromItsFileAgain(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("script.lua");
    Files.writeString(file, "return 1");
    RedisScript<Long> script = LuaScripts.load(new FileSystemResource(file), Long.class);
    String sha = script.getSha1();

    Files.writeString(file, "return 2");
    Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(60)));

    assertThat(script.getScriptAsString()).isEqualTo("return 1");
    assertThat(script.getSha1()).isEqualTo(sha);
    assertThat(script.getResultType()).isEqualTo(Long.class);
  }
}
