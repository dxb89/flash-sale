package lab.flashsale.common.token;

import java.util.Optional;

/** What a token lets its holder do: wait in the queue, or reserve and pay. */
public enum TokenType {
  QUEUE("queue"),
  ACCESS("access");

  private final String wireName;

  TokenType(String wireName) {
    this.wireName = wireName;
  }

  String wireName() {
    return wireName;
  }

  static Optional<TokenType> fromWireName(String name) {
    for (TokenType type : values()) {
      if (type.wireName.equals(name)) {
        return Optional.of(type);
      }
    }
    return Optional.empty();
  }
}
