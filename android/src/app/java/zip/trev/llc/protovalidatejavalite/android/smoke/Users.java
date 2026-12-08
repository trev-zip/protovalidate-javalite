package zip.trev.llc.protovalidatejavalite.android.smoke;

import com.google.protobuf.Duration;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.Value;

/** The users that the smoke-test app validates, with {@code now} the time in seconds since the epoch. */
final class Users {
  private Users() {}

  /** A user that follows every rule. */
  static User valid(long now) {
    return User.newBuilder()
        .setName("Ada")
        .setEmail("ada@example.com")
        .addTags("a")
        .addTags("b")
        .putScores("a", 1)
        .setTimeout(Duration.newBuilder().setSeconds(30))
        .setCreated(Timestamp.newBuilder().setSeconds(now - 60))
        .setMetadata(Struct.newBuilder().putFields("k", Value.newBuilder().setBoolValue(true).build()))
        .setAddress(Address.newBuilder().setCity("London"))
        .setPhone("555")
        .build();
  }

  /** {@code valid}, changed to break every rule. */
  static User invalid(User valid, long now) {
    return valid.toBuilder()
        .setName("x")
        .setEmail("x")
        .addTags("a")
        .putScores("b", -1)
        .setTimeout(Duration.newBuilder().setSeconds(61))
        .setCreated(Timestamp.newBuilder().setSeconds(now + 86400))
        .setMetadata(
            valid.getMetadata().toBuilder()
                .putFields("l", Value.newBuilder().setNumberValue(1).build())
                .putFields("m", Value.newBuilder().setStringValue("s").build()))
        .setAddress(Address.newBuilder().setCity("london"))
        .clearContact()
        .build();
  }
}
