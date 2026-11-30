package app.morphe.patches.nicovideo.comment

import app.morphe.patcher.Fingerprint

/**
 * The comment thread parser (Ly83;->q): parses one comment thread JSON
 * object into Lua9; (thread id + fork + commentCount + comment list).
 *
 * Both comment fetch paths funnel through this method:
 * - the initial fetch (POST /v1/threads, parsed by Ly83;->p, one call
 *   per thread), and
 * - the incremental fetch (GET /v1/threads/{threadId}?threadKey=...,
 *   parsed by Ly83;->o).
 *
 * Hooking the Lua9; constructor call here therefore multiplies every
 * comment source in the app.
 * Verified in jp.nicovideo.android 9.20.0 (485), classes5.dex.
 */
object CommentThreadsFingerprint : Fingerprint(
    definingClass = "Ly83;",
    name = "q",
    returnType = "Lua9;",
    parameters = listOf(
        "Lorg/json/JSONObject;",
        "Ljava/util/List;",
    ),
)

/**
 * The content lambda of the player settings bottom sheet
 * (PlayerSettingBottomSheetView, wf6.invoke). It renders one row per
 * setting by calling the section composables (ag6.a..r) sequentially
 * with (value, onClick, Composer, changed=0). The multiplier row is
 * inserted right after the VoltageZoneSetting row call (ag6.r),
 * rendering via the shared row composable ma0.n with a click lambda
 * that opens the multiplier picker dialog.
 * Verified in jp.nicovideo.android 9.20.0 (485), classes5.dex.
 */
object PlayerSettingSheetRowsFingerprint : Fingerprint(
    definingClass = "Lwf6;",
    name = "invoke",
    returnType = "Ljava/lang/Object;",
    parameters = listOf(
        "Ljava/lang/Object;",
        "Ljava/lang/Object;",
        "Ljava/lang/Object;",
    ),
)

/**
 * The body composable of the comment visibility button in the player
 * controls (kw0.a, called by both kw0.b and kw0.c). Inside it, the
 * passed-in Modifier is made clickable via
 * ClickableKt;->clickable-oSLSa3U$default with the caller's click
 * callback as the remembered lambda.
 * Verified in jp.nicovideo.android 9.20.0 (485), classes5.dex.
 */
object CommentListButtonBodyFingerprint : Fingerprint(
    definingClass = "Lkw0;",
    name = "a",
    returnType = "V",
    parameters = listOf(
        "Landroidx/compose/ui/Modifier;",
        "I",
        "Ll01;",
        "Lqx2;",
        "Landroidx/compose/runtime/Composer;",
        "I",
    ),
)
