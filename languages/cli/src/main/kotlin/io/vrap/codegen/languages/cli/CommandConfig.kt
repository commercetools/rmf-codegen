package io.vrap.codegen.languages.cli

/* The config object passed to a command factory, e.g. `makeSphereGetCommand({ endpoint: "carts", ... })`.
 The CLI repo formats its files with prettier (printWidth 100), and the generated files have to look exactly like that,
 so the config is kept as a small tree of values and written out by `render` following the same rules prettier uses:
 - a value stays on one line if the whole line fits into 100 characters
 - otherwise an object or array is broken, one property / element per line, and each of these is tried on one line again
 - a string that doesn't fit moves to its own line below the property name (`description:\n    "..."`)
 - an array of 2+ objects that all have 2+ properties is always broken (prettier's rule for "matrix-like" arrays),
   and an object or array containing something that is always broken is broken as well
 */
sealed interface ConfigValue

data class Str(val value: String) : ConfigValue

/* Written as it is: numbers and booleans */
data class Raw(val value: String) : ConfigValue

data class Obj(val entries: List<Pair<String, ConfigValue>>) : ConfigValue {
    constructor(vararg entries: Pair<String, ConfigValue?>) : this(entries.mapNotNull { (k, v) -> v?.let { k to it } })
}

data class Arr(val items: List<ConfigValue>) : ConfigValue

object CommandConfig {
    private const val PRINT_WIDTH = 100
    private const val INDENT = "  "

    /* The lines of the top-level object's properties, each starting with two spaces */
    fun render(config: Obj): String =
        config.entries.flatMap { (key, value) -> property(key, value, INDENT) }.joinToString("\n")

    private fun property(key: String, value: ConfigValue, indent: String): List<String> {
        val oneLine = "$indent$key: ${inline(value)},"
        if (oneLine.length <= PRINT_WIDTH && !alwaysBreaks(value)) return listOf(oneLine)
        val inner = indent + INDENT
        return when (value) {
            is Arr -> listOf("$indent$key: [") + value.items.flatMap { element(it, inner) } + "$indent],"
            is Obj -> listOf("$indent$key: {") + value.entries.flatMap { (k, v) -> property(k, v, inner) } + "$indent},"
            else -> listOf("$indent$key:", "$inner${inline(value)},")
        }
    }

    private fun element(value: ConfigValue, indent: String): List<String> {
        val oneLine = "$indent${inline(value)},"
        if (oneLine.length <= PRINT_WIDTH && !alwaysBreaks(value)) return listOf(oneLine)
        val inner = indent + INDENT
        return when (value) {
            is Arr -> listOf("$indent[") + value.items.flatMap { element(it, inner) } + "$indent],"
            is Obj -> listOf("$indent{") + value.entries.flatMap { (k, v) -> property(k, v, inner) } + "$indent},"
            else -> listOf(oneLine)
        }
    }

    private fun alwaysBreaks(value: ConfigValue): Boolean = when (value) {
        is Arr -> (value.items.size > 1 && value.items.all { it is Obj && it.entries.size > 1 }) ||
            value.items.any { alwaysBreaks(it) }
        is Obj -> value.entries.any { alwaysBreaks(it.second) }
        else -> false
    }

    private fun inline(value: ConfigValue): String = when (value) {
        is Str -> "\"" + value.value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        is Raw -> value.value
        is Obj -> "{ " + value.entries.joinToString(", ") { (k, v) -> "$k: ${inline(v)}" } + " }"
        is Arr -> "[" + value.items.joinToString(", ") { inline(it) } + "]"
    }
}
