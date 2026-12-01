package io.vrap.codegen.languages.cli

import io.vrap.rmf.codegen.io.TemplateFile
import io.vrap.rmf.codegen.rendering.FileProducer
import io.vrap.rmf.raml.model.modules.Api

class CommandRenderer(val api: Api) : FileProducer {

    override fun produceFiles(): List<TemplateFile> =
        listOf(
            TemplateFile(
                relativePath = "README.md",
                content = "Generated from ${api.title}: ${api.allContainedResources.size} resources"
            )
        )
}