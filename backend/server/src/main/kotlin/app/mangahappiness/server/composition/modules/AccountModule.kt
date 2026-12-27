package app.mangahappiness.server.composition.modules

import app.mangahappiness.application.services.AccountService
import app.mangahappiness.application.services.AuthenticationService
import app.mangahappiness.application.services.LanguageSettings
import app.mangahappiness.application.services.LoginThrottle
import app.mangahappiness.application.services.ReadingApiKeyService
import app.mangahappiness.application.services.SecondFactorService
import app.mangahappiness.application.services.SessionManagementService
import app.mangahappiness.application.services.SetupService
import app.mangahappiness.application.services.UserManagementService
import app.mangahappiness.application.stores.KnownDeviceStore
import app.mangahappiness.application.stores.LanguagePreferenceStore
import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.application.stores.ReadingApiKeyStore
import app.mangahappiness.application.stores.SecondFactorStore
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import org.slf4j.LoggerFactory

/**
 * Accounts: setup, sign-in, users, the language preference and reading API keys. [userRemoved]
 * runs after a user is removed; it reaches the library module, built later.
 */
class AccountModule(
    registry: ComponentRegistry,
    stores: PersistenceModule,
    userRemoved: (String) -> Unit,
    /** The host of the public address, which names accounts in authenticator apps. */
    publicHost: String = "",
) {
    val languages = registry.add(LanguageSettings(stores.stored<LanguagePreferenceStore>()))
    val passwordHasher = registry.add(Argon2PasswordHasher())
    val loginThrottle = registry.add(LoginThrottle())
    val secondFactor =
        registry.add(
            SecondFactorService(
                stores.users,
                stores.stored<SecondFactorStore>(),
                stores.stored<UserSessionStore>(),
                passwordHasher,
                publicHost,
            ),
        )
    val authentication =
        registry.add(
            AuthenticationService(
                stores.users,
                stores.stored<UserSessionStore>(),
                passwordHasher,
                loginThrottle,
                stores.stored<KnownDeviceStore>(),
                secondFactor,
                secondFactorFailed = { username -> logger.warn("Wrong second-factor code after a correct password for {}", username) },
            ),
        )
    val sessions = registry.add(SessionManagementService(stores.stored<UserSessionStore>()))
    val readingApiKeys =
        registry.add(
            ReadingApiKeyService(
                stores.stored<ReadingApiKeyStore>(),
                connections = { user -> stores.stored<TrackerConnectionStore>().connections(user).map { it.id } },
            ),
        )
    val setup = registry.add(SetupService(stores.users, passwordHasher, authentication))
    val userManagement = registry.add(UserManagementService(stores.users, passwordHasher, removed = userRemoved))
    val account = registry.add(AccountService(stores.users, passwordHasher, languages, nsfw = stores.stored<NsfwPreferenceStore>()))
}

private val logger = LoggerFactory.getLogger(AccountModule::class.java)
