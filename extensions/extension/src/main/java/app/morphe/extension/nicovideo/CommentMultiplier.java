package app.morphe.extension.nicovideo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

/**
 * Comment multiplier ("コメント増量") support.
 *
 * Comments are duplicated N times at the single comment parsing point
 * (Ly83;->q, which both the initial thread fetch and the incremental
 * /v1/threads/%d fetch go through), so every comment source in the app
 * (flowing canvas, comment list) sees N copies.
 *
 * The multiplier can be changed at runtime by long-pressing the comment
 * visibility button in the player controls (see CommentMultiplierPatch,
 * which turns the button's clickable modifier into a combinedClickable).
 * The chosen value is stored in SharedPreferences and applied from the
 * next comment fetch onward.
 *
 * All reflection targets are the obfuscated names of
 * jp.nicovideo.android 9.20.0 (485) and are resolved from live objects
 * wherever possible, so the code degrades gracefully (no-op) instead of
 * crashing if the layout changes.
 */
public final class CommentMultiplier {

    private static final String TAG = "CommentMultiplier";

    private static final String PREFS_NAME = "morphe_nicovideo_prefs";
    private static final String KEY_MULTIPLIER = "comment_multiplier";

    /**
     * Offset added to the comment "no" (sequential number) of each
     * duplicate, so the copies stay distinct entries in any map keyed
     * by comment number. The offset is larger than any real comment
     * count, so duplicates never collide with real comments.
     */
    private static final long NO_OFFSET = 1_000_000_007L;

    /** Maximum selectable multiplier (matches the patch slider option). */
    private static final int MAX_MULTIPLIER = 30;

    private static volatile WeakReference<Activity> activityRef =
            new WeakReference<>(null);

    private static volatile Object longClickLambda;

    private CommentMultiplier() {
    }

    // ------------------------------------------------------------------
    // Entry point (patched into VideoPlayerFragment.onResume).
    // ------------------------------------------------------------------
    /**
     * Saves the current activity (for dialogs) and initializes the
     * multiplier preference with the patch option's default value, so
     * the slider option set at patch time is the initial multiplier.
     */
    public static void onPlayerResumeInit(Object fragment, int defaultMultiplier) {
        try {
            Activity activity =
                    (Activity) fragment.getClass().getMethod("getActivity").invoke(fragment);
            if (activity != null) {
                activityRef = new WeakReference<>(activity);
                SharedPreferences prefs = prefs(activity);
                if (!prefs.contains(KEY_MULTIPLIER)) {
                    prefs.edit().putInt(KEY_MULTIPLIER, defaultMultiplier).apply();
                    Log.i(TAG, "onPlayerResumeInit: initial multiplier = " + defaultMultiplier);
                } else {
                    Log.i(TAG, "onPlayerResumeInit: existing multiplier = " + prefs.getInt(KEY_MULTIPLIER, -1));
                }
            } else {
                Log.w(TAG, "onPlayerResumeInit: activity is null");
            }
        } catch (Throwable t) {
            Log.w(TAG, "onPlayerResumeInit failed", t);
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static int getMultiplier() {
        Activity activity = activityRef.get();
        if (activity == null) {
            Log.w(TAG, "getMultiplier: no activity reference, returning 1");
            return 1;
        }
        try {
            return prefs(activity).getInt(KEY_MULTIPLIER, 1);
        } catch (Throwable ignored) {
            return 1;
        }
    }

    // ------------------------------------------------------------------
    // Comment multiplication (patched into the thread parser Ly83;->q).
    // ------------------------------------------------------------------
    /**
     * Returns a list in which every comment appears {@code multiplier}
     * times. The comment objects (ku0 in 9.20.0) are Kotlin data classes
     * whose primary constructor parameters are, in order:
     * id(String), no(long), vposMs(long), body(String), commands(ArrayList),
     * userId(String), isPremium(boolean), score(int), postedAt(enum),
     * deleted(enum), nicoruCount(long), nicoruId(String), isMyPost(boolean).
     * Duplicates are new objects with the "no" field shifted by
     * {@link #NO_OFFSET} * copyIndex so they are distinct entries.
     */
    public static ArrayList multiplyComments(ArrayList comments) {
        try {
            int multiplier = getMultiplier();
            if (multiplier <= 1 || comments == null || comments.isEmpty()) {
                Log.i(TAG, "multiplyComments: skip (multiplier=" + multiplier
                        + ", comments=" + (comments == null ? "null" : comments.size()) + ")");
                return comments;
            }

            Class<?> commentClass = comments.get(0).getClass();
            Constructor<?> constructor = commentClass.getDeclaredConstructors()[0];
            constructor.setAccessible(true);

            // Non-static fields in declaration order (a..m in 9.20.0).
            Field[] declared = commentClass.getDeclaredFields();
            ArrayList<Field> fields = new ArrayList<>(declared.length);
            for (Field field : declared) {
                if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    field.setAccessible(true);
                    fields.add(field);
                }
            }
            int fieldCount = fields.size();
            if (fieldCount != constructor.getParameterCount() || fieldCount < 3) {
                Log.w(TAG, "multiplyComments: unexpected layout, bail (fields=" + fieldCount
                        + ", ctorParams=" + constructor.getParameterCount() + ")");
                return comments; // Unexpected layout; do not guess.
            }

            // Field #2 (index 1) is the "no" (long). Bail out if not.
            Field noField = fields.get(1);
            if (noField.getType() != long.class) {
                Log.w(TAG, "multiplyComments: field[1] is not long, bail");
                return comments;
            }

            Log.i(TAG, "multiplyComments: " + comments.size() + " comments x " + multiplier);
            ArrayList result = new ArrayList(comments.size() * multiplier);
            Object[] args = new Object[fieldCount];
            for (Object comment : comments) {
                result.add(comment);
                if (multiplier > 1) {
                    long baseNo = noField.getLong(comment);
                    for (int copy = 1; copy < multiplier; copy++) {
                        for (int i = 0; i < fieldCount; i++) {
                            args[i] = fields.get(i).get(comment);
                        }
                        args[1] = baseNo + copy * NO_OFFSET;
                        result.add(constructor.newInstance(args));
                    }
                }
            }
            Log.i(TAG, "multiplyComments: result = " + result.size() + " comments");
            return result;
        } catch (Throwable t) {
            Log.w(TAG, "multiplyComments failed", t);
            return comments;
        }
    }

    /**
     * Value text of the multiplier row shown in the player settings sheet
     * (e.g. "現在: 3倍"). Evaluated when the sheet is composed, so it shows
     * the value that is currently in effect.
     */
    public static String rowValueText() {
        int multiplier = getMultiplier();
        if (multiplier > 1) {
            return "現在: " + multiplier + "倍";
        }
        return "タップして設定 (1〜30倍)";
    }

    // ------------------------------------------------------------------
    // Long-press picker (patched into the comment button composable).
    // ------------------------------------------------------------------
    /**
     * Returns a lambda (the app's obfuscated Function0 interface) that
     * opens the multiplier selection dialog. Created via Proxy because
     * the interface name is only known at runtime.
     */
    public static Object getLongClick() {
        Object lambda = longClickLambda;
        if (lambda == null) {
            try {
                Class<?> functionInterface = Class.forName("lox2");
                lambda = Proxy.newProxyInstance(
                        CommentMultiplier.class.getClassLoader(),
                        new Class<?>[]{functionInterface},
                        (proxy, method, args) -> handleLambdaCall(proxy, method, args));
                longClickLambda = lambda;
            } catch (Throwable t) {
                Log.w(TAG, "getLongClick failed", t);
                return null;
            }
        }
        return lambda;
    }

    /**
     * InvocationHandler for the click lambda proxy.
     *
     * Compose tracks lambda parameters by calling equals()/hashCode() on
     * them during recomposition (the app's helper rs3.g compares with
     * Object.equals and does NOT short-circuit on reference equality).
     * Returning null from those primitive-returning methods crashes the
     * app with an NPE while unboxing, which took down the player settings
     * sheet the moment it recomposed. So every non-invoke call must return
     * a sane value.
     */
    private static Object handleLambdaCall(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        if ("invoke".equals(name)) {
            showMultiplierDialog();
            return null;
        }
        switch (name) {
            case "equals":
                return args != null && args.length > 0 && proxy == args[0];
            case "hashCode":
                return System.identityHashCode(proxy);
            case "toString":
                return "CommentMultiplierClickLambda";
            default:
                return defaultValue(method.getReturnType());
        }
    }

    /** Default value for a primitive return type (null otherwise). */
    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return Boolean.FALSE;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return (char) 0;
        return null;
    }

    private static void showMultiplierDialog() {
        Activity activity = activityRef.get();
        if (activity == null || activity.isFinishing()) {
            Log.w(TAG, "showMultiplierDialog: no activity, cannot show dialog");
            return;
        }
        try {
            int count = MAX_MULTIPLIER;
            String[] labels = new String[count];
            for (int i = 0; i < count; i++) {
                labels[i] = (i + 1) + "x";
            }
            int current = Math.min(Math.max(getMultiplier(), 1), count) - 1;
            new AlertDialog.Builder(activity)
                    .setTitle("コメント増量倍率")
                    .setSingleChoiceItems(labels, current, (dialog, which) -> {
                        int value = which + 1;
                        prefs(activity).edit().putInt(KEY_MULTIPLIER, value).apply();
                        dialog.dismiss();
                        Toast.makeText(activity,
                                "コメント増量: " + value + "x (次のコメント取得から適用)",
                                Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
            Log.i(TAG, "showMultiplierDialog: shown");
        } catch (Throwable t) {
            Log.w(TAG, "showMultiplierDialog failed", t);
        }
    }
}
