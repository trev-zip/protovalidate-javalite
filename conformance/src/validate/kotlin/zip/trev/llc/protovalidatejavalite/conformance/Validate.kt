// The second step of protovalidate-conformance-javalite: validates the cases of a
// buf.validate.conformance.harness.TestConformanceRequest with the runtime and the rules that the first step,
// Compile.kt, compiled, and writes their TestConformanceResponse to standard output.
package zip.trev.llc.protovalidatejavalite.conformance

import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.UnsafeByteOperations
import zip.trev.llc.protovalidatejavalite.CompilationError
import zip.trev.llc.protovalidatejavalite.RuntimeError
import zip.trev.llc.protovalidatejavalite.ValidationError
import zip.trev.llc.protovalidatejavalite.Validator
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** A case: its name, and the type and encoding of its message, from its `google.protobuf.Any`. */
private class Case(
    val name: String,
    val type: String,
    val value: ByteArray,
)

fun main(args: Array<String>) {
    val (requestPath, rulesPath) = args
    val cases = readCases(File(requestPath).readBytes())
    val validator =
        try {
            Validator.fromEncoded(File(rulesPath).readBytes())
        } catch (e: CompilationError) {
            null.also { System.err.println("can't read the compiled rules: ${e.message}") }
        }
    val response = ByteArrayOutputStream()
    val out = CodedOutputStream.newInstance(response)
    for (case in cases) {
        // TestConformanceResponse: results = 1 (map<string, TestResult>).
        val entry = ByteArrayOutputStream()
        val entryOut = CodedOutputStream.newInstance(entry)
        entryOut.writeString(1, case.name)
        entryOut.writeByteArray(2, result(validator, case))
        entryOut.flush()
        out.writeByteArray(1, entry.toByteArray())
    }
    out.flush()
    System.out.write(response.toByteArray())
    System.out.flush()
}

/**
 * A case's TestResult: success = 1, validation_error = 2 (buf.validate.Violations), compilation_error = 3,
 * runtime_error = 4 and unexpected_error = 5.
 */
private fun result(
    validator: Validator?,
    case: Case,
): ByteArray {
    val bytes = ByteArrayOutputStream()
    val out = CodedOutputStream.newInstance(bytes)
    try {
        if (validator == null) throw CompilationError("the rules could not be compiled")
        validator.validate(case.type, case.value)
        out.writeBool(1, true)
    } catch (e: ValidationError) {
        out.writeByteArray(2, e.toViolations().toByteArray())
    } catch (e: CompilationError) {
        out.writeString(3, e.message.orEmpty())
    } catch (e: RuntimeError) {
        out.writeString(4, e.message.orEmpty())
    } catch (e: Exception) {
        out.writeString(5, StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString())
    }
    out.flush()
    return bytes.toByteArray()
}

/** TestConformanceRequest's cases = 3: map entries of key = 1 and value = 2, a google.protobuf.Any. */
private fun readCases(request: ByteArray): List<Case> {
    val cases = ArrayList<Case>()
    forEachField(UnsafeByteOperations.unsafeWrap(request)) { number, value ->
        if (number != 3) return@forEachField
        var name = ""
        var any = ByteString.EMPTY
        forEachField(value) { entryNumber, entryValue ->
            when (entryNumber) {
                1 -> name = entryValue.toStringUtf8()
                2 -> any = entryValue
            }
        }
        // google.protobuf.Any: type_url = 1, value = 2.
        var typeUrl = ""
        var message = ByteString.EMPTY
        forEachField(any) { anyNumber, anyValue ->
            when (anyNumber) {
                1 -> typeUrl = anyValue.toStringUtf8()
                2 -> message = anyValue
            }
        }
        cases += Case(name, typeUrl.substringAfterLast('/'), message.toByteArray())
    }
    return cases
}

/** Calls [action] with each length-delimited field of [bytes], skipping the others. */
private fun forEachField(
    bytes: ByteString,
    action: (Int, ByteString) -> Unit,
) {
    val input: CodedInputStream = bytes.newCodedInput()
    while (true) {
        val tag = input.readTag()
        if (tag == 0) break
        if (tag and 7 == 2) action(tag ushr 3, input.readBytes()) else input.skipField(tag)
    }
}
