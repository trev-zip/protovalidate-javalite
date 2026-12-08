# The shrinker rules of protovalidate-javalite-runtime, which R8 applies when it shrinks an app.

# protobuf-javalite finds the fields of a message's class by their names, which protoc writes into the class,
# so they keep them, as protobuf's documentation of the lite runtime asks. The runtime parses its compiled
# rules and the well-known types this way, as well as the messages of CEL's protos.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
  <fields>;
}

# Validator.validate(message) finds a message's rules by its class's name, which
# protoc-gen-protovalidate-javalite records, so the classes of protobuf-javalite messages keep their names.
-keepnames class * extends com.google.protobuf.GeneratedMessageLite

# cel-java's runtime-android marks classes with JSR 305's @ThreadSafe, which it doesn't depend on, and which
# isn't needed at runtime.
-dontwarn javax.annotation.concurrent.ThreadSafe
