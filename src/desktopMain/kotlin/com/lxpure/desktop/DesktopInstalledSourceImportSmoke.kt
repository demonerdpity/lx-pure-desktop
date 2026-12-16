package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScriptLinkImport
import com.lxpure.music.core.userapi.DesktopSourceLibrary
import com.sun.jna.Platform
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/** This packaged entry uses the same link-input action as the Compose source dialog. */
internal fun verifyInstalledDesktopLinkImport(address:String,verification:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    val isolated=Files.createTempDirectory("lx-installed-source-proof")
    val success=try {
        Files.writeString(verification,"TEST importing user-supplied HTTPS link with the installed application")
        val receipt=DesktopScriptLinkImport(DesktopSourceLibrary(isolated)).addDisabled(address)
        check(receipt.matched==1 && receipt.saved==1) {"The external link did not import exactly one source."}
        val reopened=DesktopSourceLibrary(isolated)
        val item=reopened.sources.value.single()
        check(!item.enabled && item.hosts.isEmpty() && reopened.active().isEmpty()) {
            "An imported external script must remain disabled and have no runtime permissions."
        }
        Files.writeString(verification,"PASS actual installed $DESKTOP_PREVIEW_VERSION HTTPS import: origin=${receipt.originHost}; saved=1; active=0; no script evaluation")
        true
    } catch(error:Exception) {
        Files.writeString(verification,"FAIL actual installed HTTPS import: "+(error.message?:error::class.simpleName))
        false
    } finally {
        isolated.toFile().deleteRecursively()
    }
    if(!success)exitProcess(74)
}
