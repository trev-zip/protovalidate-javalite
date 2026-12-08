package zip.trev.llc.protovalidatejavalite.plugin

import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest

/** protoc-gen-protovalidate-javalite: reads protoc's request from stdin, and writes its response to stdout. */
fun main() {
    val request = CodeGeneratorRequest.parseFrom(System.`in`)
    val response = generate(request) { System.err.println("protoc-gen-protovalidate-javalite: warning: $it") }
    response.writeTo(System.out)
    System.out.flush()
}
