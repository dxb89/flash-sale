package lab.flashsale.orderservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** CLAUDE.md, Conventions: every setting is documented in the README. */
class ConfigDocumentedTest {

  private static final Pattern ENV_VAR = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*):");

  @Test
  void everyEnvironmentVariableInApplicationYmlIsInTheReadme() throws Exception {
    String yml = Files.readString(Path.of("src/main/resources/application.yml"));
    String readme = Files.readString(Path.of("../README.md"));

    Matcher matcher = ENV_VAR.matcher(yml);
    int found = 0;
    while (matcher.find()) {
      found++;
      assertThat(readme).as("README documents " + matcher.group(1)).contains("`" + matcher.group(1) + "`");
    }
    assertThat(found).isPositive();
  }
}
