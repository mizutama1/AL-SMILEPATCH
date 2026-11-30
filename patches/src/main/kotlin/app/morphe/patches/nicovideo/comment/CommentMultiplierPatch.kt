package app.morphe.patches.nicovideo.comment

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.intSliderOption
import app.morphe.patches.nicovideo.player.PlayerFragmentOnResumeFingerprint
import app.morphe.patches.nicovideo.shared.Constants.COMPATIBILITY_NICOVIDEO
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/nicovideo/CommentMultiplier;"

/**
 * Comment multiplier ("コメント増量"), via the bundled extension.
 *
 * Every comment is duplicated N times at the single comment parsing
 * point (Ly83;->q), which both the initial thread fetch and the
 * incremental /v1/threads/{threadId} fetch go through. Duplicates get
 * a shifted comment number so they stay distinct entries.
 *
 * N (1..30) is set with the slider option below, and can be changed at
 * runtime by long-pressing the comment visibility button in the player
 * controls: the button's Compose clickable modifier is upgraded to a
 * combinedClickable whose onLongClick opens a multiplier picker dialog
 * (stored in the app's SharedPreferences, applied from the next
 * comment fetch onward). The slider option is the initial value.
 */
@Suppress("unused")
val commentMultiplierPatch = patch(
    name = "Comment multiplier",
    description = "Duplicate comments N times (1-30x). Long-press the comment " +
        "show/hide button in the player to change the multiplier.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_NICOVIDEO)

    extendWith("extensions/extension.mpe")

    val multiplierOption = intSliderOption(
        key = "commentMultiplier",
        min = 1,
        max = 30,
        default = 1,
        title = "コメント増量倍率",
        description = "コメントを何倍に増やすか (1〜30)。長押し UI でも変更できます。",
    )

    execute {
        val multiplier = multiplierOption.value ?: 1

        // 1. Multiply comments at the single parse point.
        val threadsMethod = CommentThreadsFingerprint.method
        val ua9InitIndex = threadsMethod.implementation!!.instructions.indexOfFirst { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            reference != null &&
                reference.definingClass == "Lua9;" &&
                reference.name == "<init>"
        }
        if (ua9InitIndex < 0) throw PatchException("Lua9;.<init> not found in Ly83;->q")

        // The Lua9 constructor is called as invoke-direct/range {v0 .. v6},
        // where v6 holds the parsed comment list (ArrayList of ku0).
        threadsMethod.addInstructions(
            ua9InitIndex,
            """
                invoke-static {v6}, $EXTENSION_CLASS->multiplyComments(Ljava/util/ArrayList;)Ljava/util/ArrayList;
                move-result-object v6
            """,
        )

        // 2. Initialize the multiplier preference with the option value and
        //    let the extension keep the current activity (for the dialog).
        PlayerFragmentOnResumeFingerprint.method.addInstructions(
            0,
            """
                const/16 v1, $multiplier
                invoke-static { p0, v1 }, $EXTENSION_CLASS->onPlayerResumeInit(Ljava/lang/Object;I)V
            """,
        )

        // 3. Long-press support on the comment visibility button.
        val buttonMethod = CommentListButtonBodyFingerprint.method
        val clickableIndex = buttonMethod.implementation!!.instructions.indexOfFirst { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            reference != null &&
                reference.definingClass == "Landroidx/compose/foundation/ClickableKt;" &&
                reference.name.startsWith("clickable-oSLSa3U")
        }
        if (clickableIndex < 0) throw PatchException("clickable call not found in Lkw0;->a")

        // The original call is:
        //   invoke-static/range {v23 .. v30}, ClickableKt;->clickable-oSLSa3U$default(
        //       Modifier=v23, enabled=v24, label=v25, role=v26,
        //       interactionSource=v27, onClick=v28, mask=v29, marker=v30)
        // Replace it with combinedClickable-auXiCPI$default (13 parameters),
        // adding the extension's onLongClick lambda. Parameter mask 0x7c
        // defaults enabled/labels/role/onDoubleClick; repeatable is false.
        buttonMethod.removeInstructions(clickableIndex, 1)
        buttonMethod.addInstructions(
            clickableIndex,
            """
                move-object/from16 v35, v28
                const/16 v24, 0x0
                const/16 v25, 0x0
                const/16 v26, 0x0
                const/16 v27, 0x0
                const/16 v28, 0x0
                const/16 v29, 0x0
                const/16 v30, 0x0
                invoke-static {}, $EXTENSION_CLASS->getLongClick()Ljava/lang/Object;
                move-result-object v31
                check-cast v31, Lox2;
                const/16 v32, 0x0
                move-object/from16 v33, v35
                const/16 v34, 0x7c
                const/16 v35, 0x0
                invoke-static/range { v23 .. v35 }, Landroidx/compose/foundation/ClickableKt;->combinedClickable-auXiCPI${'$'}default(Landroidx/compose/ui/Modifier;Landroidx/compose/foundation/interaction/MutableInteractionSource;Landroidx/compose/foundation/Indication;ZLjava/lang/String;Landroidx/compose/ui/semantics/Role;Ljava/lang/String;Lox2;Lox2;ZLox2;ILjava/lang/Object;)Landroidx/compose/ui/Modifier;
            """,
        )

        // 4. Add a "コメント増量倍率" row to the player settings bottom sheet
        //    (gear button). The sheet content lambda (wf6.invoke) renders its
        //    rows sequentially; the multiplier row is inserted right after
        //    the VoltageZoneSetting row (Lag6;->r) using the shared row
        //    composable ma0.n with a click lambda that opens the picker.
        //    At this point v6 = Composer, v9 = flags (0), and v1..v5 / v7 are
        //    scratch (reloaded from fields before their next use).
        val sheetMethod = PlayerSettingSheetRowsFingerprint.method
        val voltageRowIndex = sheetMethod.implementation!!.instructions.indexOfFirst { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            reference != null &&
                reference.definingClass == "Lag6;" &&
                reference.name == "r" &&
                reference.parameterTypes == listOf(
                    "Z",
                    "Lox2;",
                    "Landroidx/compose/runtime/Composer;",
                    "I",
                )
        }
        if (voltageRowIndex < 0) throw PatchException("VoltageZoneSetting row call not found in Lwf6;->invoke")

        sheetMethod.addInstructions(
            voltageRowIndex + 1,
            """
                const/4 v1, 0x0
                const-string v2, "コメント増量倍率"
                const-string v3, "次のコメント取得から適用されます"
                invoke-static {}, $EXTENSION_CLASS->rowValueText()Ljava/lang/String;
                move-result-object v4
                invoke-static {}, $EXTENSION_CLASS->getLongClick()Ljava/lang/Object;
                move-result-object v5
                check-cast v5, Lox2;
                const/4 v7, 0x0
                invoke-static/range { v1 .. v7 }, Lma0;->n(Landroidx/compose/ui/Modifier;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Lox2;Landroidx/compose/runtime/Composer;I)V
            """,
        )
    }
}
