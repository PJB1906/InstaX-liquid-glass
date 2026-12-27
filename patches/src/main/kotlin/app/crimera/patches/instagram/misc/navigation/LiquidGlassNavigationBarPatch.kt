/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.navigation

import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PATCHES_DESCRIPTOR
import app.crimera.patches.instagram.utils.Constants.USER_SESSION_CLASS
import app.crimera.patches.instagram.utils.enableSettings
import app.crimera.patches.instagram.utils.typeReference
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.Match
import app.morphe.patcher.InstructionLocation.MatchAfterImmediately
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.literal
import app.morphe.patcher.methodCall
import app.morphe.patcher.newInstance
import app.morphe.patcher.opcode
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.resource.ResourceType
import app.morphe.patcher.resourceLiteral
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.registersUsed
import app.morphe.util.indexOfFirstInstructionOrThrow
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val GLASS_EXTENSION = "$PATCHES_DESCRIPTOR/navigation/glass/GlassNavigationBar;"
private const val DRAWABLE = "Landroid/graphics/drawable/Drawable;"
private const val INSET_DRAWABLE = "Landroid/graphics/drawable/InsetDrawable;"

/** ig_android_modern_ui_edge_to_edge::is_floating_tab_bar_enabled of Instagram 458. */
private const val FLOATING_TAB_BAR_FLAG = 36331502019833151L

/** Gives the tab bar its floating look: a pill drawable of Instagram's own inside an InsetDrawable. */
private object FloatingTabBarStyleFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("Landroid/app/Activity;", "Landroid/view/View;", "L", "I"),
    filters = listOf(
        resourceLiteral(ResourceType.COLOR, "floating_tab_bar_shadow"),
        newInstance("LX/"),
        newInstance(INSET_DRAWABLE),
    ),
)

/** Android 15 or later, not on the layout with Reels as home feed, and is_floating_tab_bar_enabled. */
private object FloatingTabBarSupportFingerprint : Fingerprint(
    returnType = "Z",
    parameters = listOf(USER_SESSION_CLASS),
    filters = listOf(
        methodCall(parameters = emptyList(), returnType = "Z", opcode = Opcode.INVOKE_STATIC),
        opcode(Opcode.MOVE_RESULT, MatchAfterImmediately()),
        opcode(Opcode.IF_EQZ, MatchAfterImmediately()),
        methodCall(parameters = listOf(USER_SESSION_CLASS), returnType = "Z", opcode = Opcode.INVOKE_STATIC),
        literal(FLOATING_TAB_BAR_FLAG),
    ),
)

private object ActivityTouchFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/base/activity/IgFragmentActivity;",
    name = "dispatchTouchEvent",
    parameters = listOf("Landroid/view/MotionEvent;"),
    returnType = "Z",
)

private fun MutableMethod.widenSideSpace(afterIndex: Int, register: Int) = addInstructions(
    afterIndex + 1,
    """
        invoke-static/range { v$register .. v$register }, $GLASS_EXTENSION->sideSpace(I)I
        move-result v$register
    """,
)

/**
 * The distance of the bar from the sides of the screen. The pill and the row of buttons get it from the
 * style method, the docked bar from a class with two paddings, and the buttons from a helper that is 0
 * unless the bar floats.
 */
private fun narrowPill(style: Match) {
    val method = style.method
    val setPadding = method.indexOfFirstInstructionOrThrow {
        getReference<MethodReference>()?.let { it.name == "setPadding" && it.definingClass == "Landroid/view/View;" } == true
    }
    val paddingRegisters = method.getInstruction(setPadding).registersUsed
    if (paddingRegisters.size != 5 || paddingRegisters[1] != paddingRegisters[3]) {
        throw PatchException("Unexpected padding of the floating tab bar: $paddingRegisters")
    }
    // InsetDrawable(drawable, left, top, right, bottom): the right side is a copy of the left one.
    val inset = method.indexOfFirstInstructionOrThrow(style.instructionMatches[2].index) {
        opcode == Opcode.INVOKE_DIRECT_RANGE && getReference<MethodReference>()?.definingClass == INSET_DRAWABLE
    }
    val insets = method.getInstruction(inset).registersUsed
    if (insets.size != 6) throw PatchException("Unexpected insets of the floating tab bar: $insets")

    method.widenSideSpace(setPadding - 1, paddingRegisters[1])
    method.widenSideSpace(inset - 1, insets[4])
    method.widenSideSpace(inset - 1, insets[2])

    val dockedStyle = Fingerprint(
        definingClass = style.originalClassDef.type,
        returnType = "V",
        parameters = listOf("Landroid/app/Activity;", "Landroid/view/View;", USER_SESSION_CLASS),
        filters = listOf(
            newInstance("LX/"),
            methodCall(name = "<init>", parameters = listOf("I", "I"), location = MatchAfterImmediately()),
        ),
    ).match()
    val paddings = dockedStyle.instructionMatches[1].methodReference
    Fingerprint(
        definingClass = paddings.definingClass,
        name = "<init>",
        parameters = listOf("I", "I"),
        returnType = "V",
    ).method.apply { widenSideSpace(-1, p0Register + 1) }

    val supported = FloatingTabBarSupportFingerprint.originalMethod
    val buttonSpace = Fingerprint(
        definingClass = supported.definingClass,
        returnType = "I",
        parameters = listOf("Landroid/content/Context;", USER_SESSION_CLASS),
        filters = listOf(methodCall(name = supported.name, parameters = listOf(USER_SESSION_CLASS), returnType = "Z")),
    ).method
    val sum = buttonSpace.instructions.indexOfLast { it.opcode == Opcode.ADD_INT_2ADDR }
    if (sum < 0) throw PatchException("Width of the tab buttons not found in $buttonSpace")
    buttonSpace.widenSideSpace(sum, buttonSpace.getInstruction<TwoRegisterInstruction>(sum).registerA)
}

/** Runs [call] with the receiver and the only parameter first, and returns [handled] if it returns true. */
private fun MutableMethod.interceptAtStart(call: String, handled: String, extra: String = "", registers: String = "p0, p1") {
    if (p0Register !in 1..14) throw PatchException("Unexpected registers in $this")
    addInstructions(
        0,
        """
            $extra
            invoke-static { $registers }, $GLASS_EXTENSION->$call
            move-result v0
            if-eqz v0, :original
            $handled
        """.trimIndent(),
        ExternalLabel("original", getInstruction(0)),
    )
}

@Suppress("unused")
val liquidGlassNavigationBarPatch =
    patch(
        name = "Liquid glass navigation bar",
        description = "Turns the navigation bar into a floating liquid glass bar. Slide along it to switch tabs, " +
            "with a magnifying lens and haptics. Requires Android 13 or later.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch)

        execute {
            FloatingTabBarSupportFingerprint.match().apply {
                val offered = instructionMatches[1].getInstruction<OneRegisterInstruction>().registerA
                method.addInstructions(
                    instructionMatches[1].index + 1,
                    """
                        invoke-static/range { v$offered .. v$offered }, $GLASS_EXTENSION->isFloatingBarSupported(Z)Z
                        move-result v$offered
                    """,
                )
            }

            val style = FloatingTabBarStyleFingerprint.match()
            val pillType = style.instructionMatches[1].typeReference
            narrowPill(style)

            // The parameters lie above v15, so the call needs them in neighbouring registers.
            style.method.addInstructions(
                0,
                """
                    move-object/from16 v0, p0
                    move/from16 v1, p3
                    invoke-static { v0, v1 }, $GLASS_EXTENSION->bottomInset(Landroid/app/Activity;I)I
                    move-result p3
                """,
            )
            val pill = Fingerprint(
                definingClass = pillType,
                name = "draw",
                parameters = listOf("Landroid/graphics/Canvas;"),
                returnType = "V",
            )
            if (pill.originalClassDef.superclass != DRAWABLE) {
                throw PatchException("$pillType is not the drawable of the floating tab bar")
            }
            // Instagram recolours the pill together with the icons. The size of the shadow is final.
            val colour = pill.originalClassDef.instanceFields.singleOrNull {
                it.type == "I" && !AccessFlags.FINAL.isSet(it.accessFlags)
            } ?: throw PatchException("Expected one changeable colour in $pillType")
            pill.method.interceptAtStart(
                call = "drawPill(${DRAWABLE}Landroid/graphics/Canvas;I)Z",
                handled = "return-void",
                extra = "iget v0, p0, $colour",
                registers = "p0, p1, v0",
            )
            ActivityTouchFingerprint.method.interceptAtStart(
                "onActivityTouch(Landroid/app/Activity;Landroid/view/MotionEvent;)Z",
                "return v0",
            )

            // The floating layout itself is a feature flag of Instagram, see HookFlags.
            enableSettings("liquidGlassNavigationBar")
        }
    }
