package lab.flashsale.waitingroom.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QueueStatusTest {

  @ParameterizedTest(name = "position {0}, cursor {1}, {2}/s -> ahead {3}, eta {4}s")
  @CsvSource({
      "1,    0,   300, 0,   1",   // first in line: nobody ahead, in with the next step
      "301,  300, 300, 0,   1",   // next after a step
      "300,  0,   300, 299, 1",   // last of the first step
      "301,  0,   300, 300, 2",   // first of the second step
      "1000, 0,   300, 999, 4"})
  void aWaitingUserSeesWhoIsStillAheadAndTheStepsUntilAdmission(
      long position, long admitted, int admitPerSec, long ahead, long etaSeconds) {
    assertThat(QueueStatus.Waiting.of(position, admitted, admitPerSec))
        .isEqualTo(new QueueStatus.Waiting(ahead, etaSeconds));
  }
}
