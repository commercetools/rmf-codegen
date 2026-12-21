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

        val generatedFiles = outputFolder.toFile().walk()
            .filter { it.isFile }
            .map { it.relativeTo(outputFolder.toFile()).invariantSeparatorsPath }
            .toList()
        assertEquals(expectedFiles.sorted(), generatedFiles.sorted(), "generated files")

        for (file in expectedFiles) {
            val expected = Paths.get("src/test/resources/expected/$file").toFile().readText()
            val actual = outputFolder.resolve(file).toFile().readText()
            assertEquals(expected, actual, file)
        }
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

    private fun generate(spec: Path, outputFolder: Path): Path {
        val config = CodeGeneratorConfig(basePackageName = "", outputFolder = outputFolder)
        val module = RamlGeneratorModule(RamlApiProvider(spec), config, CliBaseTypes)
        RamlGeneratorComponent(module, CliModule).generateFiles()
        return outputFolder
    }
}
