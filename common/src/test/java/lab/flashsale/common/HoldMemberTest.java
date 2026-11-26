package lab.flashsale.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import lab.flashsale.common.RedisKeys.HoldMember;
import org.junit.jupiter.api.Test;

class HoldMemberTest {

  @Test
  void aMemberIsReservationIdColonUserIdAndParsesBack() {
    var member = new HoldMember("00000000-0000-0000-0000-000000000001", "user-1");

    assertThat(member.toString()).isEqualTo("00000000-0000-0000-0000-000000000001:user-1");
    assertThat(HoldMember.parse(member.toString())).isEqualTo(member);
  }

  @Test
  void aStringWithoutAReservationIdIsNotAMember() {
    assertThatThrownBy(() -> HoldMember.parse("no-colon")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> HoldMember.parse(":user")).isInstanceOf(IllegalArgumentException.class);
  }
}
