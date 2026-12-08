package zip.trev.llc.protovalidatejavalite

import build.buf.validate.Rule
import build.buf.validate.Violation
import build.buf.validate.Violations
import zip.trev.llc.protovalidatejavalite.Encoder.Companion.any
import zip.trev.llc.protovalidatejavalite.Encoder.Companion.encode
import java.io.File
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Validates hand-encoded messages of the compiler's test protos (`fixtures.*`), which it compiled for these
 * tests, and checks the violations against what protovalidate says for them.
 */
class ValidatorTest {
    private val encodedRules = File(System.getProperty("protovalidate.fixtures"), "fixtures.binpb").readBytes()
    private val validator = Validator.fromEncoded(encodedRules)

    /** The violations of a message of [type], as `field | rule | id | message`, with `(key)` for those of keys. */
    private fun violations(
        type: String,
        message: ByteArray,
        validator: Validator = this.validator,
    ): List<String> =
        try {
            validator.validate("fixtures.$type", message)
            emptyList()
        } catch (e: ValidationError) {
            e.violations.map(::summary)
        }

    private fun summary(violation: Violation): String =
        listOf(
            fieldPathString(violation.field),
            fieldPathString(violation.rule),
            violation.ruleId + if (violation.forKey) " (key)" else "",
            violation.message,
        ).joinToString(" | ")

    private fun strings(block: Encoder.() -> Unit) = encode(block)

    @Test
    fun acceptsValidMessages() {
        val message =
            strings {
                string(1, "abc")
                string(2, "ab")
                message(3) {
                    string(1, "k")
                    int32(2, 1)
                }
                message(4) { int32(1, 11) }
                message(5) { int64(1, 2) }
            }
        assertEquals(emptyList(), violations("Strings", message))
        assertEquals(emptyList(), violations("Strings", ByteArray(0)).filter { "name" !in it })
    }

    @Test
    fun checksStandardRules() {
        assertEquals(
            listOf("name | string.min_len | string.min_len | must be at least 3 characters"),
            violations("Strings", strings { string(1, "ab") }),
        )
        // An unset string that doesn't track presence is the empty string, which the rule checks.
        assertEquals(
            listOf("name | string.min_len | string.min_len | must be at least 3 characters"),
            violations("Strings", ByteArray(0)),
        )
    }

    @Test
    fun checksWrappersAndDurations() {
        assertEquals(
            listOf("wrapped | int32.gt | int32.gt | must be greater than 10"),
            violations(
                "Strings",
                strings {
                    string(1, "abc")
                    message(4) { int32(1, 10) }
                },
            ),
        )
        // A wrapper that holds its zero value is encoded without it.
        assertEquals(
            listOf("wrapped | int32.gt | int32.gt | must be greater than 10"),
            violations(
                "Strings",
                strings {
                    string(1, "abc")
                    message(4) {}
                },
            ),
        )
        assertEquals(
            listOf("timeout | duration.gt | duration.gt | must be greater than 1.500s"),
            violations(
                "Strings",
                strings {
                    string(1, "abc")
                    message(5) { int64(1, 1) }
                },
            ),
        )
    }

    @Test
    fun checksItemsWithIndexesAndIgnoredZeroValues() {
        val message =
            strings {
                string(1, "abc")
                string(2, "")
                string(2, "a")
                string(2, "bc")
                string(2, "d")
            }
        assertEquals(
            listOf(
                "tags[1] | repeated.items.string.min_len | string.min_len | must be at least 2 characters",
                "tags[3] | repeated.items.string.min_len | string.min_len | must be at least 2 characters",
            ),
            violations("Strings", message),
        )
    }

    @Test
    fun checksMapKeysAndValues() {
        val message =
            strings {
                string(1, "abc")
                message(3) {
                    string(1, "toolong")
                    int32(2, 0)
                }
                message(3) {
                    string(1, "ok")
                    int32(2, -1)
                }
                message(3) { string(1, "z") }
            }
        assertEquals(
            listOf(
                "counts[\"ok\"] | map.values.int32.gt | int32.gt | must be greater than 0",
                "counts[\"toolong\"] | map.keys.string.max_len | string.max_len (key) | must be at most 4 characters",
                "counts[\"toolong\"] | map.values.int32.gt | int32.gt | must be greater than 0",
                // A value an entry leaves out is zero.
                "counts[\"z\"] | map.values.int32.gt | int32.gt | must be greater than 0",
            ),
            violations("Strings", message),
        )
    }

    @Test
    fun checksPredefinedRules() {
        assertEquals(
            listOf("small | int32.[fixtures.at_most] | int32.at_most | must be at most 5"),
            violations(
                "Strings",
                strings {
                    string(1, "abc")
                    int32(6, 6)
                },
            ),
        )
        assertEquals(
            emptyList(),
            violations(
                "Strings",
                strings {
                    string(1, "abc")
                    int32(6, 5)
                },
            ),
        )
    }

    @Test
    fun checksNestedMessagesWithPaths() {
        val message =
            encode {
                message(1) { string(1, "a") }
                message(2) { string(1, "abc") }
                message(2) { string(1, "b") }
                message(3) {
                    string(1, "k")
                    message(2) {}
                }
                message(4) { string(1, "x") }
            }
        assertEquals(
            listOf(
                "strings.name | string.min_len | string.min_len | must be at least 3 characters",
                "many[1].name | string.min_len | string.min_len | must be at least 3 characters",
                "by_name[\"k\"].name | string.min_len | string.min_len | must be at least 3 characters",
            ),
            violations("Outer", message),
        )
    }

    @Test
    fun checksRecursiveTypes() {
        val message =
            encode {
                int32(2, 10)
                message(1) {
                    int32(2, 3)
                    message(1) { int32(2, 11) }
                }
            }
        assertEquals(
            // In field order: child is declared before depth.
            listOf(
                "child.child.depth | int32.lt | int32.lt | must be less than 10",
                "depth | int32.lt | int32.lt | must be less than 10",
            ),
            violations("Recursive", message),
        )
    }

    @Test
    fun checksOneofs() {
        assertEquals(
            listOf(
                " |  | message.oneof | one of a, b must be set",
                "choice |  | required | exactly one field is required in oneof",
            ),
            violations("Oneofs", ByteArray(0)),
        )
        assertEquals(
            listOf(" |  | message.oneof | only one of a, b can be set"),
            violations(
                "Oneofs",
                encode {
                    string(1, "x")
                    string(2, "y")
                    int32(3, 1)
                },
            ),
        )
        assertEquals(
            emptyList(),
            violations(
                "Oneofs",
                encode {
                    string(2, "y")
                    int32(4, 0)
                },
            ),
        )
    }

    @Test
    fun checksMessageRules() {
        assertEquals(
            listOf(" |  | lo_below_hi | lo must be below hi"),
            violations(
                "MessageRule",
                encode {
                    int32(1, 2)
                    int32(2, 1)
                },
            ),
        )
        assertEquals(
            emptyList(),
            violations(
                "MessageRule",
                encode {
                    int32(1, 1)
                    int32(2, 2)
                },
            ),
        )
    }

    @Test
    fun checksRequiredAndIgnoredFields() {
        assertEquals(listOf("leaf | required | required | value is required"), violations("Required", ByteArray(0)))
        // IGNORE_ALWAYS skips the field's rules.
        assertEquals(
            emptyList(),
            violations(
                "Required",
                encode {
                    message(1) {}
                    string(2, "x")
                },
            ),
        )
    }

    @Test
    fun checksDefinedEnumValuesOfEitherEncoding() {
        val message =
            encode {
                int32(2, 3)
                // 1 is the zero value, which the items' rule ignores, and 3 and 5 are not defined.
                int32(3, 1)
                int32(3, 3)
                packedInt32s(3, 2, 5)
            }
        assertEquals(
            listOf(
                "level | enum.defined_only | enum.defined_only | value must be one of the defined enum values",
                "levels[1] | repeated.items.enum.defined_only | enum.defined_only | value must be one of the defined enum values",
                "levels[3] | repeated.items.enum.defined_only | enum.defined_only | value must be one of the defined enum values",
            ),
            violations("Proto2", message),
        )
    }

    @Test
    fun checksAnyTypeUrls() {
        val message =
            encode {
                any(1, "type.googleapis.com/other")
                any(2, "type.googleapis.com/fixtures.Leaf")
                any(3, "type.googleapis.com/fixtures.Leaf")
                any(3, "type.googleapis.com/x")
            }
        assertEquals(
            listOf(
                "allowed | any.in | any.in | type URL must be in the allow list",
                "blocked | any.not_in | any.not_in | type URL must not be in the block list",
                "many[1] | repeated.items.any.in | any.in | type URL must be in the allow list",
            ),
            violations("Anys", message),
        )
        assertEquals(emptyList(), violations("Anys", ByteArray(0)))
    }

    @Test
    fun evaluatesNow() {
        fun timestamp(seconds: Long) = encode { message(1) { int64(1, seconds) } }
        val past = Instant.now().epochSecond - 3600
        assertEquals(emptyList(), violations("Times", timestamp(past)))
        assertEquals(
            listOf("when | timestamp.lt_now | timestamp.lt_now | must be less than now"),
            violations("Times", timestamp(past + 7200)),
        )
    }

    @Test
    fun stopsAtTheFirstViolationWhenFailingFast() {
        val message =
            strings {
                string(1, "a")
                string(2, "b")
            }
        assertEquals(2, violations("Strings", message).size)
        assertEquals(1, violations("Strings", message, Validator.fromEncoded(listOf(encodedRules), failFast = true)).size)
    }

    @Test
    fun checksUtf8WhetherOrNotARuleReadsTheString() {
        val invalid = byteArrayOf(0xff.toByte())

        fun utf8(
            type: String,
            message: ByteArray,
        ): String = assertFailsWith<RuntimeError> { validator.validate("fixtures.$type", message) }.message!!
        // A type without rules is still checked, in its fields, its messages and its map entries.
        assertEquals("string field fixtures.NoRules.text contains invalid UTF-8", utf8("NoRules", encode { bytes(1, invalid) }))
        assertEquals(
            "string field fixtures.Leaf.value contains invalid UTF-8",
            utf8("NoRules", encode { message(2) { bytes(1, invalid) } }),
        )
        assertEquals(
            "string field fixtures.NoRules.LabelsEntry.value contains invalid UTF-8",
            utf8(
                "NoRules",
                encode {
                    message(3) {
                        int32(1, 1)
                        bytes(2, invalid)
                    }
                },
            ),
        )
        // A string a rule doesn't read, in a type that has rules, and one it does read.
        assertEquals(
            "string field fixtures.Leaf.value contains invalid UTF-8",
            utf8("Required", encode { message(1) { bytes(1, invalid) } }),
        )
        assertEquals("string field fixtures.Strings.name contains invalid UTF-8", utf8("Strings", encode { bytes(1, invalid) }))
        // Only proto3 strings, and editions strings that are verified, must be valid.
        assertEquals("string field fixtures.Editions.verified contains invalid UTF-8", utf8("Editions", encode { bytes(1, invalid) }))
        assertEquals(emptyList(), violations("Editions", encode { bytes(2, invalid) }))
        assertEquals(emptyList(), violations("Proto2", encode { bytes(1, invalid) }))
    }

    @Test
    fun passesTypesWithoutRulesWithoutReadingThem() {
        assertFalse(validator.compile("fixtures.Empty").hasRules)
        assertFalse(validator.compile("fixtures.NoRules").hasRules)
        assertTrue(validator.compile("fixtures.Outer").hasRules)
        // The bytes are not decoded: garbage in a type that holds no string passes.
        validator.validate("fixtures.Empty", byteArrayOf(0x0b, 0x01))
        assertEquals("fixtures.Outer", validator.compile("fixtures.Outer").typeName)
    }

    @Test
    fun reportsCompilationErrors() {
        val invalid = assertFailsWith<CompilationError> { validator.compile("fixtures.Invalid") }
        assertEquals("expected rule int32, got string on field value", invalid.message)
        assertFailsWith<CompilationError> { validator.validate("fixtures.ContainsInvalid", ByteArray(0)) }
        assertEquals(
            "unknown message type: fixtures.Missing",
            assertFailsWith<CompilationError> { validator.compile("fixtures.Missing") }.message,
        )
    }

    @Test
    fun reportsMalformedMessages() {
        // A length that runs past the end.
        assertTrue(
            assertFailsWith<RuntimeError> {
                validator.validate("fixtures.Strings", byteArrayOf(0x0a, 0x05, 0x01))
            }.message!!.startsWith("malformed"),
        )
    }

    @Test
    fun rejectsOtherFormatVersions() {
        val other =
            zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
                .newBuilder()
                .setVersion(COMPILED_RULES_VERSION + 1)
                .build()
        assertFailsWith<CompilationError> { Validator(listOf(other)) }
    }

    @Test
    fun validatesLiteMessages() {
        // buf.validate.Rule's first field is a string, as fixtures.Strings's is.
        val message = Rule.newBuilder().setId("ab").build()
        val error = assertFailsWith<ValidationError> { validator.validate("fixtures.Strings", message) }
        assertEquals(listOf("name | string.min_len | string.min_len | must be at least 3 characters"), error.violations.map(::summary))
        validator.validate("fixtures.Strings", Rule.newBuilder().setId("abc").build())
    }

    @Test
    fun describesViolationsForStatuses() {
        val error =
            assertFailsWith<ValidationError> {
                validator.validate(
                    "fixtures.Strings",
                    strings {
                        string(1, "a")
                        string(2, "b")
                    },
                )
            }
        assertEquals("validation error: name: must be at least 3 characters (and 1 more)", error.message)
        assertEquals(error.violations, Violations.parseFrom(error.toViolations().toByteArray()).violationsList)
    }

    @Test
    fun validatesConcurrently() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks =
                (0 until 64).map { n ->
                    Callable {
                        val name = if (n % 2 == 0) "abc" else "a"
                        runCatching { validator.validate("fixtures.Strings", strings { string(1, name) }) }.exceptionOrNull()
                    }
                }
            val results = pool.invokeAll(tasks).map { it.get() }
            assertEquals(32, results.count { it == null })
            assertEquals(32, results.count { it is ValidationError })
        } finally {
            pool.shutdown()
        }
    }
}
