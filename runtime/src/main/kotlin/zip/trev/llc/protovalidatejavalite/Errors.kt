package zip.trev.llc.protovalidatejavalite

import build.buf.validate.FieldPath
import build.buf.validate.FieldPathElement
import build.buf.validate.Violation
import build.buf.validate.Violations

/**
 * Why a message could not be validated, or is not valid: a [ValidationError] when it breaks its rules, a
 * [CompilationError] when the rules of its type can't be used, and a [RuntimeError] when the message or a
 * rule's evaluation fails.
 */
sealed class ProtovalidateException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * A message that breaks its type's rules. [violations] lists each broken rule in the order the rules were checked.
 */
class ValidationError internal constructor(
    val violations: List<Violation>,
) : ProtovalidateException(describe(violations)) {
    /** The violations as `buf.validate.Violations`, which a status carries as a detail. */
    fun toViolations(): Violations = Violations.newBuilder().addAllViolations(violations).build()
}

/**
 * The rules of a message type can't be used: a rule is wrong, its expression can't be type-checked, or the
 * runtime can't run it. The type is unknown, or a [Validator] can't read the compiled rules, also fail so.
 */
class CompilationError(
    message: String,
    cause: Throwable? = null,
) : ProtovalidateException(message, cause)

/**
 * A message can't be checked: its encoding is malformed, a string that must be valid UTF-8 isn't, or the
 * evaluation of a rule fails, as it does for a division by zero.
 */
class RuntimeError(
    message: String,
    cause: Throwable? = null,
) : ProtovalidateException(message, cause)

/** The error's message: the first violation as `field.path: message`, and how many more there are. */
private fun describe(violations: List<Violation>): String {
    val first = violations.firstOrNull() ?: return "validation error"
    val more = if (violations.size > 1) " (and ${violations.size - 1} more)" else ""
    return "validation error: ${describe(first)}$more"
}

/** [violation] as protovalidate writes it: `field.path: message`. */
fun describe(violation: Violation): String {
    val text = violation.message.ifEmpty { if (violation.ruleId.isNotEmpty()) "[${violation.ruleId}]" else "[unknown]" }
    val path = if (violation.hasField()) fieldPathString(violation.field) else ""
    return if (path.isEmpty()) text else "$path: $text"
}

/** [path] as protovalidate-java writes it, such as `users["ada"].name`. */
fun fieldPathString(path: FieldPath): String =
    path.elementsList.joinToString(".") { element ->
        val subscript =
            when (element.subscriptCase) {
                FieldPathElement.SubscriptCase.INDEX -> "[${java.lang.Long.toUnsignedString(element.index)}]"
                FieldPathElement.SubscriptCase.BOOL_KEY -> "[${element.boolKey}]"
                FieldPathElement.SubscriptCase.INT_KEY -> "[${element.intKey}]"
                FieldPathElement.SubscriptCase.UINT_KEY -> "[${java.lang.Long.toUnsignedString(element.uintKey)}]"
                FieldPathElement.SubscriptCase.STRING_KEY -> "[\"${element.stringKey.replace("\\", "\\\\").replace("\"", "\\\"")}\"]"
                FieldPathElement.SubscriptCase.SUBSCRIPT_NOT_SET, null -> ""
            }
        element.fieldName + subscript
    }
