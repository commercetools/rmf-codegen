package io.vrap.codegen.languages.cli

import io.vrap.rmf.codegen.CodeGeneratorConfig
import io.vrap.rmf.codegen.di.RamlApiProvider
import io.vrap.rmf.codegen.di.RamlGeneratorComponent
import io.vrap.rmf.codegen.di.RamlGeneratorModule
import org.junit.jupiter.api.Assertions.assertEquals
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
