package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.application.SourcePackageRuntime
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.stores.SourcePackageStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectState
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectStep
import app.mangahappiness.domain.models.source.lifecycle.RuntimePackageEffect
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.domain.models.source.lifecycle.SourceRevisionUsage
import app.mangahappiness.domain.models.source.repository.SourceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class SourceLifecycleRecoveryTest {
    @TempDir lateinit var directory: Path

    private fun source(version: String = "1.1.0") =
        AvailableSource(
            SourceDescriptor("source", "Controlled", "pt-br", version, emptyMap()),
            1,
            1,
            "b".repeat(64),
            10,
            true,
            null,
            true,
            SourcePackageReference("{}"),
        )

    @Test
    fun `an SDK downgrade while an update waits preserves the installed source`() {
        val database = PersistenceFixture(directory.resolve("sdk-downgrade.sqlite"))
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val repository = storage.registerRepository(SourceRepository("repo", "https://example.test/index.json", 1))
        val installed = storage.installation("source")!!
        storage.replaceInstallation(
            installed.copy(repositoryId = repository.id, originUrl = repository.url, originKind = SourceOriginKind.REPOSITORY),
            installed.revision,
        )
        val refresh = storage.beginRefresh(repository.id, 2)!!
        val target = source().let { it.copy(descriptor = it.descriptor.copy(minimumSdk = "1.1.0")) }
        storage.completeRefresh(repository.id, refresh.queryRevision, listOf(target), 3)
        val offer = storage.offers().single()
        val runtime = ControlledPackages(installed.source)
        var sdk = "1.1.0"
        val lifecycle =
            SourceLifecycleService(storage, storage, runtime, BusinessRepositories(database), ControlledPackageStore, activeSdk = { sdk })
        lifecycle.update("source", installed.revision, offer.id, offer.catalogRevision, "update")
        sdk = "1.0.0"
        lifecycle.reconcile()
        assertEquals(SourceOperationPhase.FAILED, lifecycle.operation("update").phase)
        assertEquals("SOURCE_NEEDS_NEWER_APP", lifecycle.operation("update").errorCode)
        assertEquals(installed.revision, storage.installation("source")!!.revision)
        assertEquals(0, runtime.activations)
    }

    @Test
    fun `restart after durable intent and lost activation response confirms effective version before releasing gate`() {
        val path = directory.resolve("business.sqlite")
        val database = PersistenceFixture(path)
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val repository = storage.registerRepository(SourceRepository("repo", "https://example.test/index.json", 1))
        storage.replaceInstallation(
            storage
                .installation(
                    "source",
                )!!
                .copy(repositoryId = repository.id, originUrl = repository.url, originKind = SourceOriginKind.REPOSITORY),
            "fixture-a",
        )
        val refresh = storage.beginRefresh(repository.id, 2)!!
        storage.completeRefresh(repository.id, refresh.queryRevision, listOf(source()), 3)
        val offer = storage.offers().single()
        val runtime = ControlledPackages(source())
        runtime.lostActivation = true
        var lifecycle = SourceLifecycleService(storage, storage, runtime, BusinessRepositories(database), ControlledPackageStore)
        lifecycle.update("source", "fixture-a", offer.id, offer.catalogRevision, "update")
        // Restart before any runtime call. The operation and owner are entirely durable.
        val reopened = SourceRepositories(PersistenceFixture(path))
        lifecycle =
            SourceLifecycleService(reopened, reopened, runtime, BusinessRepositories(PersistenceFixture(path)), ControlledPackageStore)
        runtime.leases = 1
        lifecycle.reconcile()
        assertEquals(SourceOperationPhase.WAITING_FOR_DOWNLOADS, lifecycle.operation("update").phase)
        assertEquals(1, lifecycle.runtimeBlockers("update").size)
        assertEquals("fixture-a", reopened.installation("source")!!.revision)
        runtime.leases = 0
        lifecycle.reconcile()
        assertTrue(reopened.barrier("source") != null)
        assertEquals("fixture-a", reopened.installation("source")!!.revision)
        lifecycle =
            SourceLifecycleService(reopened, reopened, runtime, BusinessRepositories(PersistenceFixture(path)), ControlledPackageStore)
        lifecycle.reconcile()
        assertEquals(SourceOperationPhase.SUCCEEDED, lifecycle.operation("update").phase)
        assertEquals(runtime.effective!!.revision, reopened.installation("source")!!.revision)
        assertEquals(source().hash, reopened.installation("source")!!.source.hash)
        assertNull(reopened.barrier("source"))
        assertEquals(1, runtime.activations)
    }

    @Test
    fun `a runner revision no operation owns is replaced by the durable installation once no download uses it`() {
        val database = PersistenceFixture(directory.resolve("unknown-revision.sqlite"))
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val installed = storage.installation("source")!!
        val runtime = ControlledPackages(installed.source)
        // A revision kept by the runner after the business database was recreated.
        runtime.effective = runtime.effective!!.copy(revision = "unknown", hash = "c".repeat(64))
        runtime.leases = 1
        val lifecycle = SourceLifecycleService(storage, storage, runtime, BusinessRepositories(database), ControlledPackageStore)

        lifecycle.reconcile()
        assertEquals(InstallationStatus.RECONCILING, storage.installation("source")!!.status)
        assertEquals("unknown", runtime.effective!!.revision)
        assertEquals(0, runtime.activations)

        runtime.leases = 0
        lifecycle.reconcile()
        assertEquals(1, runtime.activations)
        assertEquals(listOf(true), runtime.reinstallLoads)
        assertEquals("fixture-a", runtime.effective!!.revision)
        assertEquals(installed.source.hash, runtime.effective!!.hash)

        lifecycle.reconcile()
        assertEquals(InstallationStatus.READY, storage.installation("source")!!.status)
        assertEquals("fixture-a", storage.installation("source")!!.revision)
        assertEquals(1, runtime.activations)
    }

    @Test
    fun `preparation and activation failures retain previous installation and automatically release only owned barrier`() {
        for (activationFailure in listOf(false, true)) {
            val database = PersistenceFixture(directory.resolve("failure-$activationFailure.sqlite"))
            database.installFixtureSource()
            val storage = SourceRepositories(database)
            val repository = storage.registerRepository(SourceRepository("repo", "https://example.test/index.json", 1))
            storage.replaceInstallation(
                storage
                    .installation(
                        "source",
                    )!!
                    .copy(repositoryId = repository.id, originUrl = repository.url, originKind = SourceOriginKind.REPOSITORY),
                "fixture-a",
            )
            val refresh = storage.beginRefresh(repository.id, 2)!!
            storage.completeRefresh(repository.id, refresh.queryRevision, listOf(source()), 3)
            val offer = storage.offers().single()
            val runtime = ControlledPackages(source())
            if (activationFailure) {
                runtime.failActivation = true
            } else {
                runtime.failPreparation = true
            }
            val lifecycle = SourceLifecycleService(storage, storage, runtime, BusinessRepositories(database), ControlledPackageStore)
            lifecycle.update("source", "fixture-a", offer.id, offer.catalogRevision, "failed")
            repeat(4) { lifecycle.reconcile() }
            assertEquals(SourceOperationPhase.FAILED, lifecycle.operation("failed").phase)
            assertEquals("fixture-a", storage.installation("source")!!.revision)
            assertNull(storage.barrier("source"))
            assertEquals("fixture-a", runtime.effective!!.revision)
        }
    }

    @Test
    fun `unchanged reconciliation errors and terminal operations do not publish metadata changes`() {
        val database = PersistenceFixture(directory.resolve("events.sqlite"))
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val repository = storage.registerRepository(SourceRepository("repo", "https://example.test/index.json", 1))
        storage.replaceInstallation(
            storage
                .installation(
                    "source",
                )!!
                .copy(repositoryId = repository.id, originUrl = repository.url, originKind = SourceOriginKind.REPOSITORY),
            "fixture-a",
        )
        val refresh = storage.beginRefresh(repository.id, 2)!!
        storage.completeRefresh(repository.id, refresh.queryRevision, listOf(source()), 3)
        val offer = storage.offers().single()
        val runtime = ControlledPackages(source())
        var changes = 0
        val lifecycle =
            SourceLifecycleService(
                storage,
                storage,
                runtime,
                BusinessRepositories(database),
                ControlledPackageStore,
                changes = { changes++ },
            )
        lifecycle.update("source", "fixture-a", offer.id, offer.catalogRevision, "events")
        assertEquals(1, changes)
        runtime.unavailable = true
        lifecycle.reconcile()
        val failedRevision = lifecycle.operation("events").revision
        val published = changes
        repeat(3) { lifecycle.reconcile() }
        assertEquals(failedRevision, lifecycle.operation("events").revision)
        assertEquals(published, changes)
        assertEquals(SourceOperationPhase.WAITING_FOR_RUNTIME, lifecycle.operation("events").phase)
        lifecycle.cancel("events", failedRevision)
        lifecycle.reconcile()
        assertEquals(SourceOperationPhase.CANCELLED, lifecycle.operation("events").phase)
        assertEquals("fixture-a", storage.installation("source")!!.revision)
        assertNull(storage.barrier("source"))
        runtime.unavailable = false
        lifecycle.update("source", "fixture-a", offer.id, offer.catalogRevision, "retry-update")
        repeat(4) { lifecycle.reconcile() }
        assertEquals(SourceOperationPhase.SUCCEEDED, lifecycle.operation("retry-update").phase)
        assertTrue(changes > published)
        val terminal = changes
        repeat(3) { lifecycle.reconcile() }
        assertEquals(terminal, changes)
    }

    @Test
    fun `a runner answering outside the contract is reported as an incompatible runner until it is replaced`() {
        val database = PersistenceFixture(directory.resolve("outdated-runner.sqlite"))
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val runtime = ControlledPackages(source("1.0.0"))
        val lifecycle = SourceLifecycleService(storage, storage, runtime, BusinessRepositories(database), ControlledPackageStore)
        assertEquals(InstallationStatus.READY, lifecycle.installations().single().status)

        runtime.failure = SourceFailure("RUNNER_CONTRACT_VIOLATION")
        val reported = lifecycle.installations().single()
        assertEquals(InstallationStatus.INCOMPATIBLE, reported.status)
        assertEquals("RUNNER_CONTRACT_VIOLATION", reported.errorCode)
        lifecycle.reconcile()
        assertEquals(InstallationStatus.INCOMPATIBLE, storage.installation("source")!!.status)
        assertEquals("RUNNER_CONTRACT_VIOLATION", storage.installation("source")!!.errorCode)

        // The same version check applies to a runner of another protocol major.
        runtime.failure = SourceFailure("INCOMPATIBLE_VERSION")
        lifecycle.reconcile()
        assertEquals("INCOMPATIBLE_VERSION", storage.installation("source")!!.errorCode)

        // Once the runner is updated, the installation becomes ready again on its own.
        runtime.failure = null
        lifecycle.reconcile()
        assertEquals(InstallationStatus.READY, lifecycle.installations().single().status)
        assertNull(storage.installation("source")!!.errorCode)
    }

    @Test
    fun `forced reinstall accepts an older offer from the registered origin through the update gate`() {
        for (failActivation in listOf(false, true)) {
            val database = PersistenceFixture(directory.resolve("reinstall-$failActivation.sqlite"))
            database.installFixtureSource()
            val storage = SourceRepositories(database)
            val repository = storage.registerRepository(SourceRepository("repo", "https://example.test/index.json", 1))
            storage.replaceInstallation(
                storage
                    .installation("source")!!
                    .copy(repositoryId = repository.id, originUrl = repository.url, originKind = SourceOriginKind.REPOSITORY),
                "fixture-a",
            )
            val older = source("0.9.0").copy(newerThanInstalled = false)
            val refresh = storage.beginRefresh(repository.id, 2)!!
            storage.completeRefresh(repository.id, refresh.queryRevision, listOf(older), 3)
            val offer = storage.offers().single()
            val runtime = ControlledPackages(older)
            runtime.failActivation = failActivation
            val lifecycle = SourceLifecycleService(storage, storage, runtime, BusinessRepositories(database), ControlledPackageStore)
            assertEquals(
                "SOURCE_VERSION_NOT_NEWER",
                assertThrows(SourceManagementFailure::class.java) {
                    lifecycle.update("source", "fixture-a", offer.id, offer.catalogRevision, "plain-update")
                }.code,
            )
            val operation = lifecycle.reinstall("source", "fixture-a", offer.id, offer.catalogRevision, "forced")
            assertEquals(SourceOperationKind.REINSTALL, operation.kind)
            assertEquals(operation, lifecycle.reinstall("source", "fixture-a", offer.id, offer.catalogRevision, "forced"))
            assertEquals(
                "SOURCE_OPERATION_CONFLICT",
                assertThrows(SourceManagementFailure::class.java) {
                    lifecycle.update("source", "fixture-a", offer.id, offer.catalogRevision, "forced")
                }.code,
            )
            runtime.leases = 1
            lifecycle.reconcile()
            assertEquals(SourceOperationPhase.WAITING_FOR_DOWNLOADS, lifecycle.operation("forced").phase)
            assertEquals(1, lifecycle.runtimeBlockers("forced").size)
            assertEquals("fixture-a", storage.installation("source")!!.revision)
            runtime.leases = 0
            repeat(4) { lifecycle.reconcile() }
            assertTrue(runtime.reinstallLoads.isNotEmpty() && runtime.reinstallLoads.all { it })
            if (failActivation) {
                assertEquals(SourceOperationPhase.FAILED, lifecycle.operation("forced").phase)
                assertEquals("fixture-a", storage.installation("source")!!.revision)
                assertEquals(
                    "1.0.0",
                    storage
                        .installation("source")!!
                        .source.descriptor.version,
                )
            } else {
                assertEquals(SourceOperationPhase.SUCCEEDED, lifecycle.operation("forced").phase)
                assertEquals(
                    "0.9.0",
                    storage
                        .installation("source")!!
                        .source.descriptor.version,
                )
            }
            assertNull(storage.barrier("source"))
        }
    }

    @Test
    fun `forced reinstall refuses an offer from another origin`() {
        val database = PersistenceFixture(directory.resolve("reinstall-origin.sqlite"))
        database.installFixtureSource()
        val storage = SourceRepositories(database)
        val registered = storage.registerRepository(SourceRepository("repo", "https://example.test/index.json", 1))
        storage.replaceInstallation(
            storage
                .installation("source")!!
                .copy(repositoryId = registered.id, originUrl = registered.url, originKind = SourceOriginKind.REPOSITORY),
            "fixture-a",
        )
        val other = storage.registerRepository(SourceRepository("other", "https://other.test/index.json", 1))
        val refresh = storage.beginRefresh(other.id, 2)!!
        storage.completeRefresh(other.id, refresh.queryRevision, listOf(source("1.0.0")), 3)
        val offer = storage.offers().single()
        val lifecycle =
            SourceLifecycleService(
                storage,
                storage,
                ControlledPackages(source("1.0.0")),
                BusinessRepositories(database),
                ControlledPackageStore,
            )
        assertEquals(
            "SOURCE_ORIGIN_CONFLICT",
            assertThrows(SourceManagementFailure::class.java) {
                lifecycle.reinstall("source", "fixture-a", offer.id, offer.catalogRevision, "foreign")
            }.code,
        )
        assertEquals("fixture-a", storage.installation("source")!!.revision)
    }

    internal class ControlledPackages(
        private val target: AvailableSource,
    ) : SourcePackageRuntime {
        var unavailable = false
        var leases = 0L
        var lostActivation = false
        var failPreparation = false
        var failActivation = false
        var activations = 0
        val reinstallLoads = mutableListOf<Boolean>()
        var effective: RuntimeSourceInstallation? =
            RuntimeSourceInstallation(target.descriptor.copy(version = "1.0.0"), "fixture-a", "a".repeat(64), 1, 1, true, null, null)
        private val steps = mutableMapOf<String, MutableList<RuntimePackageEffect>>()

        /** Failure every runner read raises, e.g. a runner of another version. */
        var failure: SourceFailure? = null

        override fun installedSources(): List<RuntimeSourceInstallation> {
            if (unavailable) throw SourceFailure("RUNTIME_UNAVAILABLE", true)
            failure?.let { throw it }
            return listOfNotNull(effective)
        }

        override fun usage(): List<SourceRevisionUsage> = listOf(SourceRevisionUsage("source", "fixture-a", leases, false))

        override fun effects(operationId: String): List<RuntimePackageEffect> = steps[operationId].orEmpty()

        override fun load(
            operationId: String,
            source: AvailableSource,
            expectedRevision: String?,
            targetRevision: String,
            reinstall: Boolean,
            cancelled: () -> Boolean,
        ): RuntimePackageEffect {
            if (source.descriptor.id != target.descriptor.id) throw SourceFailure("PACKAGE_CONTENT_MISSING")
            reinstallLoads += reinstall
            return record(operationId, source.descriptor.id, PackageEffectStep.PREPARE, failPreparation)
        }

        override fun activate(
            operationId: String,
            sourceId: String,
            expectedRevision: String?,
            targetRevision: String,
            hash: String,
        ): RuntimePackageEffect {
            check(
                org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                    .currentOrNull() == null,
            )
            activations++
            if (failActivation) return record(operationId, sourceId, PackageEffectStep.ACTIVATE, true)
            check(effective?.revision == expectedRevision)
            effective = RuntimeSourceInstallation(target.descriptor, targetRevision, hash, 1, 1, true, operationId, null)
            val result = record(operationId, sourceId, PackageEffectStep.ACTIVATE, false)
            if (lostActivation) {
                lostActivation = false
                throw SourceFailure("RUNTIME_UNAVAILABLE", true)
            }
            return result
        }

        override fun remove(
            operationId: String,
            sourceId: String,
            expectedRevision: String,
        ): RuntimePackageEffect {
            check(effective?.revision == expectedRevision)
            effective = null
            return record(operationId, sourceId, PackageEffectStep.REMOVE, false)
        }

        override fun discard(
            operationId: String,
            sourceId: String,
            expectedRevision: String?,
            hash: String,
        ): RuntimePackageEffect = record(operationId, sourceId, PackageEffectStep.DISCARD, false)

        override fun cancel(operationId: String): List<RuntimePackageEffect> = effects(operationId)

        private fun record(
            id: String,
            sourceId: String,
            step: PackageEffectStep,
            failed: Boolean,
        ): RuntimePackageEffect {
            val value =
                RuntimePackageEffect(
                    id,
                    sourceId,
                    step,
                    if (failed) PackageEffectState.FAILED else PackageEffectState.SUCCEEDED,
                    1,
                    target.hash,
                    if (step ==
                        PackageEffectStep.ACTIVATE
                    ) {
                        effective
                    } else {
                        null
                    },
                    if (failed) "CONTROLLED_FAILURE" else null,
                )
            steps.getOrPut(id) { mutableListOf() }.add(value)
            return value
        }
    }
}

internal object ControlledPackageStore : SourcePackageStore {
    override fun publish(
        operationId: String,
        source: AvailableSource,
        cancelled: () -> Boolean,
    ) = Unit

    override fun releaseStaging(operationId: String) = Unit

    override fun collect(referencedHashes: Set<String>) = Unit
}
