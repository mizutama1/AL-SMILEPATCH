/*
 * AL-SMILEPATCH - Morphe patches for Niconico
 * https://github.com/AioiLight/AL-SMILEPATCH
 *
 * Port of the "GmsCore support" patch from MorpheApp/morphe-patches
 * (https://github.com/MorpheApp/morphe-patches, GPLv3, itself forked from
 * ReVanced revanced-patches commit 724e6d61) to the Niconico app.
 *
 * Allows the patched app to run without root by using GmsCore (microG RE,
 * package app.revanced.android.gms) instead of Google Play Services.
 *
 * Behavior by installer type:
 * - MOUNT (root mount): the patch is UNAVAILABLE, so the app keeps using the
 *   official Google Play Services (本家 GMS).
 * - STANDARD / SHIZUKU: the patch is REQUIRED; microG RE must be installed.
 *
 * Niconico-specific notes (verified against jp.nicovideo.android 9.20.0 (485)):
 * - Firebase App Check with the Play Integrity provider is what breaks login
 *   on a re-signed app. microG RE provides the Play Integrity API with the
 *   SPOOFED_PACKAGE_NAME / SPOOFED_PACKAGE_SIGNATURE manifest metadata added
 *   by the resource patch below, so the token is issued for the original
 *   app identity.
 * - The GNP library log strings used by the upstream GnpRegistration* /
 *   GnpRequestHeaders fingerprints do not exist in this app. The Firebase
 *   Installations (bm2.c) and Instance ID (f91.i) HTTP clients set
 *   X-Android-Package / X-Android-Cert headers themselves, so
 *   niconico-specific fingerprints spoof those instead (FirebaseHeader*).
 * - No "prime method" patch is needed: the hardcoded "jp.nicovideo.android"
 *   strings in the dex are only analytics "app_id" values and uninstall
 *   intent extras, not a GMS identity.
 */

package app.morphe.patches.nicovideo.misc.gms

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.string
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.InstallerType
import app.morphe.patcher.patch.PatchAvailability
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.replaceStrings
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.returnEarly
import app.morphe.patches.all.misc.clone.cloneAppPatch
import app.morphe.patches.all.misc.clone.setOrGetFallbackPackageName
import app.morphe.patches.all.misc.gms.gmsCorePackageQueriesPatch
import app.morphe.patches.nicovideo.shared.Constants.COMPATIBILITY_NICOVIDEO
import app.morphe.patches.shared.misc.gms.Constants.ACTIONS
import app.morphe.patches.shared.misc.gms.Constants.AUTHORITIES
import app.morphe.patches.shared.misc.gms.Constants.PERMISSIONS
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

internal const val EXTENSION_CLASS =
    "Lapp/morphe/extension/nicovideo/GmsCoreSupportPatch;"

/**
 * Vendor id of microG RE (the ReVanced / Morphe GmsCore fork).
 */
internal const val GMS_CORE_VENDOR_GROUP_ID = "app.revanced"

internal const val FROM_PACKAGE_NAME = "jp.nicovideo.android"
internal const val TO_PACKAGE_NAME_DEFAULT = "app.morphe.nicovideo"

/**
 * SHA-1 of the original app signing certificate (DWANGO / nicoandroid),
 * from work/notes/nicovideo-9.20.0-analysis.md.
 */
internal const val SPOOFED_PACKAGE_SIGNATURE =
    "cbbcfb1285f6b377940b00ab60c9a2384370294b"

@Suppress("unused")
val nicovideoGmsCoreSupportPatch = patch(
    name = "GmsCore support",
    description = "Allows the app to work without root by using a different package name when patched " +
        "using a GmsCore (microG RE) instead of Google Play Services. " +
        "When installed via root mount, official Google Play Services is used instead.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_NICOVIDEO)

    availability { installer, _ ->
        when (installer) {
            InstallerType.MOUNT -> PatchAvailability.UNAVAILABLE
            InstallerType.STANDARD, InstallerType.SHIZUKU -> PatchAvailability.REQUIRED
        }
    }

    dependsOn(
        cloneAppPatch,
        gmsCorePackageQueriesPatch,
        nicovideoGmsCoreSupportResourcePatch(),
        nicovideoGmsCoreSupportExtensionPatch(),
    )

    execute {
        // Prevent crash paths of the Google Play Services availability checks.
        GooglePlayUtilityFingerprint.method.returnEarly(0)
        ServiceCheckFingerprint.method.returnEarly()

        val toPackageName = setOrGetFallbackPackageName(TO_PACKAGE_NAME_DEFAULT)

        // Exact string replacements.
        val exactReplacements = listOf(
            "com.google" to GMS_CORE_VENDOR_GROUP_ID,
            "com.google.android.gms" to "$GMS_CORE_VENDOR_GROUP_ID.android.gms",

            // Package names.
            "$FROM_PACKAGE_NAME.SuggestionProvider" to "$toPackageName.SuggestionProvider",
            "$FROM_PACKAGE_NAME.fileprovider" to "$toPackageName.fileprovider"
        ) + (PERMISSIONS + ACTIONS + AUTHORITIES).map { fromString ->
            fromString to fromString.replace("com.google", GMS_CORE_VENDOR_GROUP_ID)
        }

        replaceStrings(exactReplacements.map { (fromString, toString) -> string(fromString) to toString })

        // content:// URIs with a GMS authority.
        val authoritiesPrefix = AUTHORITIES.map { it to "content://$it" }
        fun contentUrisTransform(str: String): String? {
            for ((authority, uriPrefix) in authoritiesPrefix) {
                if (str.startsWith(uriPrefix)) {
                    return str.replace(
                        uriPrefix,
                        "content://${authority.replace("com.google", GMS_CORE_VENDOR_GROUP_ID)}",
                    )
                }
            }
            return null
        }

        replaceStrings(string("content://", StringComparisonType.STARTS_WITH)) { _, _, string ->
            contentUrisTransform(string)
        }

        // Spoof the Firebase Installations / Instance ID registration headers,
        // so push notification registration is accepted for the original app.
        spoofHttpHeader(FirebaseInstallationsHeadersFingerprint.method, "X-Android-Package", FROM_PACKAGE_NAME)
        spoofHttpHeader(FirebaseInstallationsHeadersFingerprint.method, "X-Android-Cert", SPOOFED_PACKAGE_SIGNATURE.uppercase())
        spoofHttpHeader(FirebaseInstanceIdHeadersFingerprint.method, "X-Android-Package", FROM_PACKAGE_NAME)
        spoofHttpHeader(FirebaseInstanceIdHeadersFingerprint.method, "X-Android-Cert", SPOOFED_PACKAGE_SIGNATURE.uppercase())

        // Set original and patched package names for extension to use.
        OriginalPackageNameExtensionFingerprint.method.returnEarly(FROM_PACKAGE_NAME)

        // Verify GmsCore is installed and whitelisted for power optimizations and background usage.
        MainActivityOnCreateFingerprint.method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->" +
                "checkGmsCore(Landroid/app/Activity;)V"
        )

        // Change the vendor of GmsCore in the extension.
        GmsCoreSupportFingerprint.method.returnEarly(GMS_CORE_VENDOR_GROUP_ID)
    }
}

/**
 * Inserts `const-string v<valueRegister>, "$value"` right before the
 * `setRequestProperty` / `addRequestProperty` call that follows the
 * `const-string "<header>"` instruction, overwriting the header value.
 */
private fun spoofHttpHeader(method: MutableMethod, header: String, value: String) {
    val instructions = method.implementation!!.instructions.toList()

    val headerIndex = instructions.indexOfFirst { instruction ->
        (instruction as? ReferenceInstruction)?.reference is StringReference &&
            (instruction.reference as StringReference).string == header
    }
    if (headerIndex < 0) throw PatchException("Header \"$header\" not found")

    val callIndex = instructions.drop(headerIndex + 1).take(12).indexOfFirst { instruction ->
        val reference = (instruction as? ReferenceInstruction)?.reference as? com.android.tools.smali.dexlib2.iface.reference.MethodReference
        reference != null && (reference.name == "setRequestProperty" || reference.name == "addRequestProperty")
    }
    if (callIndex < 0) throw PatchException("Header setter for \"$header\" not found")

    val setterIndex = headerIndex + 1 + callIndex
    val valueRegister = instructions[setterIndex].registersUsed.last()

    method.addInstruction(
        setterIndex,
        "const-string v$valueRegister, \"$value\"",
    )
}

// ──────────────────────────────────────────────────────────────────────────
// Fingerprints (verified in jp.nicovideo.android 9.20.0 (485))
// ──────────────────────────────────────────────────────────────────────────

/**
 * GooglePlayServicesUtilLight.isGooglePlayServicesAvailable(Context, int) —
 * returns the availability status; returning 0 = SUCCESS prevents
 * "Google Play services" availability dialogs on a device without GMS.
 */
object GooglePlayUtilityFingerprint : Fingerprint(
    accessFlags = listOf(
        com.android.tools.smali.dexlib2.AccessFlags.PUBLIC,
        com.android.tools.smali.dexlib2.AccessFlags.STATIC,
    ),
    returnType = "I",
    parameters = listOf("L", "I"),
    filters = listOf(
        string("MetadataValueReader"),
        string("This should never happen."),
        string("com.google.android.gms")
    )
)

/**
 * GooglePlayServicesUtilLight.ensurePlayServicesAvailable(Context, int) —
 * throws a ConnectionResult exception when GMS is unavailable; returning
 * early prevents the crash on a microG-only device.
 */
object ServiceCheckFingerprint : Fingerprint(
    accessFlags = listOf(
        com.android.tools.smali.dexlib2.AccessFlags.PUBLIC,
        com.android.tools.smali.dexlib2.AccessFlags.STATIC,
    ),
    returnType = "V",
    parameters = listOf("L", "I"),
    strings = listOf("Google Play Services not available")
)

/**
 * The launcher activity (jp.nicovideo.android.StartupActivity). The extension's
 * GmsCore check (toast / download page / battery optimization whitelisting)
 * is invoked from its onCreate.
 */
object MainActivityOnCreateFingerprint : Fingerprint(
    definingClass = "Ljp/nicovideo/android/StartupActivity;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

/**
 * Extension method returning the original package name. The patch makes it
 * return the value directly.
 */
object OriginalPackageNameExtensionFingerprint : Fingerprint(
    definingClass = EXTENSION_CLASS,
    name = "getOriginalPackageName",
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
)

/**
 * Extension method returning the GmsCore vendor group id. The patch makes it
 * return the value directly.
 */
object GmsCoreSupportFingerprint : Fingerprint(
    definingClass = EXTENSION_CLASS,
    name = "getGmsCoreVendorGroupId",
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
)

/**
 * Firebase Installations HTTP client (bm2.c). Sets the X-Android-Package and
 * X-Android-Cert headers of Firebase Installations registration requests.
 */
object FirebaseInstallationsHeadersFingerprint : Fingerprint(
    definingClass = "Lbm2;",
    name = "c",
    returnType = "Ljava/net/HttpURLConnection;",
    parameters = listOf("Ljava/lang/String;", "Ljava/net/URL;"),
)

/**
 * Firebase Instance ID HTTP client (f91.i). Sets the X-Android-Package and
 * X-Android-Cert headers of Instance ID / FCM registration requests.
 */
object FirebaseInstanceIdHeadersFingerprint : Fingerprint(
    definingClass = "Lf91;",
    name = "i",
    returnType = "V",
    parameters = listOf(
        "Ljava/net/HttpURLConnection;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
    ),
)

// ──────────────────────────────────────────────────────────────────────────
// Resource patch (AndroidManifest.xml)
// ──────────────────────────────────────────────────────────────────────────

/**
 * Adds metadata to support spoofing the package name and signature of GmsCore,
 * and patches the manifest permissions / providers / package name for the
 * cloned app.
 *
 * The manifest edits run in a finalize block so they are applied after the
 * "Clone app" patch renamed the custom permissions and provider authorities.
 */
fun nicovideoGmsCoreSupportResourcePatch() = patch(
    name = "GmsCore support resources",
    description = "Manifest patches for GmsCore support (package spoofing metadata).",
) {
    compatibleWith(COMPATIBILITY_NICOVIDEO)

    execute {
        setOrGetFallbackPackageName(TO_PACKAGE_NAME_DEFAULT)
    }

    finalize {
        val toPackageName = setOrGetFallbackPackageName(TO_PACKAGE_NAME_DEFAULT)

        /**
         * Add metadata to manifest to support spoofing the package name and signature of GmsCore.
         */
        fun addSpoofingMetadata() {
            resourceXml("AndroidManifest.xml").use { manifest ->
                val application = manifest.elements("application").first()

                // Spoof package name and signature.
                application.appendChild("meta-data") {
                    setAttribute("android:name", "$GMS_CORE_VENDOR_GROUP_ID.android.gms.SPOOFED_PACKAGE_NAME")
                    setAttribute("android:value", FROM_PACKAGE_NAME)
                }

                application.appendChild("meta-data") {
                    setAttribute("android:name", "$GMS_CORE_VENDOR_GROUP_ID.android.gms.SPOOFED_PACKAGE_SIGNATURE")
                    setAttribute("android:value", SPOOFED_PACKAGE_SIGNATURE)
                }

                // GmsCore presence detection in extension.
                application.appendChild("meta-data") {
                    setAttribute("android:name", "app.revanced.MICROG_PACKAGE_NAME")
                    setAttribute("android:value", "$GMS_CORE_VENDOR_GROUP_ID.android.gms")
                }
            }
        }

        /**
         * Patch the manifest to support GmsCore.
         */
        fun patchManifest() {
            // Replaced wherever an attribute value has them.
            val transformations = mapOf(
                "$FROM_PACKAGE_NAME.permission.C2D_MESSAGE" to "$toPackageName.permission.C2D_MESSAGE",
                "$FROM_PACKAGE_NAME.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" to "$toPackageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                "com.google.android.c2dm" to "$GMS_CORE_VENDOR_GROUP_ID.android.c2dm",
                "com.google.android.libraries.photos.api.mars" to "$GMS_CORE_VENDOR_GROUP_ID.android.apps.photos.api.mars",
            )

            resourceXml("AndroidManifest.xml").use { manifest ->
                manifest.elements().forEach { element ->
                    element.attributeNames.forEach attributes@{ name ->
                        val value = element.attribute(name) ?: return@attributes
                        // The package name and the authorities are replaced where they start with it.
                        var replaced = if ((name == "package" || name == "android:authorities") &&
                            value.startsWith(FROM_PACKAGE_NAME)
                        ) {
                            toPackageName + value.removePrefix(FROM_PACKAGE_NAME)
                        } else {
                            value
                        }
                        transformations.forEach { (from, to) -> replaced = replaced.replace(from, to) }
                        if (replaced != value) element.setAttribute(name, replaced)
                    }
                }
            }
        }

        patchManifest()
        addSpoofingMetadata()
    }
}

// ──────────────────────────────────────────────────────────────────────────
// Extension bundling patch
// ──────────────────────────────────────────────────────────────────────────

/**
 * Bundles the extension classes (including GmsCoreSupportPatch.java) into the
 * patches file so the fingerprints above can patch the extension methods and
 * the patched app can call into the extension.
 */
fun nicovideoGmsCoreSupportExtensionPatch() = patch(
    name = "GmsCore support extension",
    description = "Bundles the extension used by the GmsCore support patch.",
) {
    compatibleWith(COMPATIBILITY_NICOVIDEO)

    extendWith("extensions/extension.mpe")

    execute {
        // The extension classes are bundled by extendWith; nothing to inject here.
    }
}
