/*
 * AL-SMILEPATCH - Morphe patches for Niconico
 * https://github.com/AioiLight/AL-SMILEPATCH
 *
 * Minimal replacement for the "gmsCorePackageQueriesPatch" that is imported by
 * the official morphe-patches GmsCoreSupportPatch.kt but not yet published in
 * the MorpheApp/morphe-patches repository. Written from scratch for
 * AL-SMILEPATCH (GPLv3).
 *
 * Adds Android package visibility (<queries>) entries for Google Play Services
 * and its GmsCore (microG) variants to the app manifest. Without these, on
 * Android 11+ every PackageManager lookup of the GMS packages done by the app
 * and by the bundled GmsCore extension fails with NameNotFoundException, which
 * breaks both the GMS availability checks inside the app and the
 * "GmsCore support" extension's detection of installed microG variants.
 *
 * Also adds android.permission.REQUEST_DELETE_PACKAGES so the user can be
 * offered to remove conflicting microG variants on Android 14+.
 */

package app.morphe.patches.all.misc.gms

import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml

/**
 * GMS packages the app and the extension must be able to see.
 *
 * - com.google.android.gms: official Google Play Services (root mount installs
 *   keep using it).
 * - app.revanced.android.gms: microG RE (the ReVanced / Morphe GmsCore fork),
 *   the vendor the "GmsCore support" patch targets.
 * - com.mgoogle.android.gms / org.microg.gms: legacy microG vendor packages,
 *   detected as conflicting installs by the extension.
 */
private val GMS_PACKAGES = setOf(
    "com.google.android.gms",
    "app.revanced.android.gms",
    "com.mgoogle.android.gms",
    "org.microg.gms",
    "org.microg.gms.ui",
)

@Suppress("unused")
val gmsCorePackageQueriesPatch = patch(
    name = "GmsCore package queries",
    description = "Adds package visibility for Google Play Services and GmsCore (microG) " +
        "variants, plus the permission to request uninstall of conflicting variants.",
    default = false,
) {
    finalize {
        resourceXml("AndroidManifest.xml").use { manifest ->
            // <queries> element: create it if the manifest does not declare one.
            val queries = manifest.elements("queries").firstOrNull()
                ?: manifest.root.appendChild("queries")

            GMS_PACKAGES.forEach { packageName ->
                // Avoid duplicates if a patch previously added the entry.
                val exists = queries.children("package")
                    .any { it.attribute("android:name") == packageName }
                if (!exists) {
                    queries.appendChild("package") {
                        setAttribute("android:name", packageName)
                    }
                }
            }

            // Allow the app to request uninstall of conflicting microG variants.
            val hasDeletePermission = manifest.elements("uses-permission")
                .any { it.attribute("android:name") == "android.permission.REQUEST_DELETE_PACKAGES" }
            if (!hasDeletePermission) {
                manifest.root.appendChild("uses-permission") {
                    setAttribute("android:name", "android.permission.REQUEST_DELETE_PACKAGES")
                }
            }
        }
    }
}
