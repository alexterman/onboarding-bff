package onboarding.bff.core.flow

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import dev.cel.common.CelValidationException
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.compiler.CelCompilerFactory
import dev.cel.parser.CelStandardMacro
import dev.cel.runtime.CelEvaluationException
import dev.cel.runtime.CelRuntime
import dev.cel.runtime.CelRuntimeFactory
import onboarding.bff.core.exceptions.ConditionEvaluationException

internal object FlowConditions {
    private val mapper = jacksonObjectMapper().enable(DeserializationFeature.USE_LONG_FOR_INTS)
    private val dynamicMap = MapType.create(SimpleType.STRING, SimpleType.DYN)
    private val compiler =
        CelCompilerFactory
            .standardCelCompilerBuilder()
            .setStandardMacros(CelStandardMacro.STANDARD_MACROS)
            .addVar("stored", dynamicMap)
            .addVar("result", dynamicMap)
            .addVar("response", dynamicMap)
            .setResultType(SimpleType.BOOL)
            .build()
    private val runtime = CelRuntimeFactory.standardCelRuntimeBuilder().build()

    fun compile(expression: String): CelRuntime.Program = runtime.createProgram(compiler.compile(expression).ast)

    fun findProblem(expression: String): String? =
        try {
            compile(expression)
            null
        } catch (e: CelValidationException) {
            e.message
        }

    fun evaluate(
        program: CelRuntime.Program,
        completedSteps: List<CompletedStep>,
    ): Boolean {
        val stored =
            completedSteps.associate {
                it.stepId to mapOf("input" to toMap(it.input), "result" to toMap(it.result))
            }
        val lastStep = completedSteps.last()

        return try {
            program.eval(
                mapOf("stored" to stored, "result" to toMap(lastStep.result), "response" to toMap(lastStep.response)),
            ) as Boolean
        } catch (e: CelEvaluationException) {
            throw ConditionEvaluationException(e.message.orEmpty())
        }
    }

    private fun toMap(node: ObjectNode?): Map<String, Any?> =
        if (node == null) emptyMap() else mapper.convertValue(node, Map::class.java).mapKeys { it.key.toString() }
}
