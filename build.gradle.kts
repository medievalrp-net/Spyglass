plugins {
    base
    // Aggregates module publications and uploads them to the Maven Central
    // Portal. Only :spyglass-api is included (see the dependencies block below),
    // so spyglass-core / spyglass / spyglass-velocity stay unpublished GPL
    // internals. Publish task: publishAggregationToCentralPortal.
    id("com.gradleup.nmcp.aggregation") version "1.6.1"
}

nmcpAggregation {
    // Root project "Spyglass" and module "spyglass" collide under nmcp's
    // case-insensitive duplicate-name guard. We aggregate exactly one project
    // by path (:spyglass-api) below, so the name overlap is harmless here.
    allowDuplicateProjectNames.set(true)
    centralPortal {
        username = System.getenv("CENTRAL_PORTAL_USERNAME")
        password = System.getenv("CENTRAL_PORTAL_PASSWORD")
        // AUTOMATIC: the release job publishes without a human clicking
        // "Publish" in the Portal. Was USER_MANAGED, which uploaded and
        // validated but stopped there - the job still went green, so 1.0.8,
        // 1.0.9 and 1.0.10 stranded and Central served 1.0.7 from 2026-07-08
        // until someone noticed. Central releases are immutable, so the
        // tradeoff is that a bad version can't be pulled back; the release
        // only runs on a version bump reaching main, the gate we do watch.
        publishingType = "AUTOMATIC"
        // Without this, AUTOMATIC alone does NOT mean the job confirms
        // publication. nmcp 1.6.1 defaults publishingTimeout to 0, and its
        // AUTOMATIC branch is guarded on `isPositive`, so it skips the wait
        // for PUBLISHED, logs "deployment is publishing... Check the central
        // portal UI" and exits 0. That is the same trust-the-green-job hole
        // that stranded the three releases above, one step further along.
        // A positive timeout makes the task block until Central reports
        // PUBLISHED and fail otherwise. If it ever times out on a deployment
        // that did land, republish by id with publish-central.yml rather than
        // lowering this back to zero.
        publishingTimeout = java.time.Duration.ofMinutes(30)
    }
}

dependencies {
    nmcpAggregation(project(":spyglass-api"))
}

// The Paper API each target compiles against. The GUI library only uses the
// Bukkit API, so a build also runs on every newer target here; Paper refuses
// a plugin whose api-version (the target) is newer than the server, so the
// 26.1.2 build is the one that covers all of them. It is the default and the
// only one released; the others just compile and test against newer APIs.
val releaseTarget = "26.1.2"
val minecraftTarget = providers.gradleProperty("minecraftTarget").getOrElse(releaseTarget)
val targets = mapOf(
    "26.1.2" to "26.1.2.build.74-stable",
    "26.2" to "26.2.build.129-stable",
    "26.3" to "26.3.build.38-alpha",
    "26.4" to "26.4.build.71-alpha",
    "26.4.1" to "26.4.1.build.75-alpha",
)
val paperApiVersion = targets[minecraftTarget]
    ?: error("Unsupported minecraftTarget '$minecraftTarget'; choose ${targets.keys}")
extra["minecraftTarget"] = minecraftTarget
extra["supportedMinecraft"] = targets.keys.dropWhile { it != minecraftTarget }.joinToString(",")
val baseVersion = providers.gradleProperty("version").get()
// The released build carries the plain version; the others keep a
// -mc<target> suffix so their jars can't be mistaken for a release.
val targetVersion = if (minecraftTarget == releaseTarget) baseVersion
    else baseVersion.removeSuffix("-SNAPSHOT") + "-mc$minecraftTarget" +
        if (baseVersion.endsWith("-SNAPSHOT")) "-SNAPSHOT" else ""
val velocityApiVersion = "3.4.0-SNAPSHOT"
val mongoDriverVersion = "5.5.0"
val clickhouseClientVersion = "0.9.8"
val sqliteJdbcVersion = "3.50.1.0"
// MariaDB Connector/J (LGPL-2.1) speaks both the MariaDB and MySQL wire
// protocols, so one driver serves backend = "mariadb" and "mysql" alike.
val mariaDbDriverVersion = "3.5.6"
val configurateVersion = "4.2.0"
val cloudMinecraftVersion = "2.0.1"
val cloudCoreVersion = "2.0.0"
val picocliVersion = "4.7.6"
val junitVersion = "5.13.4"
val assertjVersion = "3.27.6"
val mockitoVersion = "5.20.0"
val testcontainersVersion = "1.21.3"
val jetbrainsAnnotationsVersion = "26.0.2"
val faweVersion = "2.15.2"
val worldeditVersion = "7.4.5"
val plotsquaredVersion = "7.6.1"
val bstatsVersion = "3.2.1"
// DevNatan's inventory-framework. Bukkit-API only, so one release covers every
// supported Minecraft version; 3.7.x needs FoliaLib from repo.tcoded.com.
val inventoryFrameworkVersion = "3.7.2"

// True when a Docker daemon is reachable. Used to warn (not fail) when the
// Testcontainers store ITs will assume-skip, so a no-Docker `check` isn't
// mistaken for full verification.
fun dockerIsAvailable(): Boolean = try {
    val process = ProcessBuilder("docker", "info")
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    if (process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
        process.exitValue() == 0
    } else {
        process.destroyForcibly()
        false
    }
} catch (ex: Exception) {
    false
}

allprojects {
    group = providers.gradleProperty("group").get()
    version = targetVersion
    layout.buildDirectory.set(layout.projectDirectory.dir("build/mc$minecraftTarget"))

    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}

subprojects {
    apply(plugin = "jacoco")
    extensions.configure<JacocoPluginExtension> { toolVersion = "0.8.14" }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // The Testcontainers store ITs assume-skip when Docker is absent, so
        // a green `check` without Docker is NOT full verification - a silence
        // that once masked real bugs (issue #15). Make it loud: if this
        // module has *IT tests and Docker isn't reachable, warn.
        doFirst {
            val hasIntegrationTests =
                !project.fileTree("src/test/java") { include("**/*IT.java") }.files.isEmpty()
            if (hasIntegrationTests && !dockerIsAvailable()) {
                logger.warn(
                    "WARNING: Docker not reachable - the Testcontainers store ITs in " +
                        "'${project.name}' will be SKIPPED. `check` passing is NOT full " +
                        "verification; start Docker to run them."
                )
            }
        }
    }
    tasks.withType<JacocoReport>().configureEach {
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
    }
    tasks.withType<JacocoCoverageVerification>().configureEach {
        violationRules {
            rule {
                element = "BUNDLE"
                limit {
                    counter = "LINE"
                    // No-Docker regression floor, sized just below the
                    // coverage `check` produces WITHOUT Docker: the store
                    // ITs (Mongo/ClickHouse via Testcontainers) assume-skip
                    // when Docker is absent, so the floor must hold for the
                    // leaner no-Docker run. A run WITH Docker covers much
                    // more (e.g. spyglass-core ~77% LINE vs the no-Docker
                    // baseline) and clears the floor with room to spare.
                    // Final v1.0.0 targets remain 0.90 api / 0.80 plugin
                    // (docs/report/gap/plan/plan.md §6.0).
                    minimum = when (project.name) {
                        // No ITs here, so the floor tracks real measured
                        // coverage (~26% LINE).
                        "spyglass-api" -> 0.24.toBigDecimal()
                        // Most of spyglass-core's coverage comes from the
                        // Docker-gated store ITs; this is the no-Docker
                        // baseline, kept conservative so a green no-Docker
                        // `check` doesn't trip on the ITs being skipped.
                        // Raise once no-Docker coverage is measured on a
                        // Docker-less runner.
                        // The CoreProtect import engine (source/mapping/
                        // pipeline/world/sink under plugin.importer) moved
                        // in here from spyglass-importer along with its
                        // well-covered unit tests, so no-Docker coverage
                        // is now comfortably above this floor — left
                        // unchanged rather than tightened, per the same
                        // "raise once measured on a Docker-less runner"
                        // reasoning as above.
                        "spyglass-core" -> 0.20.toBigDecimal()
                        // Two undo-stack ITs are Docker-gated; same
                        // no-Docker-baseline reasoning as spyglass-core.
                        "spyglass" -> 0.20.toBigDecimal()
                        // Proxy module is read-only and thin (just a
                        // command + renderer + parser); no floor until
                        // its test suite stabilises.
                        "spyglass-velocity" -> 0.00.toBigDecimal()
                        // Importer is a standalone CLI wrapper now; the
                        // SqliteSource/mapper engine tests that used to
                        // justify raising this floor moved to
                        // spyglass-core (they cover code that now lives
                        // there). What remains here is Main/cli/bench/
                        // validate/ClickHouseSink, which has no unit
                        // tests of its own yet.
                        "spyglass-importer" -> 0.00.toBigDecimal()
                        else -> 0.00.toBigDecimal()
                    }
                }
            }
        }
    }
    tasks.matching { it.name == "check" }.configureEach {
        dependsOn("jacocoTestCoverageVerification")
    }
}

tasks.register<Exec>("regression") {
    group = "verification"
    description = "Runs the Spyglass regression harness (requires ../RP_Server up)."
    dependsOn("deployToRpServer")
    workingDir = rootProject.rootDir
    commandLine = listOf("python3", "docker/regression/run.py")
}

tasks.register("deployToRpServer") {
    group = "deployment"
    description = "Builds the lean plugin jar and copies it to ../RP_Server/plugins/Spyglass.jar."
    dependsOn(":spyglass:leanJar")
    doLast {
        val pluginProject = project(":spyglass")
        val candidate = pluginProject.layout.buildDirectory
            .file("libs/Spyglass-${pluginProject.version}.jar")
            .get().asFile
        require(candidate.exists()) { "Expected built jar at $candidate but did not find one." }
        val destination = rootProject.layout.projectDirectory
            .dir("../RP_Server/plugins").file("Spyglass.jar").asFile
        destination.parentFile.mkdirs()
        candidate.copyTo(destination, overwrite = true)
        println("Deployed ${candidate.name} -> $destination")
    }
}

extra.apply {
    set("paperApiVersion", paperApiVersion)
    set("velocityApiVersion", velocityApiVersion)
    set("mongoDriverVersion", mongoDriverVersion)
    set("clickhouseClientVersion", clickhouseClientVersion)
    set("sqliteJdbcVersion", sqliteJdbcVersion)
    set("mariaDbDriverVersion", mariaDbDriverVersion)
    set("configurateVersion", configurateVersion)
    set("cloudMinecraftVersion", cloudMinecraftVersion)
    set("cloudCoreVersion", cloudCoreVersion)
    set("picocliVersion", picocliVersion)
    set("junitVersion", junitVersion)
    set("assertjVersion", assertjVersion)
    set("mockitoVersion", mockitoVersion)
    set("testcontainersVersion", testcontainersVersion)
    set("jetbrainsAnnotationsVersion", jetbrainsAnnotationsVersion)
    set("faweVersion", faweVersion)
    set("worldeditVersion", worldeditVersion)
    set("plotsquaredVersion", plotsquaredVersion)
    set("bstatsVersion", bstatsVersion)
    set("inventoryFrameworkVersion", inventoryFrameworkVersion)
}
