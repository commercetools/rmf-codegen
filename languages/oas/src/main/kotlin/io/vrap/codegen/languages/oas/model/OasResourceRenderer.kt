package io.vrap.codegen.languages.oas.model

import io.vrap.codegen.languages.extensions.*
import io.vrap.codegen.languages.extensions.toResourceName
import io.vrap.codegen.languages.oas.extensions.*
import io.vrap.rmf.codegen.io.TemplateFile
import io.vrap.rmf.codegen.rendering.ResourceRenderer
import io.vrap.rmf.codegen.rendering.utils.escapeAll
import io.vrap.rmf.codegen.rendering.utils.keepAngleIndent
import io.vrap.rmf.codegen.types.VrapObjectType
import io.vrap.rmf.codegen.types.VrapTypeProvider
import io.vrap.rmf.raml.model.modules.Api
import io.vrap.rmf.raml.model.resources.HttpMethod
import io.vrap.rmf.raml.model.resources.Method
import io.vrap.rmf.raml.model.resources.Resource
import io.vrap.rmf.raml.model.resources.UriParameter
import io.vrap.rmf.raml.model.responses.Body
import io.vrap.rmf.raml.model.responses.Response
import io.vrap.rmf.raml.model.security.SecuredBy
import io.vrap.rmf.raml.model.types.*
import org.eclipse.emf.ecore.EObject
import java.util.*

class OasResourceRenderer constructor(val api: Api, val vrapTypeProvider: VrapTypeProvider) : ResourceRenderer {
    override fun render(type: Resource): TemplateFile {
        vrapTypeProvider.doSwitch(type as EObject) as VrapObjectType

        val content = """
            |${type.fullUri.template}:${if (type.description != null) """
            |  description: |-
            |    <<${type.description.value.trim()}>>""" else ""}${if (type.fullUriParameters.size > 0) """
            |  parameters:
            |    <<${type.fullUriParameters.joinToString("\n") { it.renderUriParameter() }}>>""" else ""}${if (type.annotations.isNotEmpty()) """
            |  <<${type.annotations.joinToString("\n") { it.renderAnnotation() }} >>""" else ""}
            |  <<${type.methods.joinToString("\n") { renderMethod(it) }}>>
        """.trimMargin().keepAngleIndent()
        val relativePath = "resources/" + type.toResourceName()+ ".raml"
        return TemplateFile(
                relativePath = relativePath,
                content = content
        )
    }

    private fun renderMethod(method: Method): String {
        val bodies = method.bodies.filter { it.type != null }.filterNot { it.type is FileType }.plus(method.bodies.firstOrNull { it.type is FileType }).filterNotNull()
        val annotations = method.annotations.plus(method.`is`.flatMap { it.trait.annotations }).distinctBy { it.type.name }
        return """
            |${method.methodName}:${if (method.securedBy.isNotEmpty()) """
            |  security:
            |    <<${method.securedBy.joinToString("\n") { renderScheme(it)}}>>""" else ""}
            |  operationId: ${method.toRequestName()}${if (method.description != null) """
            |  description: |-
            |    <<${method.description.value.trim()}>>""" else ""}${if (method.queryParameters.isNotEmpty()) """
            |  parameters:
            |    <<${method.queryParameters.joinToString("\n") { renderQueryParameter(method,it) }}>>""" else ""}${if (method.bodies.any { it.type != null }) """
            |  requestBody:
            |    content:
            |    <<${bodies.joinToString("\n") { renderBody(it, method) } }>>""" else ""}${if (annotations.isNotEmpty()) """
            |  <<${annotations.joinToString("\n") { it.renderAnnotation() }} >>""" else ""}
            |  responses:
            |    <<${method.responses.joinToString("\n") { renderResponse(it, method) }}>>
        """.trimMargin().keepAngleIndent()
    }

    private fun renderCurlExample(method: Method) : String {
        val r = method.resource()
        val params = method.queryParameters.filter { p -> p.required }
        val queryParameters = "${if (params.isNotEmpty()) "?" else ""}${params.joinToString("&") { p -> "${p.name}={${p.name}}" }}"
        return when (method.method) {
            HttpMethod.PATCH,
            HttpMethod.PUT,
            HttpMethod.POST ->
                """
                    |curl -X ${method.methodName.uppercase(Locale.getDefault())} ${api.baseUri.template}${r.fullUri.template}$queryParameters -i \\
                    |--header 'Authorization: Bearer ${'$'}{BEARER_TOKEN}' \\
                    |--header 'Content-Type: application/json' \\
                    |--data-binary @- \<< DATA 
                    |${
                    requestExamples(
                        method.bodies.filter { it.type != null }.first(),
                        method
                    ).values.firstOrNull()?.value?.toJson() ?: ""
                }
                    |DATA
                """
            else ->
                """
                    |curl -X ${method.methodName.uppercase(Locale.getDefault())} ${api.baseUri.template}${r.fullUri.template}$queryParameters -i \\
                    |--header 'Authorization: Bearer ${'$'}{BEARER_TOKEN}'
                """
        }.trimMargin().escapeAll()
    }

    private fun renderScheme(securedBy: SecuredBy): String {
        return """
            |- ${securedBy.scheme.name}:
            |    <<${securedBy.parameters.getValue("scopes").toYaml()}>>
        """.trimMargin().keepAngleIndent()
    }

    private fun renderResponse(response: Response, method: Method): String {
        if (method.`is`.any { it.trait.responses.any { it.statusCode == response.statusCode && it.description?.value?.isNotBlank() == true } }) {
            val t = method.`is`.filter { it.trait.responses.isNotEmpty() }.flatMap { it.trait.responses.map { response -> response.statusCode to "${it.trait.name}_${response.statusCode}"  } }
            return """
                |\"${response.statusCode}\":
                |  ${"$"}ref: '#/components/responses/${t.first { (statusCode, _) -> statusCode == response.statusCode }.second}'
            """.trimMargin()
        }
        return """
            |\"${response.statusCode}\":
            |  description: |-
            |    <<${response.description?.value?.trim() ?: response.statusCode}>>
            |  content:${if (response.bodies.size > 0) """
            |    <<${response.bodies.joinToString("\n") { renderBody(it, method, response) } }>>""" else " {}"}
        """.trimMargin().keepAngleIndent()
    }

    private fun Method.hasExampleBody(): Boolean = this.hasBody() && requestExamples(this.bodies.filter { it.type != null }.first(), this).values.isNotEmpty()

    private fun Method.sendsBody(): Boolean = listOf(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH).contains(this.method)

    private fun requestExamples(body: Body, method: Method): Map<String, Example> {
        return body.inlineTypes.flatMap { inlineType -> inlineType.examples.map { example -> "${method.toRequestName()}-${if (example.name.isNotEmpty()) example.name else "default"}" to example } }.toMap()
    }

    private fun renderBody(body: Body, method: Method): String {
//        val bodyExamples = requestExamples(body, method)
        if (body.type is FileType) {
            return """
                |  "*/*":
                |    schema:
                |      type: string
            """.trimMargin().keepAngleIndent()
        }
        if (body.contentType == "multipart/form-data" && body.type is ObjectType) {
            return renderMultipartBody(body)
        }
        return """
            |  ${body.contentType}:${if (body.type != null) """
            |    schema:
            |      <<${body.type.renderAnyType()}>>
            """ else ""}
        """.trimMargin().keepAngleIndent()
//        |  <<${body.type.renderType(false)}>>${if (bodyExamples.isNotEmpty()) """
//            |  examples:
//            |    <<${bodyExamples.map { it.value.renderExample(it.key) }.joinToString("\n")}>>""" else ""}
//        |
    }

    /**
     * multipart/form-data parts are transferred as text or binary, so every part is rendered as plain string.
     * Referencing the model types would drag whole (discriminated) type hierarchies into the form body.
     */
    private fun renderMultipartBody(body: Body): String {
        val type = body.type as ObjectType
        val properties = type.allProperties.filterNot { it.isPatternProperty() }
        val required = properties.filter { it.required }.map { it.name }.sorted()
        return """
            |  ${body.contentType}:
            |    schema:
            |      type: "object"${if (required.isNotEmpty()) """
            |      required:
            |        <<${required.joinToString("\n") { "- $it" }}>>""" else ""}${if (properties.isNotEmpty()) """
            |      properties:
            |        <<${properties.joinToString("\n") { """
            |${it.name}:
            |  type: "string"
            """.trimMargin() }}>>""" else ""}
        """.trimMargin().keepAngleIndent()
    }

    private fun renderBody(body: Body, method: Method, response: Response): String {
//        val bodyExamples = body.inlineTypes.flatMap { inlineType -> inlineType.examples.map { example -> "${method.toRequestName()}-${response.statusCode}-${if (example.name.isNotEmpty()) example.name else "default"}" to example } }.toMap()
        if (body.type is ArrayType) {
            return """
                |${body.contentType}:${if (body.type != null) """
                |  schema:
                |    type: array
                |    items:
                |      ${"$"}ref: '#/components/schemas/${(body.type as ArrayType).items.name}'
                """ else ""}
            """.trimMargin().keepAngleIndent()
        }
        return """
            |${body.contentType}:${if (body.type != null) """
            |  schema:
            |    ${"$"}ref: '#/components/schemas/${body.type.name}'
            """ else ""}
        """.trimMargin().keepAngleIndent()
//        |  <<${body.type.renderType(false)}>>${if (bodyExamples.isNotEmpty()) """
//            |  examples:
//            |    <<${bodyExamples.map { it.value.renderExample(it.key) }.joinToString("\n")}>>""" else ""}
//        |
    }

    public fun renderUriParameter(uriParameter: UriParameter): String {
        val annotations = uriParameter.annotations.plus(uriParameter.type.annotations).distinctBy { it.type.name }
        return """
            |${uriParameter.name}:${if (uriParameter.type.enum.size > 0) """
            |  enum:
            |  <<${uriParameter.type.enum.joinToString("\n") { "- ${it.value}"}}>>""" else ""}${if (annotations.isNotEmpty()) """
            |  <<${annotations.joinToString("\n") { it.renderAnnotation() }} >>""" else ""}
            |  <<${uriParameter.type.renderType()}>>
            |  required: ${uriParameter.required}
        """.trimMargin().keepAngleIndent()
    }

    private fun renderQueryParameter(method: Method, queryParameter: QueryParameter): String {
        val traitAnnotations = method.`is`
            .flatMap { it.trait.queryParameters }
            .filter { it.name == queryParameter.name }
            .flatMap { it.annotations.plus(it.type.annotations) }
        val annotations = queryParameter.annotations.plus(queryParameter.type.annotations).plus(traitAnnotations).distinctBy { it.type.name }
        return """
            |- name: ${queryParameter.name}${if (queryParameter.type.default != null) """
            |  x-annotation-default: ${queryParameter.type.default.toYaml()}""" else ""}${if (annotations.isNotEmpty()) """
            |  <<${ annotations.joinToString("\n") { it.renderAnnotation() } } >>""" else ""}
            |  in: query
            |  required: ${queryParameter.required}
            |  style: form
            |  schema:
            |    <<${queryParameter.type.renderAnyType()}>>
            |  explode: true
        """.trimMargin().keepAngleIndent()
    }
}
