package zip.trev.llc.protovalidatejavalite.compiler

import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import dev.cel.common.types.CelType
import dev.cel.common.types.SimpleType
import dev.cel.common.types.StructTypeReference
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class AnySelectionsTest {
    private val expressions =
        ExpressionCompiler(DescriptorPool(FileDescriptorSet.parseFrom(File(System.getProperty("protovalidate.fixtures")).readBytes())))

    private fun assertSelects(
        thisType: CelType,
        vararg expected: Pair<String, List<String>>,
    ) {
        for ((expression, fields) in expected) {
            assertEquals(fields, expressions.compile(expression, thisType)!!.selectedFromAnys.toList(), expression)
        }
    }

    @Test
    fun findsSelectionsFromThis() {
        assertSelects(
            SimpleType.ANY,
            "this.name == 'x'" to listOf("name"),
            "has(this.name)" to listOf("name"),
            "!has(this.name) || this.name == 'x' || this.age > 1" to listOf("name", "age"),
            "getField(this, 'in') == 'x'" to listOf("in"),
            "dyn(this).name == 'x'" to listOf("name"),
            // Only a Struct gets as far as the city, which is then JSON.
            "this.address.city == 'x'" to listOf("address"),
        )
    }

    @Test
    fun findsSelectionsFromFields() {
        assertSelects(
            StructTypeReference.create("fixtures.Anys"),
            "this.allowed.name == 'x'" to listOf("name"),
            "has(this.allowed.name)" to listOf("name"),
            "this.many[0].name == 'x'" to listOf("name"),
            "this.by_name['a'].name == 'x'" to listOf("name"),
            "this.by_name.a.name == 'x'" to listOf("name"),
            "(has(this.allowed) ? this.allowed : this.blocked).name == 'x'" to listOf("name"),
            "[this.allowed, this.blocked][1].name == 'x'" to listOf("name"),
            "{'a': this.allowed}['a'].name == 'x'" to listOf("name"),
            "dyn(this.many)[0].name == 'x'" to listOf("name"),
        )
    }

    @Test
    fun findsSelectionsInMacros() {
        assertSelects(
            StructTypeReference.create("fixtures.Anys"),
            "this.many.all(a, a.name == 'x')" to listOf("name"),
            "this.many.exists_one(a, has(a.name))" to listOf("name"),
            "this.many.filter(a, a.active)[0].name == 'x'" to listOf("active", "name"),
            "this.many.map(a, dyn(a)).exists(a, a.name == 'x')" to listOf("name"),
            "this.many.map(a, [a]).exists(l, l.exists(a, a.name == 'x'))" to listOf("name"),
            "(this.many + [this.allowed]).exists(a, a.name == 'x')" to listOf("name"),
            "this.by_name.all(k, this.by_name[k].name == 'x')" to listOf("name"),
        )
    }

    @Test
    fun ignoresOtherSelections() {
        assertSelects(
            SimpleType.ANY,
            "this <= duration('5s')" to emptyList(),
            // The items of a packed ListValue are JSON.
            "this[0].name == 'x'" to emptyList(),
            "dyn(this).all(item, item.name == 'x')" to emptyList(),
            // Pruned.
            "this == 'x' || (false && this.name == 'x')" to emptyList(),
        )
        assertSelects(
            StructTypeReference.create("fixtures.Anys"),
            "has(this.allowed)" to emptyList(),
            "has(this.by_name.a)" to emptyList(),
            "this.many.size() > 1 && this.allowed == this.blocked" to emptyList(),
            // A variable that shadows one that holds an Any.
            "this.many.all(a, ['x'].all(a, dyn(a).name == 'x'))" to emptyList(),
        )
        assertSelects(
            StructTypeReference.create("fixtures.Json"),
            "this.object.name == 'x'" to emptyList(),
            "this.object.address.city == 'x'" to emptyList(),
            "this.value.name == 'x'" to emptyList(),
            "this.list.all(item, item.name == 'x')" to emptyList(),
            "this.numbers.all(item, item.name == 'x')" to emptyList(),
        )
    }
}
