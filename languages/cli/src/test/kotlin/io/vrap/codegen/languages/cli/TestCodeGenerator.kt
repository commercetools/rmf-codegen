package io.vrap.codegen.languages.cli

import io.vrap.rmf.codegen.CodeGeneratorConfig
import io.vrap.rmf.codegen.di.RamlApiProvider
import io.vrap.rmf.codegen.di.RamlGeneratorComponent
import io.vrap.rmf.codegen.di.RamlGeneratorModule
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Paths

class TestCodeGenerator {
    @Test
    fun generatesStubFile() {
        val apiPath = Paths.get(System.getenv("TEST_RAML_FILE") ?: "../../api-spec/api.raml")
        val outputFolder = Paths.get(System.getenv("OUTPUT_FOLDER") ?: "build/gensrc/cli")
        outputFolder.toFile().deleteRecursively()

        val config = CodeGeneratorConfig(basePackageName = "", outputFolder = outputFolder)
        val module = RamlGeneratorModule(RamlApiProvider(apiPath), config, CliBaseTypes)
        RamlGeneratorComponent(module, CliModule).generateFiles()

        assertTrue(outputFolder.resolve("README.md").toFile().exists())
    }
}