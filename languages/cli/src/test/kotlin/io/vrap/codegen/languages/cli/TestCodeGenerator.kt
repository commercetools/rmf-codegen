package io.vrap.codegen.languages.cli

import io.vrap.rmf.codegen.CodeGeneratorConfig
import io.vrap.rmf.codegen.di.RamlApiProvider
import io.vrap.rmf.codegen.di.RamlGeneratorComponent
import io.vrap.rmf.codegen.di.RamlGeneratorModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class TestCodeGenerator {

    /* Generates the categories commands from a small RAML file (src/test/resources/categories-api.raml) and checks that each file is the
    same as the one in the CLI repo (copied to src/test/resources/expected/categories/)
     */
    @Test
    fun generatesCategoriesCommands(@TempDir outputFolder: Path) {
        val outputFolder = generate(Paths.get("src/test/resources/categories-api.raml"), outputFolder)

        for (verb in listOf("list", "get", "create", "update", "delete")) {
            val expected = Paths.get("src/test/resources/expected/categories/$verb.ts").toFile().readText()
            val actual = outputFolder.resolve("categories/$verb.ts").toFile().readText()
            assertEquals(expected, actual, "categories/$verb.ts")
        }
    }

    /* Generates scoped resources from a small RAML file (src/test/resources/scoped-api.raml) and checks that
    - exactly these files are generated (in-store/products must not get any, its collection URL has no methods)
    - each file is the same as the one in the CLI repo (copied to src/test/resources/expected/in-store/carts/,
      src/test/resources/expected/as-associate/business-units/ and src/test/resources/expected/as-associate/approval-rules/)
    It covers all three scopes: in-store, as-associate, and as-associate inside a business unit.
     */
    @Test
    fun generatesScopedCommands(@TempDir outputFolder: Path) {
        generate(Paths.get("src/test/resources/scoped-api.raml"), outputFolder)
        val expectedFiles = listOf(
            "in-store/carts/list.ts",
            "in-store/carts/get.ts",
            "in-store/carts/create.ts",
            "in-store/carts/update.ts",
            "in-store/carts/delete.ts",
            "as-associate/business-units/list.ts",
            "as-associate/business-units/get.ts",
            "as-associate/business-units/create.ts",
            "as-associate/business-units/update.ts",
            "as-associate/approval-rules/list.ts",
            "as-associate/approval-rules/get.ts",
            "as-associate/approval-rules/create.ts",
            "as-associate/approval-rules/update.ts",
        )

        assertEquals(expectedFiles.sorted(), generatedFiles(outputFolder), "generated files")

        for (file in expectedFiles) {
            val expected = Paths.get("src/test/resources/expected/$file").toFile().readText()
            val actual = outputFolder.resolve(file).toFile().readText()
            assertEquals(expected, actual, file)
        }
    }

    /* Generates actions from a small RAML file (src/test/resources/actions-api.raml) and checks that
    - exactly these files are generated: the image upload (non-JSON body) gets no action command, the collections only get
      their list.ts
    - each action file is the same as the one in the CLI repo (copied to src/test/resources/expected/)
    It covers actions on a collection, lookups (customer-id=), actions on one item by ID and key (targets), required and
    default query parameters, ACTION_NAMES, and actions in all scopes.
     */
    @Test
    fun generatesActionCommands(@TempDir outputFolder: Path) {
        generate(Paths.get("src/test/resources/actions-api.raml"), outputFolder)
        val actionFiles = listOf(
            "carts/replicate.ts",
            "carts/get-by-customer-id.ts",
            "carts/merge-anonymous.ts",
            "business-units/get-associate.ts",
            "products/list-product-selections.ts",
            "subscriptions/get-health.ts",
            "orders/import.ts",
            "shipping-methods/list-matching-cart.ts",
            "in-store/carts/replicate.ts",
            "in-store/business-units/get-associate.ts",
            "as-associate/carts/replicate.ts",
        )
        val listFiles = listOf(
            "carts", "business-units", "products", "subscriptions", "orders", "shipping-methods",
            "in-store/carts", "in-store/business-units", "as-associate/carts",
        ).map { "$it/list.ts" }

        assertEquals((actionFiles + listFiles).sorted(), generatedFiles(outputFolder), "generated files")

        for (file in actionFiles) {
            val expected = Paths.get("src/test/resources/expected/$file").toFile().readText()
            val actual = outputFolder.resolve(file).toFile().readText()
            assertEquals(expected, actual, file)
        }
    }

    /* Actions with the same name from the path (src/test/resources/same-name-actions-api.raml) get different file names:
    the one with fewer path parameters keeps the name, the others get a suffix for each difference: their last path parameter,
    -by-id for an action on one item next to ones on the collection, and the HTTP method. GET and POST on both the
    collection and one item give four different files (recalculate, recalculate-post, recalculate-by-id, recalculate-by-id-post).
    A lookup is named after its HTTP method (get-by-zone-code, update-by-zone-code).
     */
    @Test
    fun givesActionsWithTheSameNameDifferentFiles(@TempDir outputFolder: Path) {
        generate(Paths.get("src/test/resources/same-name-actions-api.raml"), outputFolder)
        assertEquals(
            listOf(
                "zones/get-by-zone-code.ts", "zones/list.ts",
                "zones/recalculate-by-id-post.ts", "zones/recalculate-by-id.ts", "zones/recalculate-post.ts", "zones/recalculate.ts",
                "zones/replicate-by-id.ts", "zones/replicate.ts", "zones/sync-by-sync-id.ts", "zones/sync.ts",
                "zones/types-by-zone-type.ts", "zones/types.ts", "zones/update-by-zone-code.ts",
            ),
            generatedFiles(outputFolder),
        )
        // the collection's replicate keeps its path, the item's one gets the --id target
        assertTrue(outputFolder.resolve("zones/replicate.ts").toFile().readText().contains("path: \"/zones/replicate\""))
        assertTrue(outputFolder.resolve("zones/replicate-by-id.ts").toFile().readText().contains("path: \"/zones/{id}/replicate\""))
    }

    /* An action addressed by key only shows key={key} in its description, and the target's description uses the singular
    of a name ending in -ies (src/test/resources/action-descriptions-api.raml).
     */
    @Test
    fun describesKeyOnlyActions(@TempDir outputFolder: Path) {
        generate(Paths.get("src/test/resources/action-descriptions-api.raml"), outputFolder)
        val expected = """
            |${CommandRenderer.HEADER}
            |import { makeSphereOperationCommand } from "../../../common/crud/operation.js";
            |export default makeSphereOperationCommand({
            |  description: "Rebuild (POST /categories/key={key}/rebuild)",
            |  method: "POST",
            |  targets: [
            |    { flag: "key", description: "Key of the Category", path: "/categories/key={key}/rebuild" },
            |  ],
            |  body: true,
            |});
            |""".trimMargin()
        assertEquals(expected, outputFolder.resolve("categories/rebuild.ts").toFile().readText())
    }

    /* The kinds of actions which actions-api.raml doesn't have (src/test/resources/more-actions-api.raml), see the comment
    at the top of the RAML file. Checks that exactly these files are generated (no actions for `me`, the scoped `me` and quotes,
    whose collection has no methods), and what each action file contains below its import line.
     */
    @Test
    fun generatesMoreKindsOfActions(@TempDir outputFolder: Path) {
        generate(Paths.get("src/test/resources/more-actions-api.raml"), outputFolder)
        val expected = mapOf(
            "orders/ship.ts" to """
                |  description: "Ship (POST /orders/{id}/ship)",
                |  method: "POST",
                |  targets: [
                |    { flag: "id", description: "ID of the Order", path: "/orders/{id}/ship" },
                |    {
                |      flag: "order-number",
                |      description: "Order number of the Order",
                |      path: "/orders/order-number={order-number}/ship",
                |    },
                |  ],
                |  body: true,
                """,
            "orders/lock.ts" to """
                |  description: "Lock (DELETE /orders/{id}/lock)",
                |  method: "DELETE",
                |  targets: [{ flag: "id", description: "ID of the Order", path: "/orders/{id}/lock" }],
                """,
            "orders/lock-put.ts" to """
                |  description: "Lock put (PUT /orders/{id}/lock)",
                |  method: "PUT",
                |  targets: [{ flag: "id", description: "ID of the Order", path: "/orders/{id}/lock" }],
                |  body: true,
                """,
            "orders/put-by-tracking-id.ts" to """
                |  description: "Put by tracking id (PUT /orders/tracking-id={tracking-id})",
                |  method: "PUT",
                |  path: "/orders/tracking-id={tracking-id}",
                |  params: [{ flag: "tracking-id", description: "Tracking ID" }],
                |  body: true,
                """,
            "orders/delete-by-tracking-id.ts" to """
                |  description: "Delete by tracking id (DELETE /orders/tracking-id={tracking-id})",
                |  method: "DELETE",
                |  path: "/orders/tracking-id={tracking-id}",
                |  params: [{ flag: "tracking-id", description: "Tracking ID" }],
                """,
            "orders/get-by-id.ts" to """
                |  description: "Get by id (GET /orders/{id}/{line-item-id})",
                |  method: "GET",
                |  params: [{ flag: "line-item-id", description: "Line item ID" }],
                |  targets: [{ flag: "id", description: "ID of the Order", path: "/orders/{id}/{line-item-id}" }],
                """,
            "orders/recalculate.ts" to """
                |  description: "Recalculate (POST /orders/recalculate)",
                |  method: "POST",
                |  path: "/orders/recalculate",
                |  query: [{ name: "debug", flag: "api-debug", type: "boolean" }],
                """,
            "as-associate/orders/create-from-quote.ts" to """
                |  description: "Create from quote (POST /as-associate/{associate-id}/orders/quotes)",
                |  method: "POST",
                |  path: "/as-associate/{associate-id}/orders/quotes",
                |  params: [{ flag: "associate-id", description: "ID of the Associate" }],
                |  body: true,
                """,
        )
        val listFiles = listOf("orders/list.ts", "as-associate/orders/list.ts")

        assertEquals((expected.keys + listFiles).sorted(), generatedFiles(outputFolder), "generated files")

        for ((file, config) in expected) {
            val actual = outputFolder.resolve(file).toFile().readLines().drop(3).dropLast(1).joinToString("\n")
            assertEquals(config.trimMargin(), actual, file)
        }
    }

    // Nested resources (src/test/resources/nested-api.raml); orders/edits must match the CLI repo (expected/orders/edits/)
    @Test
    fun generatesNestedCommands(@TempDir outputFolder: Path) {
        generate(Paths.get("src/test/resources/nested-api.raml"), outputFolder)
        val cliFiles = listOf("list", "get", "create", "update", "delete", "apply").map { "orders/edits/$it.ts" }
        val otherFiles = listOf(
            "orders/list.ts",
            "orders/import.ts",
            "orders/edits/previews/list.ts",
            "orders/edits/previews/get.ts",
            "payments/list.ts",
            "payments/sessions.ts",
            "payments/sessions-by-key.ts",
            "payments/sessions-confirm.ts",
            "in-store/orders/list.ts",
            "in-store/orders/edits/list.ts",
            "in-store/orders/edits/get.ts",
            "in-store/orders/edits/apply.ts",
        )

        assertEquals((cliFiles + otherFiles).sorted(), generatedFiles(outputFolder), "generated files")

        for (file in cliFiles) {
            val expected = Paths.get("src/test/resources/expected/$file").toFile().readText()
            val actual = outputFolder.resolve(file).toFile().readText()
            assertEquals(expected, actual, file)
        }

        val expected = mapOf(
            "orders/edits/previews/get.ts" to """
                |import { makeSphereGetCommand } from "../../../../../common/crud/get.js";
                |export default makeSphereGetCommand({
                |  endpoint: "orders/edits/previews",
                |  displayName: "Order Edit Previews",
                |});
                """,
            "in-store/orders/edits/get.ts" to """
                |import { makeSphereGetCommand } from "../../../../../common/crud/get.js";
                |export default makeSphereGetCommand({
                |  endpoint: "orders/edits",
                |  displayName: "Order Edits",
                |  scope: {
                |    path: "in-store/key={store-key}",
                |    params: [{ flag: "store-key", description: "Key of the Store" }],
                |  },
                |});
                """,
            "in-store/orders/edits/apply.ts" to """
                |import { makeSphereOperationCommand } from "../../../../../common/crud/operation.js";
                |export default makeSphereOperationCommand({
                |  description: "Apply (POST /in-store/key={store-key}/orders/edits/{id}/apply)",
                |  method: "POST",
                |  params: [{ flag: "store-key", description: "Key of the Store" }],
                |  targets: [
                |    {
                |      flag: "id",
                |      description: "ID of the Order Edit",
                |      path: "/in-store/key={store-key}/orders/edits/{id}/apply",
                |    },
                |    {
                |      flag: "key",
                |      description: "Key of the Order Edit",
                |      path: "/in-store/key={store-key}/orders/edits/key={key}/apply",
                |    },
                |  ],
                |});
                """,
            "payments/sessions-confirm.ts" to """
                |import { makeSphereOperationCommand } from "../../../common/crud/operation.js";
                |export default makeSphereOperationCommand({
                |  description: "Sessions confirm (POST /payments/sessions/key={key}/confirm)",
                |  method: "POST",
                |  path: "/payments/sessions/key={key}/confirm",
                |  params: [{ flag: "key", description: "Key" }],
                |});
                """,
        )
        for ((file, content) in expected) {
            val actual = outputFolder.resolve(file).toFile().readLines().drop(1).joinToString("\n")
            assertEquals(content.trimMargin(), actual, file)
        }
    }

    // GET /orders/{ID}/edits would be orders/edits.ts next to the nested orders/edits/ folder
    @Test
    fun failsWhenAnActionHasTheNameOfANestedResource() {
        val error = assertThrows(IllegalStateException::class.java) { renderAll("src/test/resources/nested-clash-api.raml") }
        assertTrue(error.message!!.contains("Action \"edits\" on orders clashes"), error.message)
    }

    // HEAD is skipped, any other method without a CRUD verb (PUT /orders/edits) stops the generation
    @Test
    fun failsOnAMethodWithoutACommand() {
        val error = assertThrows(IllegalStateException::class.java) { renderAll("src/test/resources/unsupported-method-api.raml") }
        assertTrue(error.message!!.contains("Unsupported method PUT on /{projectKey}/orders/edits"), error.message)
    }

    // An action named like a CRUD command (POST /zones/list, src/test/resources/action-clashes-crud-api.raml) stops the generation
    @Test
    fun failsWhenAnActionHasTheNameOfACrudCommand() {
        val error = assertThrows(IllegalStateException::class.java) { renderAll("src/test/resources/action-clashes-crud-api.raml") }
        assertTrue(error.message!!.contains("Action \"list\" on zones clashes"), error.message)
    }

    // A path segment no action name can be made from ({name}.json, src/test/resources/unsupported-segment-api.raml) stops the generation
    @Test
    fun failsOnAnUnsupportedPathSegment() {
        val error = assertThrows(IllegalStateException::class.java) { renderAll("src/test/resources/unsupported-segment-api.raml") }
        assertTrue(error.message!!.contains("Unsupported path segment \"{name}.json\""), error.message)
    }

    /* Two actions which end up with the same file name (src/test/resources/duplicate-action-api.raml: one renamed by
    ACTION_NAMES, one named so by its path) stop the generation, like two CRUD commands do.
     */
    @Test
    fun failsWhenTwoActionsGenerateTheSameFile() {
        val error = assertThrows(IllegalStateException::class.java) { renderAll("src/test/resources/duplicate-action-api.raml") }
        assertTrue(error.message!!.contains("customers/get-search-indexing-status.ts"), error.message)
    }

    /* Two methods that would write the same file (src/test/resources/duplicate-api.raml has `carts` in both as-associate
    scopes) must stop the generation instead of the second file silently replacing the first.
    The renderer is called directly: the framework (CoreCodeGenerator) catches errors during generation and only logs them.
     */
    @Test
    fun failsWhenTwoMethodsGenerateTheSameFile() {
        val api = RamlApiProvider(Paths.get("src/test/resources/duplicate-api.raml")).api
        val renderer = CommandRenderer()
        val methods = api.allContainedResources.flatMap { it.methods }

        val error = assertThrows(IllegalStateException::class.java) {
            methods.forEach { renderer.render(it) }
        }
        assertTrue(error.message!!.contains("as-associate/carts/list.ts"), error.message)
    }

    /* Generates from the real commercetools API spec, to look at the output manually
    Runs only when TEST_RAML_FILE is set (e.g. to .../commercetools-api-reference/api-specs/api/api.raml)
     */
    @Test
    fun generatesFromRealSpec() {
        val spec = System.getenv("TEST_RAML_FILE") ?: return
        val outputFolder = Files.createTempDirectory("cli-codegen")   // a new folder every run
        generate(Paths.get(spec), outputFolder)
        println("Generated files are in $outputFolder")
    }

    // Calls the renderer directly for every method: the framework (CoreCodeGenerator) catches errors and only logs them
    private fun renderAll(spec: String) {
        val api = RamlApiProvider(Paths.get(spec)).api
        val renderer = CommandRenderer()
        api.allContainedResources.flatMap { it.methods }.forEach { renderer.render(it) }
    }

    private fun generatedFiles(outputFolder: Path): List<String> =
        outputFolder.toFile().walk()
            .filter { it.isFile }
            .map { it.relativeTo(outputFolder.toFile()).invariantSeparatorsPath }
            .sorted()
            .toList()

    private fun generate(spec: Path, outputFolder: Path): Path {
        val config = CodeGeneratorConfig(basePackageName = "", outputFolder = outputFolder)
        val module = RamlGeneratorModule(RamlApiProvider(spec), config, CliBaseTypes)
        RamlGeneratorComponent(module, CliModule).generateFiles()
        return outputFolder
    }
}
