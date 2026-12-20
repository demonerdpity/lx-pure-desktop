package com.lxpure.desktop

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopReleaseLookupTest {
    private val sha="a".repeat(64)
    private val setupName="LXPureDesk-0.6.8-Setup.exe"
    private val page="https://github.com/demonerdpity/lx-pure-desktop/releases/tag/v0.6.8"
    private val download="https://github.com/demonerdpity/lx-pure-desktop/releases/download/v0.6.8/$setupName"
    private val cdn="https://release-assets.githubusercontent.com/github-production-release-asset/1498870059/abc?sp=r&sig=x"

    private class FakeFetcher(
        var api:suspend ()->ReleaseHttp={ReleaseHttp(404)},
        var redirect:suspend ()->ReleaseHttp={ReleaseHttp(404)},
        var assets:suspend (String)->ReleaseHttp={ReleaseHttp(404)},
        var head:suspend (String)->ReleaseHttp={ReleaseHttp(404)}
    ):ReleaseFetcher {
        override suspend fun apiLatest()=api()
        override suspend fun latestRedirect()=redirect()
        override suspend fun expandedAssets(tag:String)=assets(tag)
        override suspend fun headAsset(url:String)=head(url)
    }

    private fun apiJson(
        tag:String="v0.6.8",
        name:String="LXPureDesk-${tag.removePrefix("v")}-Setup.exe",
        url:String="https://github.com/demonerdpity/lx-pure-desktop/releases/download/$tag/$name",
        size:Long=1024,
        digest:String?="sha256:$sha",
        draft:Boolean=false,
        prerelease:Boolean=false,
        htmlUrl:String="https://github.com/demonerdpity/lx-pure-desktop/releases/tag/$tag"
    ):String {
        val version=tag.removePrefix("v")
        val digestField=if(digest==null) "" else ""","digest":"$digest""""
        return """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"html_url":"$htmlUrl",
            "assets":[
              {"name":"LXPureDeskKotlin-$version-windows-x64-portable.zip",
               "browser_download_url":"https://github.com/demonerdpity/lx-pure-desktop/releases/download/$tag/portable.zip",
               "size":100,"digest":"sha256:${"b".repeat(64)}"},
              {"name":"$name","browser_download_url":"$url","size":$size$digestField}
            ]}"""
    }

    private fun htmlAssets(
        tag:String="v0.6.8",
        name:String="LXPureDesk-${tag.removePrefix("v")}-Setup.exe",
        digest:String?=sha,
        href:String="/demonerdpity/lx-pure-desktop/releases/download/$tag/$name"
    ):String {
        val digestMarkup=if(digest==null) "" else
            """<span class="Truncate-text">sha256:$digest</span>
               <clipboard-copy value="sha256:$digest">copy</clipboard-copy>"""
        return """<div data-view-component="true" class="Box"><ul data-view-component="true">
            <li data-view-component="true" class="Box-row d-flex flex-column flex-md-row">
              <a href="$href" rel="nofollow" data-turbo="false"><span class="text-bold">$name</span></a>
              $digestMarkup
              <span>176 MB</span>
            </li>
            <li class="Box-row"><a href="/demonerdpity/lx-pure-desktop/releases/download/$tag/portable.zip">portable</a></li>
            </ul></div>"""
    }

    private fun htmlFetcher(tag:String="v0.6.8",digest:String?=sha,headSize:Long=4096L):FakeFetcher {
        val name="LXPureDesk-${tag.removePrefix("v")}-Setup.exe"
        return FakeFetcher(
            api={ReleaseHttp(403,body="""{"message":"API rate limit exceeded"}""")},
            redirect={ReleaseHttp(302,location="https://github.com/demonerdpity/lx-pure-desktop/releases/tag/$tag")},
            assets={requested->assertEquals(tag,requested);ReleaseHttp(200,body=htmlAssets(tag,name,digest))},
            head={url->
                if(url=="https://github.com/demonerdpity/lx-pure-desktop/releases/download/$tag/$name")
                    ReleaseHttp(302,location=cdn)
                else if(url==cdn) ReleaseHttp(200,contentLength=headSize)
                else ReleaseHttp(404)
            }
        )
    }

    @Test fun picksOnlyNewerFormalDesktopReleaseWithAnInstaller():Unit=runBlocking {
        val api=FakeFetcher(api={ReleaseHttp(200,body=apiJson())})
        val update=DesktopReleaseLookup(api).check("0.6.7")
        val available=assertIs<DesktopReleaseLookup.Result.Available>(update)
        assertEquals("v0.6.8",available.tag)
        assertEquals(page,available.page.toString())
        assertEquals(setupName,available.installer.name)
        assertEquals(download,available.installer.url)
        assertEquals(1024L,available.installer.size)
        assertEquals(sha,available.installer.sha256)
        assertSame(DesktopReleaseLookup.Result.Current,DesktopReleaseLookup(api).check("0.6.8"))
        assertSame(DesktopReleaseLookup.Result.Current,DesktopReleaseLookup(api).check("0.6.9"))
    }

    @Test fun parsesRealGitHubExpandedAssetsFragment():Unit {
        val assets=parseExpandedAssets(htmlAssets("v0.6.7","LXPureDesk-0.6.7-Setup.exe"),"v0.6.7")
        assertNotNull(assets)
        assertEquals(2,assets.size)
        assertEquals(HtmlAsset("LXPureDesk-0.6.7-Setup.exe",
            "https://github.com/demonerdpity/lx-pure-desktop/releases/download/v0.6.7/LXPureDesk-0.6.7-Setup.exe",sha),assets[0])
        assertEquals(HtmlAsset("portable.zip",
            "https://github.com/demonerdpity/lx-pure-desktop/releases/download/v0.6.7/portable.zip",null),assets[1])
    }

    @Test fun rateLimitedApiFallsBackToOfficialRedirectAndExpandedAssets():Unit=runBlocking {
        var headUrl:String?=null
        var headCdn:String?=null
        val fetcher=FakeFetcher(
            api={ReleaseHttp(403,body="""{"message":"API rate limit exceeded"}""")},
            redirect={ReleaseHttp(302,location=page)},
            assets={tag->assertEquals("v0.6.8",tag);ReleaseHttp(200,body=htmlAssets(tag))},
            head={url->
                if(url==download) {headUrl=url;ReleaseHttp(302,location=cdn)}
                else if(url==cdn) {headCdn=url;ReleaseHttp(200,contentLength=4096)}
                else ReleaseHttp(404)
            }
        )
        val update=DesktopReleaseLookup(fetcher).check("0.6.7")
        val available=assertIs<DesktopReleaseLookup.Result.Available>(update)
        assertEquals("v0.6.8",available.tag)
        assertEquals(download,available.installer.url)
        assertEquals(4096L,available.installer.size)
        assertEquals(sha,available.installer.sha256)
        assertEquals(download,headUrl)
        assertEquals(cdn,headCdn)
    }

    @Test fun staleApiLosesToNewerOfficialLatestRedirect():Unit=runBlocking {
        val stale=FakeFetcher(
            api={ReleaseHttp(200,body=apiJson(tag="v0.6.7",name="LXPureDesk-0.6.7-Setup.exe",
                url="https://github.com/demonerdpity/lx-pure-desktop/releases/download/v0.6.7/LXPureDesk-0.6.7-Setup.exe",size=512,
                htmlUrl="https://github.com/demonerdpity/lx-pure-desktop/releases/tag/v0.6.7"))},
            redirect={ReleaseHttp(302,location=page)},
            assets={ReleaseHttp(200,body=htmlAssets("v0.6.8"))},
            head={url->if(url==download)ReleaseHttp(302,location=cdn) else ReleaseHttp(200,contentLength=2048)}
        )
        val available=assertIs<DesktopReleaseLookup.Result.Available>(DesktopReleaseLookup(stale).check("0.6.7"))
        assertEquals("v0.6.8",available.tag)
        assertEquals(2048L,available.installer.size)
    }

    @Test fun anomalousApiFallsBackToOfficialHtmlRelease():Unit=runBlocking {
        val available=assertIs<DesktopReleaseLookup.Result.Available>(DesktopReleaseLookup(htmlFetcher()).check("0.6.7"))
        assertEquals("v0.6.8",available.tag)
    }

    @Test fun rejectsDraftPrereleaseAndDowngrade():Unit=runBlocking {
        val draft=FakeFetcher(api={ReleaseHttp(200,body=apiJson(draft=true))})
        assertSame(DesktopReleaseLookup.Result.NoPublicRelease,DesktopReleaseLookup(draft).check("0.6.7"))
        val prerelease=FakeFetcher(api={ReleaseHttp(200,body=apiJson(prerelease=true))})
        assertSame(DesktopReleaseLookup.Result.NoPublicRelease,DesktopReleaseLookup(prerelease).check("0.6.7"))
        val suffixed=FakeFetcher(api={ReleaseHttp(200,body=apiJson(tag="v0.6.8-beta.1"))})
        val rejected=DesktopReleaseLookup(suffixed).check("0.6.7")
        assertFalse(rejected is DesktopReleaseLookup.Result.Available)
        assertFalse(rejected is DesktopReleaseLookup.Result.AssetsPending)
        val older=FakeFetcher(api={ReleaseHttp(200,body=apiJson(tag="v0.6.7",name="LXPureDesk-0.6.7-Setup.exe",
            url="https://github.com/demonerdpity/lx-pure-desktop/releases/download/v0.6.7/LXPureDesk-0.6.7-Setup.exe",
            htmlUrl="https://github.com/demonerdpity/lx-pure-desktop/releases/tag/v0.6.7"))})
        assertSame(DesktopReleaseLookup.Result.Current,DesktopReleaseLookup(older).check("0.6.8"))
    }

    @Test fun distinguishesMissingAssetsFromCurrentAndUnavailable():Unit=runBlocking {
        val missing=FakeFetcher(api={ReleaseHttp(200,body=apiJson(name="portable.zip"))})
        val pending=assertIs<DesktopReleaseLookup.Result.AssetsPending>(DesktopReleaseLookup(missing).check("0.6.7"))
        assertEquals("v0.6.8",pending.tag)
        assertEquals(page,pending.page.toString())
        assertTrue("安装包" in pending.detail)
        val limited=FakeFetcher(api={ReleaseHttp(429)},redirect={ReleaseHttp(429)})
        val unavailable=assertIs<DesktopReleaseLookup.Result.Unavailable>(DesktopReleaseLookup(limited).check("0.6.7"))
        assertTrue(unavailable.rateLimited)
        assertTrue("限流" in unavailable.message)
        val offline=FakeFetcher(api={throw IOException("offline")},redirect={throw IOException("offline")})
        val network=assertIs<DesktopReleaseLookup.Result.Unavailable>(DesktopReleaseLookup(offline).check("0.6.7"))
        assertFalse(network.rateLimited)
        assertTrue("无法连接 GitHub" in network.message)
    }

    @Test fun missingDigestOrMaliciousUrlKeepsManualReportsOnly():Unit=runBlocking {
        val noDigest=FakeFetcher(api={ReleaseHttp(200,body=apiJson(digest=null))})
        val digestPending=assertIs<DesktopReleaseLookup.Result.AssetsPending>(DesktopReleaseLookup(noDigest).check("0.6.7"))
        assertTrue("SHA-256" in digestPending.detail)
        var headCalls=0
        val mirror=FakeFetcher(
            api={ReleaseHttp(200,body=apiJson(url="https://mirror.evil.example/$setupName"))},
            head={headCalls++;ReleaseHttp(200,contentLength=1024)}
        )
        val mirrorPending=assertIs<DesktopReleaseLookup.Result.AssetsPending>(DesktopReleaseLookup(mirror).check("0.6.7"))
        assertTrue("官方校验" in mirrorPending.detail)
        assertEquals(0,headCalls)
        val badPage=FakeFetcher(api={ReleaseHttp(200,body=apiJson(
            htmlUrl="https://github.com.evil.example/demonerdpity/lx-pure-desktop/releases/tag/v0.6.8"))})
        val badPageResult=DesktopReleaseLookup(badPage).check("0.6.7")
        assertFalse(badPageResult is DesktopReleaseLookup.Result.Available)
        assertFalse(badPageResult is DesktopReleaseLookup.Result.AssetsPending)
    }

    @Test fun rejectsUnsafeRedirectsAndOversizeAssets():Unit=runBlocking {
        val evil=htmlFetcher()
        evil.head={ReleaseHttp(302,location="https://evil.example/$setupName")}
        val redirectPending=assertIs<DesktopReleaseLookup.Result.AssetsPending>(DesktopReleaseLookup(evil).check("0.6.7"))
        assertTrue("官方校验" in redirectPending.detail)
        val oversized=htmlFetcher(headSize=MAX_INSTALLER_BYTES+1)
        val sizePending=assertIs<DesktopReleaseLookup.Result.AssetsPending>(DesktopReleaseLookup(oversized).check("0.6.7"))
        assertTrue("大小异常" in sizePending.detail)
        var headCalls=0
        val hugeApi=FakeFetcher(api={ReleaseHttp(200,body=apiJson(size=MAX_INSTALLER_BYTES+1))},
            head={headCalls++;ReleaseHttp(200,contentLength=1024)})
        assertIs<DesktopReleaseLookup.Result.AssetsPending>(DesktopReleaseLookup(hugeApi).check("0.6.7"))
        assertEquals(0,headCalls)
        assertNull(resolveOfficialAssetRedirect(download,"https://evil.example/payload.exe","v0.6.8",setupName))
        assertNull(resolveOfficialAssetRedirect(download,"http://release-assets.githubusercontent.com/a","v0.6.8",setupName))
        assertNull(resolveOfficialAssetRedirect(download,"https://github.com/demonerdpity/other/releases/download/v0.6.8/$setupName","v0.6.8",setupName))
        assertEquals(cdn,resolveOfficialAssetRedirect(download,cdn,"v0.6.8",setupName))
        assertFalse(isOfficialInstallerUrl("v0.6.8",setupName,"https://github.com/demonerdpity/lx-pure-desktop/releases/download/v0.6.8/../../evil.exe"))
        assertFalse(isOfficialInstallerUrl("v0.6.8",setupName,"https://github.com.evil.example/demonerdpity/lx-pure-desktop/releases/download/v0.6.8/$setupName"))
        assertFalse(isOfficialInstallerUrl("v0.6.8-beta.1",setupName,download))
    }

    private class FakeDownloadTransport(private val handler:(String)->DownloadResponse):UpdateDownloadTransport {
        val requests=mutableListOf<String>()
        override suspend fun <T> get(
            url:String,
            block:suspend (status:Int,location:String?,contentLength:Long?,body:InputStream?)->T
        ):T {
            requests.add(url)
            val response=handler(url)
            return block(response.status,response.location,response.contentLength,
                response.bytes?.let{ByteArrayInputStream(it)})
        }
    }
    private data class DownloadResponse(
        val status:Int,
        val bytes:ByteArray?=null,
        val location:String?=null,
        val contentLength:Long?=bytes?.size?.toLong()
    )

    private fun bytesDigest(bytes:ByteArray):String=sha256Hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun installer(
        bytes:ByteArray,
        size:Long=bytes.size.toLong(),
        sha:String=bytesDigest(bytes),
        url:String=download,
        tag:String="v0.6.8"
    ):ReleaseInstaller=ReleaseInstaller(tag,setupInstallerName(tag)!!,url,size,sha)

    @Test fun downloadsVerifiedOfficialInstallerThroughRedirect():Unit=runBlocking {
        val bytes="official installer payload".toByteArray()
        val installer=installer(bytes)
        val transport=FakeDownloadTransport{url->when(url) {
            installer.url->DownloadResponse(302,location=cdn)
            cdn->DownloadResponse(200,bytes=bytes)
            else->DownloadResponse(404)
        }}
        val tempRoot=Files.createTempDirectory("lx-update-download-test")
        val progress=mutableListOf<Long>()
        val downloader=DesktopUpdateDownloader(transport){Files.createTempDirectory(tempRoot,"lx-update-")}
        val file=downloader.download(installer){done,total->
            assertEquals(installer.size,total)
            progress.add(done)
        }
        assertEquals(installer.name,file.fileName.toString())
        assertContentEquals(bytes,Files.readAllBytes(file))
        assertEquals(listOf(installer.url,cdn),transport.requests)
        assertEquals(bytes.size.toLong(),progress.last())
        assertTrue(verifyInstallerFile(file,installer))
        cleanupDownloadFile(file)
        assertFalse(Files.exists(file))
    }

    @Test fun checksumSizeAndMaliciousRedirectFailuresRemovePartialFiles():Unit=runBlocking {
        val bytes="official installer payload".toByteArray()
        val tempRoot=Files.createTempDirectory("lx-update-failure-test")
        fun downloader(transport:UpdateDownloadTransport)=
            DesktopUpdateDownloader(transport){Files.createTempDirectory(tempRoot,"lx-update-")}
        val badSha=installer(bytes,sha="0".repeat(64))
        val checksum=runCatching{
            downloader(FakeDownloadTransport{DownloadResponse(200,bytes=bytes)}).download(badSha)
        }.exceptionOrNull()
        assertIs<IOException>(checksum)
        assertTrue("SHA-256" in checksum.message.orEmpty())
        assertEquals(0L,Files.list(tempRoot).use{it.count()})
        val badSize=installer(bytes,size=bytes.size+1L)
        val sizeError=runCatching{
            downloader(FakeDownloadTransport{DownloadResponse(200,bytes=bytes,contentLength=null)}).download(badSize)
        }.exceptionOrNull()
        assertIs<IOException>(sizeError)
        assertTrue("大小" in sizeError.message.orEmpty())
        assertEquals(0L,Files.list(tempRoot).use{it.count()})
        val redirectTransport=FakeDownloadTransport{DownloadResponse(302,location="https://evil.example/payload.exe")}
        val redirectError=runCatching{downloader(redirectTransport).download(installer(bytes))}.exceptionOrNull()
        assertIs<IOException>(redirectError)
        assertTrue("官方校验" in redirectError.message.orEmpty())
        assertEquals(listOf(download),redirectTransport.requests)
        assertEquals(0L,Files.list(tempRoot).use{it.count()})
        val malicious=installer(bytes,url="https://evil.example/$setupName")
        val maliciousTransport=FakeDownloadTransport{error("must not request")}
        val maliciousError=runCatching{downloader(maliciousTransport).download(malicious)}.exceptionOrNull()
        assertIs<IllegalArgumentException>(maliciousError)
        assertTrue(maliciousTransport.requests.isEmpty())
    }

    @Test fun cancellingDownloadRemovesTempDirectory():Unit=runBlocking {
        val bytes=ByteArray(200*1024){1}
        val installer=installer(bytes)
        val tempRoot=Files.createTempDirectory("lx-update-cancel-test")
        val transport=FakeDownloadTransport{DownloadResponse(200,bytes=bytes,contentLength=installer.size)}
        val downloader=DesktopUpdateDownloader(transport){Files.createTempDirectory(tempRoot,"lx-update-")}
        lateinit var job:Job
        val cancelled=AtomicBoolean(false)
        val outcome=runCatching{
            coroutineScope {
                job=coroutineContext.job
                downloader.download(installer){_,_->
                    if(cancelled.compareAndSet(false,true)) job.cancel()
                }
            }
        }
        assertIs<CancellationException>(outcome.exceptionOrNull())
        assertEquals(0L,Files.list(tempRoot).use{it.count()})
    }

    @Test fun explicitInstallRechecksDigestAndGuardsPortableRuntime():Unit {
        val bytes="official installer payload".toByteArray()
        val installer=installer(bytes)
        val root=Files.createTempDirectory("lx-update-install-test")
        val file=root.resolve(installer.name)
        Files.write(file,bytes)
        assertTrue(verifyInstallerFile(file,installer))
        var launched=false
        launchInstaller(file,installer,portable=false,windows=true){launched=true}
        assertTrue(launched)
        launched=false
        assertFailsWith<IllegalStateException>{
            launchInstaller(file,installer,portable=true,windows=true){launched=true}
        }
        assertFalse(launched)
        val tampered=root.resolve("tampered.exe")
        val sameSize=bytes.copyOf().also{it[0]=(it[0].toInt()+1).toByte()}
        Files.write(tampered,sameSize)
        assertFalse(verifyInstallerFile(tampered,installer))
        assertFailsWith<IllegalStateException>{
            launchInstaller(tampered,installer,portable=false,windows=true){launched=true}
        }
        assertFalse(launched)
    }

    @Test fun detectsInstalledVersusPortableRuntime():Unit {
        val root=Files.createTempDirectory("lx-update-portable-test")
        val installRoot=Files.createDirectories(root.resolve("LXPureDeskKotlin"))
        val installedExe=installRoot.resolve("LXPureDeskKotlin.exe")
        Files.write(installedExe,byteArrayOf())
        assertFalse(isPortableRuntime(installedExe.toString(),root.toString()))
        val programsRoot=Files.createDirectories(root.resolve("Programs").resolve("LXPureDeskKotlin"))
        val programsExe=programsRoot.resolve("LXPureDeskKotlin.exe")
        Files.write(programsExe,byteArrayOf())
        assertFalse(isPortableRuntime(programsExe.toString(),root.toString()))
        val custom=Files.createDirectories(root.resolve("custom"))
        val customExe=custom.resolve("LXPureDeskKotlin.exe")
        Files.write(customExe,byteArrayOf())
        assertTrue(isPortableRuntime(customExe.toString(),root.toString()))
        Files.write(custom.resolve("unins000.exe"),byteArrayOf())
        assertFalse(isPortableRuntime(customExe.toString(),root.toString()))
        assertTrue(isPortableRuntime(null,root.toString()))
    }
}
