package zip.trev.llc.protovalidatejavalite.compiler

/** A rule that compiles, but that is likely to fail when a message is validated. */
public class CompilationWarning internal constructor(
    /** The name of the `.proto` file that declares the rule's message type. */
    public val file: String,
    /** The full name of the message type that the rule belongs to. */
    public val typeName: String,
    /** The rule, and what is wrong with it. */
    public val message: String,
) {
    override fun toString(): String = "$file: $typeName: $message"
}
