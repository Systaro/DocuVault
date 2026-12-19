package com.docuvault.config

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.CoreMigrationType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * A fresh install with nothing but a compose file: the database is empty, and
 * the app's own Flyway settings plus Hibernate's schema validation must pass.
 */
@DataJpaTest(properties = ["spring.jpa.hibernate.ddl-auto=validate"])
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(SchemaBootstrapConfig::class)
class EmptyDatabaseStartupTest {

    companion object {
        private val url = TestPostgres.createDatabase("empty_install")

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { url }
            registry.add("spring.datasource.username") { TestPostgres.username }
            registry.add("spring.datasource.password") { TestPostgres.password }
        }
    }

    @Autowired
    lateinit var flyway: Flyway

    @Test
    fun `an empty database reaches the newest migration and matches the entities`() {
        val info = flyway.info()

        assertTrue(info.pending().isEmpty(), "pending: ${info.pending().map { it.version }}")
        assertEquals(info.all().last().version, info.current().version)
        assertEquals("13", info.applied().single { it.type == CoreMigrationType.BASELINE }.version.version)
    }
}
