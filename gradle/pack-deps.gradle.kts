// headless client companion mods for -Pmc (used by :bench and :package-cli)

repositories {
    maven("https://maven.fabricmc.net/") { name = "Fabric" }
}

val pack: Configuration = configurations.create("pack") { isTransitive = false }
val packNeoforge: Configuration = configurations.create("packNeoforge") { isTransitive = false }

val bundleBaritone = (findProperty("baritone_pack") as? String)?.toBooleanStrictOrNull() ?: true

dependencies {
    pack("net.fabricmc.fabric-api:fabric-api:${property("fabric_version")}")
    pack("net.fabricmc:fabric-language-kotlin:${property("kotlin_loader_version")}")
    if (bundleBaritone) pack("cabaletta:baritone-api-fabric:${property("baritone_version")}")

    // kff splits its maven coords into four jars that curseforge/modrinth normally bundle
    for (kff in listOf("kotlinforforge", "kfflang", "kfflib", "kffmod")) packNeoforge("thedarkcolour:$kff-neoforge:${property("kff_version")}")
    if (bundleBaritone) packNeoforge("cabaletta:baritone-api-neoforge:${property("baritone_version")}")
}
