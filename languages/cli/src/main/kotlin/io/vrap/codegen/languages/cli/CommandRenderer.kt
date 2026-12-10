package io.vrap.codegen.languages.cli

import io.vrap.codegen.languages.extensions.isPatternProperty
import io.vrap.codegen.languages.extensions.resource
import io.vrap.rmf.codegen.io.TemplateFile
import io.vrap.rmf.codegen.rendering.MethodRenderer
import io.vrap.rmf.raml.model.resources.Method
import io.vrap.rmf.raml.model.resources.Resource
import io.vrap.rmf.raml.model.types.ArrayType
import io.vrap.rmf.raml.model.types.BooleanType
import io.vrap.rmf.raml.model.types.IntegerInstance
import io.vrap.rmf.raml.model.types.IntegerType
import io.vrap.rmf.raml.model.types.NumberInstance
import io.vrap.rmf.raml.model.types.NumberType
import io.vrap.rmf.raml.model.types.QueryParameter

/* Generates one CLI command file per API method, for the `sphere` topic.
 The framework calls render once for every method of every resource in the spec (MethodGenerator in CliModule), the same way the TypeScript SDK's
 RequestBuilder is called once per resource.
 Not handled yet: actions (e.g. /carts/replicate), nested resources (e.g. /orders/edits), scoped resources (e.g. /in-store/key={storeKey}/carts)
 and the project endpoint itself.
 */

class CommandRenderer : MethodRenderer {

    override fun render(type: Method): TemplateFile {
        val resource = type.resource()
        val collection = collectionOf(resource) ?: return noFile()
        val name = collection.relativeUri.template.removePrefix("/")
        if (name in NOT_GENERATED) return noFile()

        val verb = verbOf(type.methodName, isItem = resource != collection) ?: return noFile()
        val identifier = identifierOf(collection)

        // The key= (or order-number=, ...) method has no file of its own, it adds `--key` (or `--order-number`, ...) to the {ID} command
        if (resource == identifier?.resource) return noFile()

        val identifierMethod = if (resource == collection) null else identifier?.resource?.method(type.methodName)
        return commandFile(
            name = name,
            verb = verb,
            identifier = if (identifierMethod != null) identifier?.name else null,
            queryParameters = type.queryParameters + (identifierMethod?.queryParameters ?: emptyList()),
        )
    }

    private fun commandFile(
        name: String,
        verb: String,
        identifier: String?,
        queryParameters: List<QueryParameter>,
    ): TemplateFile {
        val factory = "makeSphere${verb.replaceFirstChar { it.uppercase() }}Command"
        val query = queryItems(verb, queryParameters)

        val content = """
            |$HEADER
            |import { $factory } from "../../../common/crud/$verb.js";
            |export default $factory({
            |  endpoint: "$name",
            |  displayName: "${displayName(name)}",${if (identifier != null) """
            |${identifierLine(identifier)}""" else ""}${if (query.isNotEmpty()) """
            |${queryLine(query)}""" else ""}
            |});
            """.trimMargin() + "\n"

        return TemplateFile(relativePath = "$name/$verb.ts", content = content)
    }

    private fun identifierLine(identifier: String): String =
        if (identifier == "key") "  supportsKey: true,"
        else """  alternateIdentifier: { flag: "$identifier", label: "${identifier.replace("-", " ")}" },"""

    /* Finds the top-level resource a resource belongs to:
    /{projectKey}/categories -> itself
    /{projectKey}/categories/{ID} -> /{projectKey}/categories
    /{projectKey}/categories/key={key} -> /{projectKey}/categories
    /{projectKey}/orders/order-number={orderNumber} -> /{projectKey}/orders
    Returns null for anything else (actions, nested and scoped resources), which isn't handled yet
    */
    private fun collectionOf(resource: Resource): Resource? {
        val parent = resource.parent() ?: return null
        if (parent.fullUri.template == PROJECT && STATIC_SEGMENT.matches(resource.relativeUri.template)) {
            return resource
        }
        val parentIsCollection = collectionOf(parent) == parent
        val isItem = resource.relativeUri.template == BY_ID || resource == identifierOf(parent)?.resource
        return if (parentIsCollection && isItem) parent else null
    }

    // The other way to address one item, besides its ID
    private data class Identifier(val name: String, val resource: Resource)

    private fun identifierOf(collection: Resource): Identifier? {
        val candidates = collection.resources.mapNotNull { child ->
            ASSIGNED_SEGMENT.matchEntire(child.relativeUri.template)?.let { Identifier(it.groupValues[1], child) }
        }
        return candidates.firstOrNull { it.name == "key" }
            ?: candidates.firstOrNull {
                it.resource.method("get") != null &&
                    (it.resource.method("post") != null || it.resource.method("delete") != null)
            }
    }

    /** HTTP method -> CLI command, depending on whether the URL is the collection or one item */
    private fun verbOf(httpMethod: String, isItem: Boolean): String? =
        if (isItem) ITEM_VERBS[httpMethod] else COLLECTION_VERBS[httpMethod]

    private fun queryItems(verb: String, parameters: List<QueryParameter>): List<List<String>> {
        val handledByFactory = HANDLED_BY_FACTORY[verb] ?: emptyList()
        val normal = parameters
            .filterNot { it.isPatternProperty() || it.name in handledByFactory }
            .distinctBy { it.name }
            .map { queryItem(it) }
        val hasPredicateVar = parameters.any { it.isPatternProperty() }
        return normal + if (hasPredicateVar) listOf(listOf("""name: "var"""", """type: "var"""")) else emptyList()
    }

    private fun queryItem(param: QueryParameter): List<String> {
        val multiple = param.type is ArrayType
        // for a list (e.g. string[]) the CLI wants the type of the items
        val scalar = if (multiple) (param.type as ArrayType).items else param.type
        val isNumber = scalar is IntegerType || scalar is NumberType
        val flagName = kebabCase(param.name)
        val default = param.type?.default

        val parts = mutableListOf("""name: "${param.name}"""")
        if (flagName in RESERVED_FLAGS) parts += """flag: "api-$flagName""""
        if (isNumber) parts += """type: "integer""""
        if (scalar is BooleanType) parts += """type: "boolean""""
        if (multiple) parts += "multiple: true"
        if (param.required) parts += "required: true"
        if (isNumber && (default is IntegerInstance || default is NumberInstance)) parts += "default: ${default.value}"
        return parts
    }

    private fun queryLine(items: List<List<String>>): String {
        val rendered = items.map { "{ ${it.joinToString(", ")} }" }
        val oneLine = "  query: [${rendered.joinToString(", ")}],"
        val alwaysBreak = items.size > 1 && items.all { it.size > 1 }
        if (!alwaysBreak && oneLine.length <= 100) return oneLine
        return """
            |  query: [
            ${rendered.joinToString("\n") { "|    $it," }}
            |  ],
            """.trimMargin()
    }

    private fun noFile() = TemplateFile(relativePath = "not-generated", content = "")

    private fun Resource.parent(): Resource? = eContainer() as? Resource

    private fun Resource.method(name: String): Method? =
        methods.firstOrNull { it.methodName == name }

    // 'categories' -> 'Categories', 'tax-categories' -> 'Tax Categories'
    private fun displayName(name: String): String =
        DISPLAY_NAMES[name] ?: name.split("-").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    // 'withTotal' -> 'with-total'
    private fun kebabCase(s: String): String = s.replace(Regex("[A-Z]")) { "-" + it.value.lowercase() }

    companion object {
        const val HEADER =
            "// Code generated by @commercetools/cli-codegen from the commercetools API spec. DO NOT EDIT."

        private const val PROJECT = "/{projectKey}"
        private const val BY_ID = "/{ID}"

        // A plain path segment, e.g. /categories
        private val STATIC_SEGMENT = Regex("^/[a-z][a-z-]*$")

        // A name={value} segment, e.g. /key={key} or /order-number={orderNumber}
        private val ASSIGNED_SEGMENT = Regex("^/([a-z][a-z-]*)=\\{[A-Za-z]+}$")

        private val COLLECTION_VERBS = mapOf("get" to "list", "post" to "create")
        private val ITEM_VERBS = mapOf("get" to "get", "post" to "update", "delete" to "delete")

        // Queries parameters the CLI's factories already add themselves and don't need to be generated
        private val HANDLED_BY_FACTORY = mapOf(
            "list" to listOf("limit", "offset", "where", "sort"),
            "delete" to listOf("version"),
        )

        /** Flags every command already has; a query parameter with this name becomes --api-<name> */
        private val RESERVED_FLAGS = setOf("debug", "help")

        /* Resources which are skipped here:
         - `graphql`, `login` and `me` aren't offered by the CLI (`me` needs a customer token)
         - `custom-objects` is addressed by /{container}/{key} and needs its own rule (not handled yet)
         */
        private val NOT_GENERATED = setOf("custom-objects", "me", "graphql", "login")

        private val DISPLAY_NAMES = mapOf(
            "api-clients" to "API Clients",
            "inventory" to "Inventory Entries",
            "mcp-servers" to "MCP Servers",
            "product-tailoring" to "Product Tailorings",
        )
    }
}
