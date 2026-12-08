package zip.trev.llc.protovalidatejavalite.android.smoke;

import build.buf.validate.Violation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import zip.trev.llc.protovalidatejavalite.ErrorsKt;
import zip.trev.llc.protovalidatejavalite.ProtovalidateException;
import zip.trev.llc.protovalidatejavalite.ValidationError;
import zip.trev.llc.protovalidatejavalite.Validator;

/**
 * The smoke-test app, which the android project shrinks with R8, applying the runtime's shrinker rules as an
 * app's build does, and runs: it validates messages as an app would, and fails if it doesn't get the
 * violations that the unshrunk runtime gets.
 */
public final class SmokeApp {
  private SmokeApp() {}

  private static final List<String> EXPECTED =
      Arrays.asList(
          "  [user.name_not_email]",
          "address.city [address.city]",
          "contact [required]",
          "created [timestamp.lt_now]",
          "email [string.email]",
          "metadata [user.metadata]",
          "scores[\"b\"] [int32.gte]",
          "tags [repeated.unique]",
          "timeout [duration.lte]");

  public static void main(String[] args) throws ProtovalidateException {
    Validator validator = Validator.fromEncoded(SmokeValidationRules.encoded());
    long now = System.currentTimeMillis() / 1000;

    User valid = Users.valid(now);
    // Found by its class, whose name the shrinker rules keep.
    validator.validate(valid);
    validator.validate("smoke.v1.User", valid.toByteArray());

    User invalid = Users.invalid(valid, now);
    List<String> found = violations(validator, invalid);
    if (!found.equals(EXPECTED)) {
      throw new AssertionError("expected violations " + EXPECTED + ", found " + found);
    }
    System.out.println("smoke test passed: " + found.size() + " violations");
  }

  private static List<String> violations(Validator validator, User user) throws ProtovalidateException {
    try {
      validator.validate(user);
    } catch (ValidationError e) {
      List<String> found = new ArrayList<>();
      for (Violation violation : e.getViolations()) {
        String path = violation.hasField() ? ErrorsKt.fieldPathString(violation.getField()) : " ";
        found.add(path + " [" + violation.getRuleId() + "]");
      }
      Collections.sort(found);
      return found;
    }
    throw new AssertionError("expected " + user + " to be invalid");
  }
}
