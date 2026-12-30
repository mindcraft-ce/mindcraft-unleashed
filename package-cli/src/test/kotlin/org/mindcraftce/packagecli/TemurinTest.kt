package org.mindcraftce.packagecli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.Platform
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class TemurinTest {
    @Test
    fun buildsAdoptiumApiUrls() {
        assertEquals(
            "https://api.adoptium.net/v3/assets/latest/25/hotspot?architecture=x64&image_type=jre&os=linux&vendor=eclipse",
            Temurin.apiUrl(25, Platform.parse("linux-x64"))
        )
        assertTrue(Temurin.apiUrl(25, Platform.parse("macos-arm64")).contains("architecture=aarch64&image_type=jre&os=mac"))
        assertTrue(Temurin.apiUrl(25, Platform.parse("windows-x64")).contains("os=windows"))
    }

    @Test
    fun parsesLatestReleaseAsset() {
        val reply = """
            [{"release_name": "jdk-25.0.5+8",
              "binary": {"package": {
                "name": "OpenJDK25U-jre_x64_linux_hotspot_25.0.5_8.tar.gz",
                "link": "https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5%2B8/OpenJDK25U-jre_x64_linux_hotspot_25.0.5_8.tar.gz",
                "checksum": "6FAC98F0C8202EFC3135A9E9E42AA61963EC42D1C5CBB40CAF231E7B14A24EF6",
                "size": 61736206}}}]
        """.trimIndent()
        val build = Temurin.parse(reply)!!
        assertEquals("jdk-25.0.5+8", build.release)
        assertEquals("OpenJDK25U-jre_x64_linux_hotspot_25.0.5_8.tar.gz", build.file)
        assertEquals("6fac98f0c8202efc3135a9e9e42aa61963ec42d1c5cbb40caf231e7b14a24ef6", build.sha256)
    }

    @Test
    fun returnsNullForEmptyAssetsReply() {
        assertNull(Temurin.parse("[]"))
    }

    @Test
    fun findsJavaHomeInUnpackedArchives(@TempDir dir: Path) {
        val exe = if (Platform.current().windows) "java.exe" else "java"
        val flat = dir.resolve("linux/jdk-25.0.5+8-jre/bin").createDirectories()
        flat.resolve(exe).writeText("")
        assertEquals(dir.resolve("linux/jdk-25.0.5+8-jre"), Temurin.home(dir.resolve("linux")))

        val mac = dir.resolve("mac/jdk-25.0.5+8-jre/Contents/Home/bin").createDirectories()
        mac.resolve(exe).writeText("")
        assertEquals(dir.resolve("mac/jdk-25.0.5+8-jre/Contents/Home"), Temurin.home(dir.resolve("mac")))

        assertNull(Temurin.home(dir.resolve("missing")))
    }

    @Test
    fun unpacksWindowsBackslashZipsHandlesDuplicatesAndRejectsZipSlip(@TempDir dir: Path) {
        val zip = dir.resolve("win.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use {
            it.putNextEntry(ZipEntry("sub\\tool.exe"))
            it.write("v1".toByteArray())
            it.closeEntry()
            it.putNextEntry(ZipEntry("sub/tool.exe"))
            it.write("v2".toByteArray())
            it.closeEntry()
        }
        val out = dir.resolve("a/../out")
        out.createDirectories()
        Temurin.unpack(zip, out)
        assertEquals("v2", dir.resolve("out/sub/tool.exe").readText())

        val bad = dir.resolve("slip.zip")
        ZipOutputStream(Files.newOutputStream(bad)).use {
            it.putNextEntry(ZipEntry("..\\escape.exe"))
            it.write("nope".toByteArray())
            it.closeEntry()
        }
        assertThrows<PackageException> { Temurin.unpack(bad, dir.resolve("safe").createDirectories()) }

        // prefers System32\tar.exe on Windows when present
        val sysRoot = dir.resolve("Windows")
        val sysTar = sysRoot.resolve("System32").createDirectories().resolve("tar.exe").also { it.writeText("MZ") }
        assertEquals(sysTar.toString(), Temurin.tarExecutable(windows = true, systemRoot = sysRoot.toString()))
        assertEquals("tar", Temurin.tarExecutable(windows = false, systemRoot = sysRoot.toString()))
    }
}
