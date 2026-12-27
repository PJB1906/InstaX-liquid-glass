/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.navbar

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefBy
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderOffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation

/*
 * Names of X 12.53.0-prod.01, the only version this patch is offered for. Every use is checked, so another
 * version fails while patching and not in the app.
 */
private const val BAR = "Lcom/x/ui/common/glass/c;"
private const val MATERIAL = "Lcom/x/ui/common/glass/n0;"
private const val POLICY = "Lcom/x/compose/core/t0;"
private const val EFFECT = "Ldev/chrisbanes/haze/glass/y1;"
private const val EFFECT_DATA = "Ldev/chrisbanes/haze/glass/w0;"
private const val EFFECT_STYLE = "Ldev/chrisbanes/haze/glass/h2;"
private const val EFFECT_MODIFIER = "Ldev/chrisbanes/haze/glass/j0;"
private const val EFFECT_NODE = "Ldev/chrisbanes/haze/b0;"
private const val EFFECT_SCOPE = "Ldev/chrisbanes/haze/n;"
private const val DRAW_SCOPE = "Landroidx/compose/ui/graphics/drawscope/d;"
private const val DRAW_CONTEXT = "Lio/ktor/client/plugins/api/c;"
private const val COMPOSE_CANVAS = "Landroidx/compose/ui/graphics/x;"
private const val ANDROID_CANVAS = "Landroidx/compose/ui/graphics/c;"
private const val CANVAS = "Landroid/graphics/Canvas;"
private const val OBJECT = "Ljava/lang/Object;"

private fun method(type: String, name: String, vararg parameters: String): MutableMethod =
    mutableClassDefBy(type).methods.singleOrNull {
        it.name == name && it.parameterTypes.map(CharSequence::toString) == parameters.toList()
    } ?: throw PatchException("NewX glass: $type->$name(${parameters.joinToString("")}) not found")

private fun MutableMethod.indexOfCall(type: String, name: String, from: Int = 0): Int {
    val code = instructions
    return (from until code.size).firstOrNull {
        val call = code[it].getReference<MethodReference>()
        call?.definingClass == type && call.name == name
    } ?: throw PatchException("NewX glass: call of $type->$name not found in $this")
}

private fun MutableMethod.resultRegister(callIndex: Int): Int {
    val result = getInstruction(callIndex + 1)
    if (result.opcode !in listOf(Opcode.MOVE_RESULT, Opcode.MOVE_RESULT_OBJECT, Opcode.MOVE_RESULT_WIDE)) {
        throw PatchException("NewX glass: result of call $callIndex is not used in $this")
    }
    return (result as OneRegisterInstruction).registerA
}

private fun requireField(type: String, name: String, fieldType: String): String {
    classDefBy(type).fields.singleOrNull { it.name == name && it.type == fieldType }
        ?: throw PatchException("NewX glass: field $type->$name:$fieldType not found")
    return "$type->$name:$fieldType"
}

/** Replaces the body of an extension method that needs obfuscated classes. */
private fun bridge(name: String, registers: Int, smali: String) {
    val methods = mutableClassDefBy(GLASS_NAV_BAR).methods
    val stub = methods.singleOrNull { it.name == name } ?: throw PatchException("$GLASS_NAV_BAR->$name not found")
    val body = MutableMethod(
        ImmutableMethod(
            stub.definingClass, stub.name, stub.parameters, stub.returnType, stub.accessFlags,
            stub.annotations, stub.hiddenApiRestrictions,
            ImmutableMethodImplementation(registers, emptyList(), emptyList(), emptyList()),
        ),
    ).apply { addInstructions(0, smali.trimIndent()) }
    methods.remove(stub)
    methods.add(body)
}

private fun installBridges() {
    // Fails here if one of the called methods does not exist.
    method(EFFECT_SCOPE, "d", DRAW_SCOPE)
    method(EFFECT_SCOPE, "c")
    method(DRAW_CONTEXT, "L")
    if (DRAW_SCOPE !in classDefBy(EFFECT_SCOPE).interfaces || COMPOSE_CANVAS !in classDefBy(ANDROID_CANVAS).interfaces) {
        throw PatchException("NewX glass: unexpected drawing classes")
    }
    val canvas = requireField(ANDROID_CANVAS, "a", CANVAS)

    bridge(
        "canvasHolder", 1,
        """
            check-cast p0, $DRAW_SCOPE
            invoke-interface { p0 }, $DRAW_SCOPE->j0()$DRAW_CONTEXT
            move-result-object p0
            invoke-virtual { p0 }, $DRAW_CONTEXT->L()$COMPOSE_CANVAS
            move-result-object p0
            return-object p0
        """,
    )
    bridge(
        "getCanvas", 1,
        """
            check-cast p0, $ANDROID_CANVAS
            iget-object p0, p0, $canvas
            return-object p0
        """,
    )
    bridge(
        "setCanvas", 2,
        """
            check-cast p0, $ANDROID_CANVAS
            iput-object p1, p0, $canvas
            return-void
        """,
    )
    bridge(
        "sizeOf", 3,
        """
            check-cast p0, $DRAW_SCOPE
            invoke-interface { p0 }, $DRAW_SCOPE->b()J
            move-result-wide v0
            return-wide v0
        """,
    )
    bridge(
        "densityOf", 1,
        """
            check-cast p0, $EFFECT_SCOPE
            invoke-virtual { p0 }, $EFFECT_SCOPE->c()F
            move-result p0
            return p0
        """,
    )
    bridge(
        "drawSources", 1,
        """
            check-cast p0, $EFFECT_SCOPE
            invoke-virtual { p0, p0 }, $EFFECT_SCOPE->d($DRAW_SCOPE)V
            return-void
        """,
    )
    bridge(
        "offsetOf", 3,
        """
            check-cast p0, $EFFECT_SCOPE
            iget-object p0, p0, ${requireField(EFFECT_SCOPE, "b", EFFECT_NODE)}
            iget-wide v0, p0, ${requireField(EFFECT_NODE, "e0", "J")}
            return-wide v0
        """,
    )
    bridge(
        "styleOf", 1,
        """
            check-cast p0, $EFFECT_DATA
            iget-object p0, p0, ${requireField(EFFECT_DATA, "a", EFFECT_STYLE)}
            return-object p0
        """,
    )
}

/** Tells the extension which glass belongs to the bar, and lets the bar have glass on every phone. */
private fun installMaterial() {
    val bar = mutableClassDefBy(BAR).methods.singleOrNull { candidate ->
        candidate.name == "c" && candidate.instructions.any {
            it.getReference<MethodReference>()?.run { definingClass == MATERIAL && name == "c" } == true
        }
    } ?: throw PatchException("NewX glass: content of the bar not found")
    val build = bar.indexOfCall(MATERIAL, "c")
    bar.resultRegister(build)
    bar.addInstructions(build + 2, "invoke-static { }, $GLASS_NAV_BAR->endBar()V")
    bar.addInstructions(build, "invoke-static { }, $GLASS_NAV_BAR->beginBar()V")

    val material = mutableClassDefBy(MATERIAL).methods.singleOrNull { it.name == "c" }
        ?: throw PatchException("NewX glass: material not found")
    // From the end to the start, so that the indices stay valid.
    val effect = material.indexOfCall(EFFECT_MODIFIER, "c")
    val style = material.getInstruction(effect).registersUsed[2]
    val colour = material.resultRegister(material.indexOfCall(POLICY, "a"))
    // The colour is moved to other registers on the way, the constructor of the tint shows where it ends up.
    val tint = material.instructions.withIndex().firstOrNull { (index, instruction) ->
        index < effect && instruction.opcode == Opcode.INVOKE_DIRECT &&
            instruction.getReference<MethodReference>()?.parameterTypes?.map(CharSequence::toString)
                ?.let { it.size == 2 && it[0] == "J" } == true
    } ?: throw PatchException("NewX glass: tint not found, colour in v$colour")
    val tintColour = material.getInstruction(tint.index).registersUsed[1]
    material.addInstructions(
        effect,
        "invoke-static { v$style, v$tintColour, v${tintColour + 1} }, $GLASS_NAV_BAR->markStyle(${OBJECT}J)V",
    )

    listOf("f" to "useReducedGlass", "b" to "allowGlass").forEach { (check, hook) ->
        val index = material.indexOfCall(POLICY, check)
        val register = material.resultRegister(index)
        material.addInstructions(
            index + 2,
            """
                invoke-static { v$register }, $GLASS_NAV_BAR->$hook(Z)Z
                move-result v$register
            """.trimIndent(),
        )
    }

    mutableClassDefBy(BAR).methods.single { it.name == "p" && it.parameterTypes.size == 3 }.apply {
        if (p0Register < 1) throw PatchException("NewX glass: no register for the outline")
        addInstructions(
            0,
            """
                invoke-static { }, $GLASS_NAV_BAR->skipOutline()Z
                move-result v0
                if-eqz v0, :outline
                return-object p0
            """.trimIndent(),
            ExternalLabel("outline", getInstruction(0)),
        )
    }
}

/** Draws the bar in place of NewX's effect. */
private fun installBarDrawing() {
    // k prepares the effect, j draws it below the content and m finishes it above the content.
    mapOf("k" to "isBar($OBJECT)Z", "j" to "drawBar($OBJECT$OBJECT)Z", "m" to "isBar($OBJECT)Z").forEach { (name, hook) ->
        method(EFFECT, name, EFFECT_SCOPE, OBJECT).apply {
            if (p0Register < 1) throw PatchException("NewX glass: no register in $this")
            val arguments = if (name == "j") "p1, p2" else "p2"
            addInstructions(
                0,
                """
                    invoke-static { $arguments }, $GLASS_NAV_BAR->$hook
                    move-result v0
                    if-eqz v0, :original
                    return-void
                """.trimIndent(),
                ExternalLabel("original", getInstruction(0)),
            )
        }
    }
}

/**
 * Draws the field behind the selected tab in place of NewX's.
 *
 * @param growthIndex the constant that NewX's field grows by. Left, width, height and top are computed
 * before it, its result is the current size.
 */
private fun installSelectionDrawing(method: MutableMethod, growthIndex: Int) {
    val code = method.instructions
    val growthResult = (growthIndex until growthIndex + 4).firstOrNull { code[it].opcode == Opcode.MOVE_RESULT }
        ?: throw PatchException("NewX glass: size of the selection not found")
    val growth = (code[growthResult] as OneRegisterInstruction).registerA

    // After it the four values are packed: left, top, width, height.
    val values = (growthResult until code.size).asSequence()
        .filter { code[it].getReference<MethodReference>()?.name == "floatToRawIntBits" }
        .take(4).map { code[it].registersUsed.single() }.toList()
    if (values.size != 4) throw PatchException("NewX glass: position of the selection not found")
    val (left, top, width, height) = values

    val scopeCall = (growthResult until code.size).first {
        code[it].getReference<MethodReference>()?.run { definingClass == DRAW_SCOPE && name == "j0" } == true
    }
    val scope = code[scopeCall].registersUsed.single()
    // Every early exit of this branch jumps to the same place, which leaves the lambda.
    val exit = (growthIndex downTo 0).first { code[it].opcode == Opcode.IF_LEZ }
        .let { (code[it] as BuilderOffsetInstruction).target.location.index }

    // The next instruction starts to overwrite the registers the packed values go to, so its target is free.
    val free = (growthResult + 1 until code.size).first { code[it].opcode == Opcode.MOVE_RESULT }
        .let { (code[it] as OneRegisterInstruction).registerA }
    val registers = listOf(scope, left, width, height, top, growth)
    if (free in registers || (registers + free).any { it > 15 } || registers.toSet().size != 6) {
        throw PatchException("NewX glass: unexpected registers $registers and v$free of the selection")
    }

    // Six arguments need neighbouring registers, so the position goes ahead in a call of its own.
    method.addInstructions(
        growthResult + 1,
        """
            invoke-static { v$left, v$width, v$height, v$top }, $GLASS_NAV_BAR->placeSelection(FFFF)V
            invoke-static { v$scope, v$growth }, $GLASS_NAV_BAR->drawSelection(${OBJECT}F)Z
            move-result v$free
            if-nez v$free, :drawn
        """.trimIndent(),
        ExternalLabel("drawn", method.getInstruction(exit)),
    )
}

internal fun installLiquidGlassMaterial(selection: MutableMethod, growthIndex: Int) {
    installBridges()
    installMaterial()
    installBarDrawing()
    installSelectionDrawing(selection, growthIndex)
}
