package com.docuvault.config

import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.DriverManager
import javax.sql.DataSource

/** One Postgres server (the image installs run) for all tests; each test takes its own database. */
internal object TestPostgres {
    private val server = PostgreSQLContainer<Nothing>(
        DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres")
    ).apply { start() }

    val username: String get() = server.username
    val password: String get() = server.password

    /** Creates an empty database and returns its JDBC URL. */
    fun createDatabase(name: String): String {
        DriverManager.getConnection(server.jdbcUrl, username, password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        return "jdbc:postgresql://${server.host}:${server.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)}/$name"
    }

    fun dataSource(url: String): DataSource = DriverManagerDataSource(url, username, password)
}
