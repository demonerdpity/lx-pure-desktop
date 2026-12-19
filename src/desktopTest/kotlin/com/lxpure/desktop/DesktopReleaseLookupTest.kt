package com.lxpure.desktop

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopReleaseLookupTest {
    @Test fun picksOnlyNewerFormalDesktopReleaseWithAnInstaller():Unit=runBlocking {
        val valid="""{"tag_name":"v0.4.10","draft":false,"prerelease":false,
            "html_url":"https://github.com/demonerdpity/lx-pure-desktop/releases/tag/v0.4.10",
            "assets":[{"name":"LXPureDeskKotlin-0.4.10-win-x64-Setup.exe"}]}"""
        val update=DesktopReleaseLookup { 200 to valid }.check("0.4.9")
        assertIs<DesktopReleaseLookup.Result.Available>(update)
        assertEquals("v0.4.10",update.tag)
        val innoSetup = valid.replace("LXPureDeskKotlin-0.4.10-win-x64-Setup.exe", "LXPureDesk-0.4.10-Setup.exe")
        assertIs<DesktopReleaseLookup.Result.Available>(DesktopReleaseLookup { 200 to innoSetup }.check("0.4.9"))
        assertSame(DesktopReleaseLookup.Result.Current,DesktopReleaseLookup{200 to valid}.check("0.4.11"))
        assertSame(DesktopReleaseLookup.Result.NoPublicRelease,DesktopReleaseLookup{404 to null}.check("0.4.9"))
        assertSame(DesktopReleaseLookup.Result.NoPublicRelease,DesktopReleaseLookup{200 to valid.replace(
            "prerelease\":false","prerelease\":true")}.check("0.4.9"))
        assertSame(DesktopReleaseLookup.Result.NoPublicRelease,DesktopReleaseLookup{200 to valid.replace(
            "win-x64-Setup.exe","android.apk")}.check("0.4.9"))
        assertSame(DesktopReleaseLookup.Result.NoPublicRelease,DesktopReleaseLookup{200 to valid.replace(
            "github.com/","github.com.lookalike.invalid/")}.check("0.4.9"))
        assertIs<DesktopReleaseLookup.Result.Unavailable>(DesktopReleaseLookup{429 to null}.check("0.4.9"))
    }
}
