package zip.trev.llc.protovalidatejavalite.android.smoke;

/** The smoke-test app without the validation, which the size report compares it with. */
public final class BaselineApp {
  private BaselineApp() {}

  public static void main(String[] args) throws Exception {
    long now = System.currentTimeMillis() / 1000;
    User valid = Users.valid(now);
    User invalid = Users.invalid(valid, now);
    System.out.println(User.parseFrom(valid.toByteString()).equals(valid) + " " + invalid.getSerializedSize());
  }
}
