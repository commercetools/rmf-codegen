package io.vrap.codegen.languages.cli

import io.vrap.codegen.languages.extensions.isPatternProperty
import io.vrap.codegen.languages.extensions.resource
import io.vrap.rmf.codegen.io.TemplateFile
import io.vrap.rmf.codegen.rendering.MethodRenderer
import io.vrap.rmf.raml.model.resources.Method
import io.vrap.rmf.raml.model.resources.Resource
import io.vrap.rmf.raml.model.types.ArrayType
import io.vrap.rmf.raml.model.types.BooleanType
import io.vrap.rmf.raml.model.types.FileType
import io.vrap.rmf.raml.model.types.IntegerInstance
import io.vrap.rmf.raml.model.types.IntegerType
import io.vrap.rmf.raml.model.types.NumberInstance
import io.vrap.rmf.raml.model.types.NumberType
import io.vrap.rmf.raml.model.types.QueryParameter
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/* One CLI command file per API method, for the `sphere` topic:
 - CRUD: a collection and its {ID} / key= URLs give list/get/create/update/delete
 - Scoped collections (in-store, as-associate) get the same commands in a folder of their own, plus a `scope` block
 - Actions: any other method below a collection gets an operation command
 - Nested collections (/orders/edits) get their commands in a sub-folder
 - Container-keyed collections (custom-objects) get fixed commands for /{container} and /{container}/{key}
 Not handled yet: the project endpoint.
 */
class CommandRenderer : MethodRenderer {

    private val generatedPaths: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val actionsByCollection = ConcurrentHashMap<Resource, List<Action>>()

    private val collections = ConcurrentHashMap<Resource, Optional<Resource>>()

    override fun render(type: Method): TemplateFile {
        val resource = type.resource()
        val collection = collectionOf(resource) ?: return actionCommand(type) ?: noFile()
        // The five CRUD commands belong to a collection, so a collection URL without any methods gets no commands, including for its {ID} URL
        // Example /in-store/key={storeKey}/product-projections has no methods, only a GET on
        // /{ID} below it, and the CLI has no in-store/product-projections commands.
        if (!isGenerated(collection)) return noFile()
        val scope = scopeOf(collection)
        val name = nameOf(collection)

        if (type.methodName in IGNORED_METHODS) return noFile()
        val verb = verbOf(type.methodName, isItem = resource != collection)
            ?: error("Unsupported method ${type.methodName.uppercase()} on ${resource.fullUri.template}")
        val identifier = identifierOf(collection)

        // The key= (or order-number=, ...) method has no file of its own, it adds `--key` (or `--order-number`, ...) to the {ID} command
        if (resource == identifier?.resource) return noFile()

        val identifierMethod = if (resource == collection) null else identifier?.resource?.method(type.methodName)
        return crudCommand(
            name = name,
            verb = verb,
            identifier = if (identifierMethod != null) identifier?.name else null,
            scope = scope?.let { it to scopeResourceOf(collection) },
            queryParameters = type.queryParameters + (identifierMethod?.queryParameters ?: emptyList()),
        )
    }

    private fun crudCommand(
        name: String,
        verb: String,
        identifier: String?,
        scope: Pair<Scope, Resource>?,
        queryParameters: List<QueryParameter>,
    ): TemplateFile {
        val unversioned = verb == "delete" && queryParameters.none { it.name == "version" }
        val config = Obj(
            "endpoint" to Str(name),
            "displayName" to Str(displayName(name)),
            "supportsKey" to if (identifier == "key") Raw("true") else null,
            "alternateIdentifier" to if (identifier != null && identifier != "key")
                Obj("flag" to Str(identifier), "label" to Str(identifier.replace("-", " "))) else null,
            "scope" to scope?.let { scopeBlock(it.second) },
            "unversioned" to if (unversioned) Raw("true") else null,
            "query" to queryItems(queryParameters, HANDLED_BY_FACTORY[verb] ?: emptyList()),
        )
        val relativePath = (scope?.let { "${it.first.topic}/" } ?: "") + "$name/$verb.ts"
        return commandFile(relativePath, "makeSphere${verb.replaceFirstChar { it.uppercase() }}Command", "common/crud/$verb.js", config)
    }

    private fun scopeBlock(scopeResource: Resource): Obj = Obj(
        "path" to Str(toTemplate(scopeResource.fullUri.template).removePrefix("/")),
        "params" to Arr(scopeParams(scopeResource).map { pathParam(it) }),
    )

    private fun commandFile(relativePath: String, factory: String, module: String, config: Obj): TemplateFile {
        check(generatedPaths.add(relativePath)) { "Two API methods generate the same CLI command file: $relativePath" }
        val toSrc = "../".repeat(relativePath.split("/").size + 1)
        val content = """
            |$HEADER
            |import { $factory } from "$toSrc$module";
            |export default $factory({
            |${CommandConfig.render(config)}
            |});
            """.trimMargin() + "\n"
        return TemplateFile(relativePath = relativePath, content = content)
    }

    private data class Scope(val topic: String, val path: String)

    private fun scopeOf(collection: Resource): Scope? =
        SCOPES.firstOrNull { it.path == scopeResourceOf(collection).fullUri.template }

    private fun isGenerated(collection: Resource): Boolean =
        collection.methods.isNotEmpty() &&
            nameOf(collection) !in (if (scopeOf(collection) == null) NOT_GENERATED else NOT_GENERATED_IN_SCOPES) &&
            (parentCollectionOf(collection)?.let { isGenerated(it) } ?: true)

    private fun nameOf(collection: Resource): String {
        val segment = collection.relativeUri.template.removePrefix("/")
        return parentCollectionOf(collection)?.let { "${nameOf(it)}/$segment" } ?: segment
    }

    private fun parentCollectionOf(collection: Resource): Resource? =
        collection.parent()?.takeIf { collectionOf(it) == it }

    private fun scopeResourceOf(collection: Resource): Resource =
        parentCollectionOf(collection)?.let { scopeResourceOf(it) } ?: collection.parent()!!

    // Not computeIfAbsent: findCollection calls collectionOf recursively, which ConcurrentHashMap doesn't allow
    private fun collectionOf(resource: Resource): Resource? {
        collections[resource]?.let { return it.orElse(null) }
        return findCollection(resource).also { collections[resource] = Optional.ofNullable(it) }
    }

    private fun findCollection(resource: Resource): Resource? {
        val parent = resource.parent() ?: return null
        val parentIsProjectOrScope = parent.fullUri.template == PROJECT || SCOPES.any { it.path == parent.fullUri.template }
        if (parentIsProjectOrScope && STATIC_SEGMENT.matches(resource.relativeUri.template)) {
            return resource
        }
        val parentIsCollection = collectionOf(parent) == parent
        if (parentIsCollection && isNestedCollection(resource)) return resource
        val isItem = resource.relativeUri.template == BY_ID || resource == identifierOf(parent)?.resource
        return if (parentIsCollection && isItem) parent else null
    }

    // Without an {ID} URL with a GET, its URLs stay actions of the parent (payments/sessions)
    private fun isNestedCollection(resource: Resource): Boolean =
        STATIC_SEGMENT.matches(resource.relativeUri.template) &&
            (resource.method("get") != null || resource.method("post") != null) &&
            resource.resources.any { it.relativeUri.template == BY_ID && it.method("get") != null }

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

    private fun verbOf(httpMethod: String, isItem: Boolean): String? =
        if (isItem) ITEM_VERBS[httpMethod] else COLLECTION_VERBS[httpMethod]

    // Actions

    /* One action command. A command can stand for several methods: GET /products/{ID}/product-selections and
     GET /products/key={key}/product-selections are one command with --id and --key (its `targets`).
     The file is written when render is called for the first of these methods, for the others nothing is written. */
    private class Action(
        var name: String,
        val httpMethod: String,
        val params: List<String>,
        val onItem: Boolean,
        val targets: MutableList<ActionTarget>,
    ) {
        val method: Method get() = targets.first().method
    }

    private data class ActionTarget(val selector: String?, val selectorParam: String?, val path: String, val method: Method)

    private fun actionCommand(method: Method): TemplateFile? {
        val collection = topCollectionOf(method.resource()) ?: return null
        if (!isGenerated(collection)) return null
        val action = actionsByCollection.computeIfAbsent(collection) { findActions(it) }
            .firstOrNull { it.method == method } ?: return null

        val scopeResource = scopeResourceOf(collection)
        val thing = singular(displayName(nameOf(collection)))
        val items = action.targets.filter { it.selector != null }.sortedBy { if (it.selector == "id") 0 else 1 }
        val targets = items.map {
            val label = when (it.selector) { "id" -> "ID"; "key" -> "Key"; else -> humanize(it.selector!!) }
            Obj(
                "flag" to Str(it.selector!!),
                "description" to Str("$label of the $thing"),
                "path" to Str(toTemplate(it.path, mapOf(it.selectorParam!! to it.selector))),
            )
        }
        val first = items.firstOrNull() ?: action.targets.first()
        val firstPath = toTemplate(first.path, first.selectorParam?.let { mapOf(it to first.selector!!) } ?: emptyMap())
        val params = scopeParams(scopeResource) + action.params
        val config = Obj(
            "description" to Str("${action.name.replace("-", " ").replaceFirstChar { it.uppercase() }} (${action.httpMethod} $firstPath)"),
            "method" to Str(action.httpMethod),
            "path" to if (items.isEmpty()) Str(firstPath) else null,
            "params" to if (params.isNotEmpty()) Arr(params.map { pathParam(it) }) else null,
            "targets" to if (targets.isNotEmpty()) Arr(targets) else null,
            "query" to queryItems(method.queryParameters, emptyList()),
            "body" to if (hasJsonBody(method)) Raw("true") else null,
        )
        val relativePath = (scopeOf(collection)?.let { "${it.topic}/" } ?: "") + "${nameOf(collection)}/${action.name}.ts"
        return commandFile(relativePath, "makeSphereOperationCommand", "common/crud/operation.js", config)
    }

    private fun topCollectionOf(resource: Resource): Resource? =
        generateSequence(resource.parent()) { it.parent() }.firstOrNull { collectionOf(it) == it }

    /* Named after the static segments of the path (/customers/email-token -> email-token), or <verb>-by-<lookup> for a
     URL without one (GET /carts/customer-id={customerId} -> get-by-customer-id). ACTION_NAMES overrides unclear names. */
    private fun findActions(collection: Resource): List<Action> {
        val collectionPath = collection.fullUri.template
        // Depth-first in spec order, so the first method of a group is the first URL in the spec
        val ordered = mutableListOf<Resource>()
        fun visit(r: Resource) { ordered += r; r.resources.forEach { visit(it) } }
        collection.resources.forEach { visit(it) }

        val identifier = identifierOf(collection)?.name
        val nested = collection.resources.filter { isNestedCollection(it) }.map { it.relativeUri.template.removePrefix("/") }.toSet()
        val groups = LinkedHashMap<String, Action>()

        for (resource in ordered) {
            val path = resource.fullUri.template
            val segments = path.removePrefix("$collectionPath/").split("/")
            if (segments.first() in nested) continue

            val first = segments.first()
            val byId = PATH_VARIABLE.matchEntire(first)
            val assigned = ASSIGNED_VARIABLE.matchEntire(first)
            val (selector, selectorParam) = when {
                byId != null -> "id" to byId.groupValues[1]
                assigned != null && (assigned.groupValues[1] == "key" || assigned.groupValues[1] == identifier) ->
                    assigned.groupValues[1] to assigned.groupValues[2]
                else -> null to null
            }
            val rest = if (selector == null) segments else segments.drop(1)
            if (selector != null && rest.isEmpty()) continue   // the item itself, handled by the CRUD commands

            val nameParts = mutableListOf<String>()
            val params = mutableListOf<String>()
            var lookup: String? = null
            for (segment in rest) {
                val variable = PATH_VARIABLE.matchEntire(segment)
                val assignedVariable = ASSIGNED_VARIABLE.matchEntire(segment)
                when {
                    STATIC_NAME.matches(segment) -> nameParts += segment
                    variable != null -> params += variable.groupValues[1]
                    assignedVariable != null -> {
                        params += assignedVariable.groupValues[2]
                        if (lookup == null) lookup = assignedVariable.groupValues[1]
                    }
                    else -> error("Unsupported path segment \"$segment\" in $path")
                }
            }
            for (httpMethod in ACTION_METHODS) {
                val method = resource.method(httpMethod) ?: continue
                if (!hasJsonOrNoBody(method)) continue
                val name = if (nameParts.isNotEmpty()) nameParts.joinToString("-")
                else "${ITEM_VERBS[httpMethod] ?: httpMethod}-by-${lookup ?: "id"}"
                val target = ActionTarget(selector, selectorParam, path, method)
                groups.getOrPut("$httpMethod|$name|${params.joinToString(",")}|${selector != null}") {
                    Action(name, httpMethod.uppercase(), params, onItem = selector != null, mutableListOf())
                }.targets += target
            }
        }

        val actions = disambiguate(groups.values.toList())
        val scopePath = scopeResourceOf(collection).fullUri.template
        for (action in actions) {
            val override = action.targets.firstNotNullOfOrNull { ACTION_NAMES["${action.httpMethod} ${it.path.removePrefix(scopePath)}"] }
            action.name = override ?: action.name
            check(action.name !in CRUD_VERBS && action.name !in nested) {
                "Action \"${action.name}\" on ${nameOf(collection)} clashes with a CRUD verb or nested resource"
            }
        }
        return actions
    }

    /* The action with the fewest path parameters keeps the name (then the one on the collection, then by HTTP method).
     The others get one suffix per difference, not only the first one: otherwise POST on the collection and POST on an
     item would both become recalculate-post. */
    private fun disambiguate(actions: List<Action>): List<Action> {
        for (group in actions.groupBy { it.name }.values.filter { it.size > 1 }) {
            val sorted = group.sortedWith(compareBy<Action> { it.params.size }.thenBy { it.onItem }.thenBy { it.httpMethod })
            val kept = sorted.first()
            val hasCollectionAction = group.any { !it.onItem }
            for (action in sorted.drop(1)) {
                val suffixes = listOfNotNull(
                    if (action.params != kept.params) "by-${kebabCase(action.params.last())}" else null,
                    if (action.onItem && hasCollectionAction)
                        "by-${action.targets.mapNotNull { it.selector }.minBy { if (it == "id") 0 else 1 }}" else null,
                    if (action.httpMethod != kept.httpMethod) action.httpMethod.lowercase() else null,
                )
                action.name = (listOf(action.name) + suffixes).joinToString("-")
            }
        }
        return actions
    }

    private fun hasJsonOrNoBody(method: Method): Boolean =
        method.bodies.isEmpty() || method.bodies.any { it.contentType == JSON && it.type !is FileType }

    private fun hasJsonBody(method: Method): Boolean =
        method.bodies.any { it.contentType == JSON && it.type != null && it.type !is FileType }

    private fun scopeParams(scopeResource: Resource): List<String> =
        scopeResource.fullUri.variables.filter { it != "projectKey" }

    private fun pathParam(name: String): Obj =
        Obj("flag" to Str(kebabCase(name)), "description" to Str(PATH_PARAM_DESCRIPTIONS[name] ?: humanize(name)))

    private fun toTemplate(path: String, renames: Map<String, String> = emptyMap()): String =
        path.removePrefix(PROJECT).replace(URI_VARIABLE) { "{${renames[it.groupValues[1]] ?: kebabCase(it.groupValues[1])}}" }

    private fun queryItems(parameters: List<QueryParameter>, handledByFactory: List<String>): Arr? {
        val normal = parameters
            .filterNot { it.isPatternProperty() || it.name in handledByFactory }
            .distinctBy { it.name }
            .map { queryItem(it) }
        val hasPredicateVar = parameters.any { it.isPatternProperty() }
        val items = normal + if (hasPredicateVar) listOf(Obj("name" to Str("var"), "type" to Str("var"))) else emptyList()
        return if (items.isEmpty()) null else Arr(items)
    }

    private fun queryItem(param: QueryParameter): Obj {
        val multiple = param.type is ArrayType
        val scalar = if (multiple) (param.type as ArrayType).items else param.type
        val isNumber = scalar is IntegerType || scalar is NumberType
        val flagName = kebabCase(param.name)
        val default = param.type?.default
        return Obj(
            "name" to Str(param.name),
            "flag" to if (flagName in RESERVED_FLAGS) Str("api-$flagName") else null,
            "type" to when {
                isNumber -> Str("integer")
                scalar is BooleanType -> Str("boolean")
                else -> null
            },
            "multiple" to if (multiple) Raw("true") else null,
            "required" to if (param.required) Raw("true") else null,
            "default" to if (isNumber && (default is IntegerInstance || default is NumberInstance)) Raw("${default.value}") else null,
        )
    }

    private fun noFile() = TemplateFile(relativePath = "not-generated", content = "")

    private fun Resource.parent(): Resource? = eContainer() as? Resource

    private fun Resource.method(name: String): Method? =
        methods.firstOrNull { it.methodName == name }

    // 'orders/edits/previews' -> 'Order Edit Previews'
    private fun displayName(name: String): String {
        DISPLAY_NAMES[name]?.let { return it }
        val title = name.substringAfterLast("/").split("-").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        return if ("/" in name) "${singular(displayName(name.substringBeforeLast("/")))} $title" else title
    }

    private fun singular(name: String): String =
        if (name.endsWith("ies")) name.dropLast(3) + "y" else name.removeSuffix("s")

    private fun kebabCase(s: String): String =
        s.replace(Regex("ID$"), "Id").replace(Regex("[A-Z]")) { "-" + it.value.lowercase() }.removePrefix("-")

    private fun humanize(s: String): String =
        kebabCase(s).split("-").joinToString(" ") { if (it == "id") "ID" else it }.replaceFirstChar { it.uppercase() }

    companion object {
        const val HEADER =
            "// Code generated by @commercetools/cli-codegen from the commercetools API spec. DO NOT EDIT."

        private const val PROJECT = "/{projectKey}"
        private const val BY_ID = "/{ID}"
        private const val JSON = "application/json"

        private val STATIC_SEGMENT = Regex("^/[a-z][a-z-]*$")
        private val ASSIGNED_SEGMENT = Regex("^/([a-z][a-z-]*)=\\{[A-Za-z]+}$")
        private val STATIC_NAME = Regex("^[a-z][a-z-]*$")
        private val PATH_VARIABLE = Regex("^\\{([A-Za-z]+)}$")
        private val ASSIGNED_VARIABLE = Regex("^([a-z][a-z-]*)=\\{([A-Za-z]+)}$")

        private val COLLECTION_VERBS = mapOf("get" to "list", "post" to "create")
        private val ITEM_VERBS = mapOf("get" to "get", "post" to "update", "delete" to "delete")
        private val CRUD_VERBS = setOf("list", "get", "create", "update", "delete")
        private val ACTION_METHODS = listOf("get", "post", "put", "delete")
        private val IGNORED_METHODS = setOf("head")

        private val HANDLED_BY_FACTORY = mapOf(
            "list" to listOf("limit", "offset", "where", "sort"),
            "delete" to listOf("version"),
        )

        private val RESERVED_FLAGS = setOf("debug", "help")

        /* Resources which are skipped here:
         - `graphql`, `login` and `me` aren't offered by the CLI (`me` needs a customer token)
         - `custom-objects` is addressed by /{container}/{key} and needs its own rule (not handled yet)
         */
        private val NOT_GENERATED = setOf("custom-objects", "me", "graphql", "login")

        // `me` endpoints need a customer token, the CLI signs in with API client credentials
        private val NOT_GENERATED_IN_SCOPES = setOf("me", "login")

        private val SCOPES = listOf(
            Scope(topic = "in-store", path = "/{projectKey}/in-store/key={storeKey}"),
            Scope(topic = "as-associate", path = "/{projectKey}/as-associate/{associateId}"),
            Scope(topic = "as-associate", path = "/{projectKey}/as-associate/{associateId}/in-business-unit/key={businessUnitKey}"),
        )

        private val PATH_PARAM_DESCRIPTIONS = mapOf(
            "storeKey" to "Key of the Store",
            "associateId" to "ID of the Associate",
            "businessUnitKey" to "Key of the Business Unit",
        )

        private val DISPLAY_NAMES = mapOf(
            "api-clients" to "API Clients",
            "inventory" to "Inventory Entries",
            "mcp-servers" to "MCP Servers",
            "product-tailoring" to "Product Tailorings",
        )

        // Keyed by '<METHOD> <path below the project or scope>', so one entry also covers the scoped action
        private val ACTION_NAMES = mapOf(
            "POST /orders/quotes" to "create-from-quote",
            "POST /carts/customer-id={customerId}/merge" to "merge-anonymous",
            "GET /business-units/{businessUnitId}/associates/{associateId}" to "get-associate",
            "POST /customers/password" to "change-password",
            "POST /customers/password-token" to "create-password-token",
            "POST /customers/password/reset" to "reset-password",
            "POST /customers/email-token" to "create-email-token",
            "POST /customers/email/confirm" to "verify-email",
            "GET /mcp-servers/types" to "list-types",
            "GET /mcp-servers/types/{mcpServerType}" to "get-type",
            "GET /products/{ID}/product-selections" to "list-product-selections",
            "GET /product-selections/{ID}/products" to "list-products",
            "GET /product-projections/{ID}/variant-attributes" to "get-variant-attributes",
            "GET /customers/search/indexing-status" to "get-search-indexing-status",
            "GET /business-units/search/indexing-status" to "get-search-indexing-status",
            "GET /subscriptions/{ID}/health" to "get-health",
            "GET /shipping-methods/matching-cart" to "list-matching-cart",
            "GET /shipping-methods/matching-cart-location" to "list-matching-cart-location",
            "GET /shipping-methods/matching-location" to "list-matching-location",
            "GET /shipping-methods/matching-orderedit" to "list-matching-orderedit",
            "POST /product-discounts/matching" to "match",
            "POST /variants/bulk" to "bulk-update",
        )
    }
}
