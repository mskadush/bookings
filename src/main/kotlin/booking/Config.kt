package booking

private const val DEFAULT_PORT = 8080
private const val DEFAULT_POOL = 10

private fun Map<String, String>.required(key: String): String = this[key] ?: error("missing env $key")

/** Database settings from the environment. The URL may list several hosts. */
data class DbConfig(val url: String, val user: String, val password: String, val poolSize: Int) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = DbConfig(
            url = env.required("DB_URL"),
            user = env["DB_USER"].orEmpty(),
            password = env["DB_PASSWORD"].orEmpty(),
            poolSize = env["DB_POOL_SIZE"]?.toInt() ?: DEFAULT_POOL,
        )
    }
}

/** HTTP port, the token audience, and the two token issuers with their key sets. */
data class ServerConfig(
    val port: Int,
    val audience: String,
    val customerIssuer: String,
    val customerJwks: String,
    val staffIssuer: String,
    val staffJwks: String,
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = ServerConfig(
            port = env["PORT"]?.toInt() ?: DEFAULT_PORT,
            audience = env["TOKEN_AUDIENCE"] ?: "booking",
            customerIssuer = env.required("CUSTOMER_ISSUER"),
            customerJwks = env.required("CUSTOMER_JWKS_URL"),
            staffIssuer = env.required("STAFF_ISSUER"),
            staffJwks = env.required("STAFF_JWKS_URL"),
        )
    }
}
