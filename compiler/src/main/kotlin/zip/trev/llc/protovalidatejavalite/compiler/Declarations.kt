// Copyright 2023-2026 Buf Technologies, Inc.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.
//
// Modified by protovalidate-javalite: ported to Kotlin from protovalidate-java v1.3.1's
// src/main/java/build/buf/protovalidate/CustomDeclarations.java, without the redeclaration of
// `matches`, whose standard declaration has the same overload IDs. The runtime binds these overload
// IDs.

package zip.trev.llc.protovalidatejavalite.compiler

import dev.cel.common.CelFunctionDecl
import dev.cel.common.CelFunctionDecl.newFunctionDeclaration
import dev.cel.common.CelOverloadDecl.newGlobalOverload
import dev.cel.common.CelOverloadDecl.newMemberOverload
import dev.cel.common.types.ListType
import dev.cel.common.types.SimpleType

/** protovalidate's CEL functions, which its rules' expressions call. */
internal val protovalidateFunctions: List<CelFunctionDecl> =
    listOf(
        newFunctionDeclaration(
            "getField",
            newGlobalOverload("get_field_any_string", SimpleType.DYN, listOf(SimpleType.ANY, SimpleType.STRING)),
        ),
        newFunctionDeclaration(
            "isIp",
            newMemberOverload("is_ip", SimpleType.BOOL, listOf(SimpleType.STRING, SimpleType.INT)),
            newMemberOverload("is_ip_unary", SimpleType.BOOL, listOf(SimpleType.STRING)),
        ),
        newFunctionDeclaration(
            "isIpPrefix",
            newMemberOverload(
                "is_ip_prefix_int_bool",
                SimpleType.BOOL,
                listOf(SimpleType.STRING, SimpleType.INT, SimpleType.BOOL),
            ),
            newMemberOverload("is_ip_prefix_int", SimpleType.BOOL, listOf(SimpleType.STRING, SimpleType.INT)),
            newMemberOverload("is_ip_prefix_bool", SimpleType.BOOL, listOf(SimpleType.STRING, SimpleType.BOOL)),
            newMemberOverload("is_ip_prefix", SimpleType.BOOL, listOf(SimpleType.STRING)),
        ),
        newFunctionDeclaration("isUriRef", newMemberOverload("is_uri_ref", SimpleType.BOOL, listOf(SimpleType.STRING))),
        newFunctionDeclaration("isUri", newMemberOverload("is_uri", SimpleType.BOOL, listOf(SimpleType.STRING))),
        newFunctionDeclaration("isEmail", newMemberOverload("is_email", SimpleType.BOOL, listOf(SimpleType.STRING))),
        newFunctionDeclaration("isHostname", newMemberOverload("is_hostname", SimpleType.BOOL, listOf(SimpleType.STRING))),
        newFunctionDeclaration(
            "isHostAndPort",
            newMemberOverload(
                "string_bool_is_host_and_port_bool",
                SimpleType.BOOL,
                listOf(SimpleType.STRING, SimpleType.BOOL),
            ),
        ),
        newFunctionDeclaration(
            "startsWith",
            newMemberOverload("starts_with_bytes", SimpleType.BOOL, listOf(SimpleType.BYTES, SimpleType.BYTES)),
        ),
        newFunctionDeclaration(
            "endsWith",
            newMemberOverload("ends_with_bytes", SimpleType.BOOL, listOf(SimpleType.BYTES, SimpleType.BYTES)),
        ),
        newFunctionDeclaration(
            "contains",
            newMemberOverload("contains_bytes", SimpleType.BOOL, listOf(SimpleType.BYTES, SimpleType.BYTES)),
        ),
        newFunctionDeclaration("isNan", newMemberOverload("is_nan", SimpleType.BOOL, listOf(SimpleType.DOUBLE))),
        newFunctionDeclaration(
            "isInf",
            newMemberOverload("is_inf_unary", SimpleType.BOOL, listOf(SimpleType.DOUBLE)),
            newMemberOverload("is_inf_binary", SimpleType.BOOL, listOf(SimpleType.DOUBLE, SimpleType.INT)),
        ),
        newFunctionDeclaration(
            "unique",
            listOf(SimpleType.STRING, SimpleType.INT, SimpleType.UINT, SimpleType.DOUBLE, SimpleType.BYTES, SimpleType.BOOL)
                .map { type ->
                    newMemberOverload("unique_list_${type.name().lowercase()}", SimpleType.BOOL, listOf(ListType.create(type)))
                },
        ),
    )
