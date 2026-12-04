package io.vrap.codegen.languages.cli

import io.vrap.rmf.codegen.di.Module
import io.vrap.rmf.codegen.di.RamlGeneratorModule
import io.vrap.rmf.codegen.rendering.CodeGenerator
import io.vrap.rmf.codegen.rendering.MethodGenerator

object CliModule : Module {
    override fun configure(generatorModule: RamlGeneratorModule) = setOf<CodeGenerator>(
        MethodGenerator(
            setOf(CommandRenderer()),
            generatorModule.allResourceMethods()
        )
    )
}
