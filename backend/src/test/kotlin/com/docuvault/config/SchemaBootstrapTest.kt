package com.docuvault.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.JdbcTemplate

class SchemaBootstrapTest {

    @Test
    fun `creates the schema on an empty database, and only there`() {
        val dataSource = TestPostgres.dataSource(TestPostgres.createDatabase("bootstrap_once"))

        assertTrue(SchemaBootstrap.applyIfEmpty(dataSource))
        assertFalse(SchemaBootstrap.applyIfEmpty(dataSource), "a second start must not run it again")
    }

    @Test
    fun `leaves a database created through the old init mount alone`() {
        val dataSource = TestPostgres.dataSource(TestPostgres.createDatabase("bootstrap_legacy"))
        val jdbc = JdbcTemplate(dataSource)
        // What postgres' init directory did with the mounted file on first start.
        jdbc.execute(ClassPathResource("db/bootstrap.sql").inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        jdbc.update("INSERT INTO users (email, password_hash, name) VALUES ('alice@example.com', 'x', 'Alice')")

        assertFalse(SchemaBootstrap.applyIfEmpty(dataSource))
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM users", Int::class.java))
    }
}
