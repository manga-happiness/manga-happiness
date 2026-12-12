package app.mangahappiness.application.models

sealed interface ProxyCredentialEdit {
    data object Keep : ProxyCredentialEdit

    data object Remove : ProxyCredentialEdit

    data class Set(
        val credentials: ProxyCredentials,
    ) : ProxyCredentialEdit
}
