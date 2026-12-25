package ru.bruce.dispatcherinbox.update

import org.junit.Assert.*
import org.junit.Test

class UpdateValidationTest {
    private val hash = "ab".repeat(32)
    private val signer = "cd".repeat(32)
    private val manifest = UpdateManifest(9, "0.6.3", "https://updates.example/catching.apk", hash, UPDATE_PACKAGE, signer)
    private val installed = ApkIdentity(UPDATE_PACKAGE, 8, setOf(signer))
    private val candidate = ApkIdentity(UPDATE_PACKAGE, 9, setOf(signer))
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Ожидался отказ проверки") } catch (_: IllegalArgumentException) { }
    }

    @Test fun parsesCompleteManifestAndNormalizesDigest() {
        assertEquals(manifest, UpdateManifest.parse(manifest.toJson()))
        assertEquals(hash, UpdateManifest.parse(manifest.toJson().replace(hash, hash.uppercase())).sha256)
    }
    @Test fun rejectsInvalidManifest() {
        rejects { UpdateManifest.parse("{}") }
        rejects { UpdateManifest.parse(manifest.toJson().replace("https:", "http:")) }
        rejects { UpdateManifest.parse(manifest.toJson().replace(hash, "bad")) }
        rejects { UpdateManifest.parse(manifest.toJson().replace("\"versionCode\":9", "\"versionCode\":9.1")) }
        rejects { UpdateManifest.parse(manifest.toJson().replace("\"versionCode\":9", "\"versionCode\":\"9\"")) }
        rejects { UpdateManifest.parse(manifest.toJson().replace(UPDATE_PACKAGE, "wrong.package")) }
        rejects { UpdateManifest.parse(manifest.toJson().replace("\"versionCode\":9", "\"versionCode\":99999999999999999999999999")) }
        rejects { requireHttps("https://token@updates.example/manifest") }
    }
    @Test fun allowsNewMatchingApk() = UpdateValidation.requireValid(manifest, hash, installed, candidate)
    @Test fun rejectsBadHash() = rejects { UpdateValidation.requireValid(manifest, "ef".repeat(32), installed, candidate) }
    @Test fun rejectsWrongPackage() = rejects { UpdateValidation.requireValid(manifest, hash, installed, candidate.copy(packageName = "other")) }
    @Test fun rejectsWrongSigner() = rejects { UpdateValidation.requireValid(manifest, hash, installed, candidate.copy(signerSha256 = setOf(hash))) }
    @Test fun rejectsManifestSignerMismatch() = rejects { UpdateValidation.requireValid(manifest.copy(signerSha256 = hash), hash, installed, candidate) }
    @Test fun rejectsInstalledSignerMismatch() = rejects { UpdateValidation.requireValid(manifest, hash, installed.copy(signerSha256 = setOf(hash)), candidate) }
    @Test fun rejectsEmptySigner() = rejects { UpdateValidation.requireValid(manifest, hash, installed.copy(signerSha256 = emptySet()), candidate.copy(signerSha256 = emptySet())) }
    @Test fun rejectsSameAndOlderVersion() {
        rejects { UpdateValidation.requireValid(manifest.copy(versionCode = 8), hash, installed, candidate.copy(versionCode = 8)) }
        rejects { UpdateValidation.requireValid(manifest.copy(versionCode = 7), hash, installed, candidate.copy(versionCode = 7)) }
        rejects { UpdateValidation.requireValid(manifest, hash, installed, candidate.copy(versionCode = 10)) }
    }
    @Test fun code24UpdatesCode23ButCode21And23AreRejected() {
        val installed23 = installed.copy(versionCode = 23)
        val manifest24 = manifest.copy(versionCode = 24, versionName = "0.6.18")
        val candidate24 = candidate.copy(versionCode = 24)
        UpdateValidation.requireValid(manifest24, hash, installed23, candidate24)
        for (old in listOf(21L, 23L)) {
            rejects { UpdateValidation.requireValid(manifest24.copy(versionCode = old), hash, installed23, candidate24.copy(versionCode = old)) }
        }
        rejects { UpdateValidation.requireValid(manifest24, hash, installed23, candidate24.copy(signerSha256 = setOf(hash))) }
    }

    @Test fun advancesFrom24To25OnlyForMatchingApplicationAndCertificate() {
        val installed24 = installed.copy(versionCode = 24)
        val manifest25 = manifest.copy(versionCode = 25, versionName = "0.6.19")
        val candidate25 = candidate.copy(versionCode = 25)
        UpdateValidation.requireValid(manifest25, hash, installed24, candidate25)
        rejects { UpdateValidation.requireValid(manifest25, hash, installed24, candidate25.copy(signerSha256 = setOf(hash))) }
        rejects { UpdateValidation.requireValid(manifest25, hash, installed24, candidate25.copy(packageName = "other")) }
        rejects { UpdateValidation.requireValid(manifest25, hash, installed24.copy(versionCode = 25), candidate25) }
    }

    @Test fun mapsAllDownloadStatusesIncludingMissingAndUnknown() {
        assertEquals(UpdateStatus.DOWNLOADING, downloadStatus(1))
        assertEquals(UpdateStatus.DOWNLOADING, downloadStatus(2))
        assertEquals(UpdateStatus.PAUSED, downloadStatus(4))
        assertEquals(UpdateStatus.READY, downloadStatus(8))
        assertEquals(UpdateStatus.FAILED, downloadStatus(16))
        assertEquals(UpdateStatus.FAILED, downloadStatus(0))
        assertEquals(UpdateStatus.FAILED, downloadStatus(99))
    }
}
