package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.Any
import com.google.protobuf.Duration
import com.google.protobuf.ListValue
import com.google.protobuf.Struct
import com.google.protobuf.Value
import fixtures.Proto3
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Custom rules on google.protobuf.Struct, Value, ListValue and Any fields, which CEL sees as a map, a JSON
 * value, a list and the message an Any packs, as protovalidate-go's does.
 */
class JsonAndAnyTest {
    private val validator = Validator.fromEncoded(File(System.getProperty("protovalidate.fixtures"), "fixtures.binpb").readBytes())

    private fun violations(message: Proto3.Json): List<String> =
        try {
            validator.validate(message)
            emptyList()
        } catch (e: ValidationError) {
            e.violations.map { "${fieldPathString(it.field)}: ${it.message}" }
        }

    private fun string(s: String) = Value.newBuilder().setStringValue(s).build()

    private fun number(n: Double) = Value.newBuilder().setNumberValue(n).build()

    private fun any(
        typeUrl: String,
        value: com.google.protobuf.MessageLite,
    ) = Any
        .newBuilder()
        .setTypeUrl(typeUrl)
        .setValue(value.toByteString())
        .build()

    @Test
    fun checksStructsAsMaps() {
        val named =
            Proto3.Json
                .newBuilder()
                .setObject(Struct.newBuilder().putFields("name", string("ada")))
                .build()
        assertEquals(emptyList(), violations(named))
        val unnamed =
            Proto3.Json
                .newBuilder()
                .setObject(Struct.newBuilder().putFields("age", number(36.0)))
                .build()
        assertEquals(listOf("object: must have a name"), violations(unnamed))
    }

    @Test
    fun checksValuesAsJson() {
        assertEquals(
            emptyList(),
            violations(
                Proto3.Json
                    .newBuilder()
                    .setValue(string("ok"))
                    .build(),
            ),
        )
        assertEquals(
            listOf("value: must be ok"),
            violations(
                Proto3.Json
                    .newBuilder()
                    .setValue(number(1.0))
                    .build(),
            ),
        )
    }

    @Test
    fun checksListValuesAsLists() {
        val list =
            ListValue
                .newBuilder()
                .addValues(number(1.0))
                .addValues(number(2.0))
                .addValues(number(3.0))
        assertEquals(
            listOf("list: must have at most 2 items"),
            violations(
                Proto3.Json
                    .newBuilder()
                    .setList(list)
                    .build(),
            ),
        )
    }

    @Test
    fun checksRepeatedValues() {
        val numbers =
            Proto3.Json
                .newBuilder()
                .addNumbers(number(1.0))
                .addNumbers(number(-1.0))
                .build()
        assertEquals(listOf("numbers[1]: must be positive"), violations(numbers))
    }

    @Test
    fun unpacksAnys() {
        fun timeout(seconds: Long) =
            Proto3.Json
                .newBuilder()
                .setTimeout(
                    any("type.googleapis.com/google.protobuf.Duration", Duration.newBuilder().setSeconds(seconds).build()),
                ).build()
        assertEquals(emptyList(), violations(timeout(5)))
        assertEquals(listOf("timeout: must be at most 5s"), violations(timeout(6)))
    }

    @Test
    fun cannotSelectFieldsOfAMessageAnAnyPacks() {
        // The lite runtime has no descriptor for the packed message, so it can't select its fields by name.
        val leaf =
            Proto3.Json
                .newBuilder()
                .setLeaf(
                    any(
                        "type.googleapis.com/fixtures.Leaf",
                        Proto3.Leaf
                            .newBuilder()
                            .setValue("x")
                            .build(),
                    ),
                ).build()
        val error = assertFailsWith<RuntimeError> { validator.validate(leaf) }
        assertTrue("json.leaf" in error.message!!, error.message)
    }

    @Test
    fun cannotSelectFieldsOfMessagesInAListOfAnys() {
        val leaf =
            any(
                "type.googleapis.com/fixtures.Leaf",
                Proto3.Leaf
                    .newBuilder()
                    .setValue("x")
                    .build(),
            )

        fun fails(
            rule: String,
            message: Proto3.AnySelections.Builder,
        ) {
            val error = assertFailsWith<RuntimeError> { validator.validate(message.build()) }
            assertTrue(rule in error.message!!, error.message)
        }
        fails("any_selections.message", Proto3.AnySelections.newBuilder().setOne(leaf))
        fails("any_selections.list", Proto3.AnySelections.newBuilder().addMany(leaf))
        fails("has(this.value)", Proto3.AnySelections.newBuilder().addItems(leaf))
    }

    @Test
    fun selectsKeysOfAStructAnAnyPacks() {
        fun packed(value: String) =
            any("type.googleapis.com/google.protobuf.Struct", Struct.newBuilder().putFields("value", string(value)).build())
        assertEquals(
            emptyList(),
            violations(
                Proto3.Json
                    .newBuilder()
                    .setLeaf(packed("x"))
                    .build(),
            ),
        )
        assertEquals(
            listOf("leaf: must be a leaf of x"),
            violations(
                Proto3.Json
                    .newBuilder()
                    .setLeaf(packed("y"))
                    .build(),
            ),
        )
        validator.validate(
            Proto3.AnySelections
                .newBuilder()
                .setOne(packed("x"))
                .addMany(packed("x"))
                .addItems(packed("x"))
                .build(),
        )
    }
}
