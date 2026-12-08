package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.MessageLite
import com.google.protobuf.UnsafeByteOperations
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import java.util.concurrent.ConcurrentHashMap

/**
 * Checks messages against the `buf.validate` rules that `protoc-gen-protovalidate-javalite` compiled where
 * their code was generated. It reads messages from their encoding, so it works with protobuf-javalite
 * messages, which carry no descriptors.
 *
 * ```
 * val validator = Validator.fromEncoded(UserValidationRules.encoded())
 * validator.validate("acme.user.v1.User", request.toByteArray()) // throws ValidationError, CompilationError or RuntimeError
 * ```
 *
 * A validator is thread-safe and meant to be shared: the rules of each message type are planned once, when
 * it is first compiled.
 *
 * @param rules the compiled rules of every message type that is validated, such as those that each generated
 * rules class holds. A type that several of them hold is validated with the first one's.
 * @param failFast whether a validation stops at the first violation it finds.
 * @throws CompilationError if the rules are of another format version than this runtime reads.
 */
class Validator
    @JvmOverloads
    @Throws(CompilationError::class)
    constructor(
        rules: List<CompiledRules>,
        private val failFast: Boolean = false,
    ) {
        private val universes = rules.map(::Universe)
        private val types = HashMap<String, Pair<Universe, Int>>()
        private val classes = HashMap<String, String>()
        private val compiled = ConcurrentHashMap<String, CompiledType>()

        init {
            for (universe in universes) {
                for ((name, index) in universe.indexes) types.putIfAbsent(name, universe to index)
                for ((javaClass, index) in universe.classes) classes.putIfAbsent(javaClass, universe.types[index].name)
            }
        }

        /** Every message type that this validator has rules for, with or without rules. */
        val typeNames: Set<String> get() = types.keys

        /**
         * The compiled form of the message type [typeName], whose rules, and those of the types it holds, are
         * planned once and reused.
         *
         * @throws CompilationError if the type is unknown, or its rules, or those of a type it holds, can't be used.
         */
        @Throws(CompilationError::class)
        fun compile(typeName: String): CompiledType {
            compiled[typeName]?.let { return it }
            val (universe, index) = types[typeName] ?: throw CompilationError("unknown message type: $typeName")
            universe.plan(index)
            return compiled.computeIfAbsent(typeName) { CompiledType(universe, index, failFast) }
        }

        /**
         * The compiled form of the message type whose generated class is [messageClass], found by the class's
         * name, which the compiled rules record.
         *
         * @throws CompilationError if no rules were compiled for the class's type, or they can't be used.
         */
        @Throws(CompilationError::class)
        fun compile(messageClass: Class<out MessageLite>): CompiledType {
            val typeName =
                classes[messageClass.name]
                    ?: throw CompilationError(
                        "no compiled rules for ${messageClass.name}: compile its .proto file with protoc-gen-protovalidate-javalite",
                    )
            return compile(typeName)
        }

        /**
         * Checks [message], whose type is found by its class, and returns normally if it follows its rules; see
         * [validate].
         */
        @Throws(ValidationError::class, CompilationError::class, RuntimeError::class)
        fun validate(message: MessageLite) = compile(message.javaClass).validate(message)

        /**
         * Checks [encoded], a message of the type [typeName], and returns normally if it follows its rules.
         *
         * @throws ValidationError if the message breaks its rules.
         * @throws CompilationError if the type's rules can't be used.
         * @throws RuntimeError if the message can't be decoded, a string that must be valid UTF-8 isn't, or a rule can't be evaluated.
         */
        @Throws(ValidationError::class, CompilationError::class, RuntimeError::class)
        fun validate(
            typeName: String,
            encoded: ByteArray,
        ) = compile(typeName).validate(encoded)

        /** Checks [message], of the type [typeName], by encoding it; see [validate]. */
        @Throws(ValidationError::class, CompilationError::class, RuntimeError::class)
        fun validate(
            typeName: String,
            message: MessageLite,
        ) = compile(typeName).validate(message)

        companion object {
            /** A validator for the encoded [CompiledRules] that each generated rules class's `encoded()` returns. */
            @JvmStatic
            @JvmOverloads
            @Throws(CompilationError::class)
            fun fromEncoded(
                encoded: List<ByteArray>,
                failFast: Boolean = false,
            ): Validator =
                Validator(
                    encoded.map {
                        try {
                            CompiledRules.parseFrom(it)
                        } catch (e: InvalidProtocolBufferException) {
                            throw CompilationError("the compiled rules are malformed: ${e.message}", e)
                        }
                    },
                    failFast,
                )

            /** A validator for one encoded [CompiledRules]. */
            @JvmStatic
            @Throws(CompilationError::class)
            fun fromEncoded(encoded: ByteArray): Validator = fromEncoded(listOf(encoded))
        }
    }

/**
 * A message type, compiled by [Validator.compile]: its rules are planned, so validating a message of it only
 * evaluates them.
 */
class CompiledType internal constructor(
    private val universe: Universe,
    private val index: Int,
    private val failFast: Boolean,
) {
    private val type = universe.types[index]

    /** The full name of the message type. */
    val typeName: String get() = type.name

    /**
     * Whether the type has rules, its own or those of a message type it holds. Without any, [validate] only
     * checks that the message's strings are valid UTF-8 where they must be, and passes a message of a type
     * that can hold no such string without reading it.
     */
    val hasRules: Boolean get() = type.hasRules

    /**
     * Checks [encoded], a message of this type, and returns normally if it follows its rules. Every string it
     * holds that must be valid UTF-8, as proto3 strings must, is checked, whether or not a rule reads it, as
     * protobuf checks it when it parses the message.
     *
     * @throws ValidationError if the message breaks its rules.
     * @throws CompilationError if the type's rules can't be used.
     * @throws RuntimeError if the message can't be decoded, a string that must be valid UTF-8 isn't, or a rule can't be evaluated.
     */
    @Throws(ValidationError::class, CompilationError::class, RuntimeError::class)
    fun validate(encoded: ByteArray) = validate(UnsafeByteOperations.unsafeWrap(encoded))

    /** Checks [message], a message of this type, by encoding it; see [validate]. */
    @Throws(ValidationError::class, CompilationError::class, RuntimeError::class)
    fun validate(message: MessageLite) = validate(message.toByteString())

    private fun validate(bytes: ByteString) {
        val indexes = Indexes()
        checkUtf8(universe, index, bytes, indexes)
        if (!type.hasRules) return
        val violations = Evaluation(universe, failFast, indexes).validate(index, bytes)
        if (violations.isNotEmpty()) throw ValidationError(violations)
    }
}
