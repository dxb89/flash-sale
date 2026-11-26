package lab.flashsale.common.redis;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.Resource;
import org.springframework.data.redis.core.script.RedisScript;

/** How every service loads its Lua scripts: read once at startup, never per call. */
public final class LuaScripts {

  private LuaScripts() {}

  /**
   * The script's text, read now. {@code RedisScript.of(Resource, ...)} would re-read the file under a lock on every
   * call, and under load on virtual threads that lock starved every carrier thread (the M3 reserve test hung).
   */
  public static <T> RedisScript<T> load(Resource script, Class<T> resultType) {
    try {
      return RedisScript.of(script.getContentAsString(StandardCharsets.UTF_8), resultType);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read Lua script " + script, e);
    }
  }
}
