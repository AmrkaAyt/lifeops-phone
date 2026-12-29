package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TrainingSchemaTest {
    private val tables = listOf("workouts", "workout_sets", "body_measurements", "exercise_rungs")
    private val planTables = listOf("plan_days", "plan_exercises", "plan_items")

    private fun flat(sql: String) = sql.trim().replace(Regex("\\s+"), " ")
    private fun source(name: String) = File("src/main/java/kz/lifeops/phone/$name").readText()

    @Test fun theDatabaseIsVersionTwenty() = assertEquals(20, Store.VERSION)

    @Test fun theV18UpgradeOnlyAddsColumnsAndTheirIndex() {
        assertEquals(
            listOf(
                "ALTER TABLE body_measurements ADD COLUMN source TEXT NOT NULL DEFAULT 'manual'",
                "ALTER TABLE body_measurements ADD COLUMN source_key TEXT",
                "ALTER TABLE body_measurements ADD COLUMN source_version INTEGER",
                "CREATE UNIQUE INDEX IF NOT EXISTS body_measurements_source_idx ON body_measurements (source_key)",
            ),
            TrainingSchema.V18.map(::flat),
        )
        assertEquals("manual", BodyMeasurement.MANUAL)
        val upgrade = source("Store.kt").substringAfter("private fun upgradeToV18").substringBefore("\n    }")
        assertTrue(upgrade.contains("TrainingSchema.V18.forEach(db::execSQL)") && upgrade.contains("CONFLICT_IGNORE"))
        listOf("delete(", "update(", "DROP ", "DELETE ", "UPDATE ", "REPLACE").forEach { assertFalse(it, upgrade.contains(it)) }
    }

    @Test fun theV19UpgradeOnlyAddsThePlansTablesAndTheSetsPlan() {
        val sql = TrainingSchema.V19.map(::flat)
        val created = sql.filter { it.startsWith("CREATE TABLE IF NOT EXISTS ") }
        assertEquals(planTables, created.map { it.split(' ')[5] })
        // Without a default a column that is added may be null, so every old set stays valid.
        assertEquals(
            listOf("plan_sets INTEGER", "plan_min INTEGER", "plan_max INTEGER", "plan_unit TEXT").map { "ALTER TABLE workout_sets ADD COLUMN $it" },
            sql - created.toSet(),
        )
        created.forEach { table ->
            listOf("id TEXT PRIMARY KEY", "updated_at INTEGER NOT NULL", "deleted INTEGER NOT NULL DEFAULT 0", "synced INTEGER NOT NULL DEFAULT 0")
                .forEach { assertTrue("$it in $table", table.contains(it)) }
        }
        val store = source("Store.kt").replace("\r\n", "\n")
        val upgrade = store.substringAfter("private fun upgradeToV19").substringBefore("\n    }")
        assertTrue(upgrade.contains("TrainingSchema.V19.forEach(db::execSQL)") && upgrade.contains("PlanSql.write(PlanSql.IGNORE, PlanRows.builtIn("))
        listOf("delete(", "update(", "DROP ", "DELETE ", "UPDATE ", "REPLACE").forEach { assertFalse(it, upgrade.contains(it)) }
        assertTrue(store.contains("        upgradeToV18(db)\n        upgradeToV19(db)\n"))
        assertTrue(store.contains("if (oldVersion < 18) upgradeToV18(db)\n        if (oldVersion < 19) upgradeToV19(db)\n"))
        // Nothing else fills the tables, so a newer built-in programme stays out of them.
        assertEquals(1, Regex("PlanRows\\.builtIn").findAll(store).count())
    }

    @Test fun theV20UpgradeOnlyAddsTheTableOfGlasses() {
        val sql = TrainingSchema.V20.map(::flat)
        assertEquals(2, sql.size)
        val table = sql[0]
        assertTrue(table, table.startsWith("CREATE TABLE IF NOT EXISTS water_glasses ("))
        assertEquals("CREATE INDEX IF NOT EXISTS water_glasses_date_idx ON water_glasses (local_date)", sql[1])
        listOf("id TEXT PRIMARY KEY", "updated_at INTEGER NOT NULL", "deleted INTEGER NOT NULL DEFAULT 0", "synced INTEGER NOT NULL DEFAULT 0")
            .forEach { assertTrue("$it in $table", table.contains(it)) }
        // The tables of version 19 are not named in it.
        (tables + planTables).forEach { old -> sql.forEach { assertFalse("$old in $it", Regex("\\b$old\\b").containsMatchIn(it)) } }

        val store = source("Store.kt").replace("\r\n", "\n")
        val upgrade = store.substringAfter("private fun upgradeToV20(db: SQLiteDatabase) {").substringBefore("\n    }").trim()
        assertEquals("TrainingSchema.V20.forEach(db::execSQL)", upgrade)
        assertTrue(store.contains("        upgradeToV19(db)\n        upgradeToV20(db)\n    }"))
        assertTrue(store.contains("if (oldVersion < 19) upgradeToV19(db)\n        if (oldVersion < 20) upgradeToV20(db)\n    }"))
    }

    /** What [Store] writes and reads of a glass is what the table has. */
    @Test fun theGlassesStatementsMatchTheTable() {
        val columns = flat(TrainingSchema.V20[0]).substringAfter('(').substringBeforeLast(')').split(',').map { it.trim().split(' ').first() }
        val store = source("Store.kt")
        val written = Regex("put\\(\"(\\w+)\"").findAll(store.substringAfter("private fun glassValues").substringBefore("/** Null")).map { it.groupValues[1] }.toList()
        assertEquals(columns, written)
        assertEquals(columns - "synced", store.substringAfter("private val glassColumns = \"").substringBefore('"').split(", "))
    }

    /** Every column written or read is in the table, and every one without a default is written. */
    @Test fun thePlansStatementsMatchItsTables() {
        val columns = TrainingSchema.V19.map(::flat).filter { it.startsWith("CREATE TABLE") }
            .associate { sql -> sql.split(' ')[5] to sql.substringAfter('(').substringBeforeLast(')').split(',').map { it.trim().split(' ').first() } }
        val written = PlanSql.write(PlanSql.IGNORE, PlanRows.builtIn(5))
        assertEquals(planTables, written.map { it.sql.split(' ')[4] }.distinct())
        assertEquals(7 + TrainingPlan.allExercises.size + 7 + 3, written.size)
        written.forEach { statement ->
            assertTrue(statement.sql, statement.sql.startsWith("INSERT OR IGNORE INTO "))
            val names = statement.sql.substringAfter('(').substringBefore(')').split(", ")
            assertEquals(columns.getValue(statement.sql.split(' ')[4]).toSet(), names.toSet())
            assertEquals(names.size, statement.args.size)
            assertEquals(names.size, statement.sql.count { it == '?' })
            assertEquals(0, statement.args[names.indexOf("synced")])
        }
        listOf(PlanSql.DAYS, PlanSql.EXERCISES, PlanSql.ITEMS).zip(planTables).forEach { (sql, table) ->
            assertEquals(table, sql.substringAfter(" FROM "))
            sql.substringAfter("SELECT ").substringBefore(" FROM ").split(", ").forEach { assertTrue("$it in $table", it in columns.getValue(table)) }
        }
    }

    @Test fun theV17UpgradeOnlyAddsItsOwnTables() {
        TrainingSchema.V17.map(::flat).forEach { sql ->
            val table = Regex("^CREATE TABLE IF NOT EXISTS (\\w+) |^CREATE INDEX IF NOT EXISTS \\w+ ON (\\w+) ").find(sql)?.groupValues?.drop(1)?.first { it.isNotEmpty() }
            assertTrue(sql, table in tables)
            listOf("DROP ", "DELETE ", "UPDATE ", "ALTER ", "INSERT ", "REPLACE ").forEach { assertFalse(sql, sql.uppercase().contains(it)) }
        }
        assertEquals(tables, TrainingSchema.V17.map(::flat).filter { it.startsWith("CREATE TABLE") }.map { it.split(' ')[5] })
    }

    @Test fun whatTheOwnerEntersHasTheMealsShape() {
        val byTable = TrainingSchema.V17.map(::flat).filter { it.startsWith("CREATE TABLE") }.associateBy { it.split(' ')[5] }
        listOf("workouts", "workout_sets", "body_measurements").forEach { table ->
            listOf("id TEXT PRIMARY KEY", "updated_at INTEGER NOT NULL", "deleted INTEGER NOT NULL DEFAULT 0", "synced INTEGER NOT NULL DEFAULT 0")
                .forEach { assertTrue("$it in $table", byTable.getValue(table).contains(it)) }
        }
        listOf("local_date", "plan_day", "place", "started_at", "finished_at INTEGER,", "note").forEach { assertTrue(it, byTable.getValue("workouts").contains(it)) }
        listOf("workout_id", "exercise_id", "exercise_name", "rung", "set_no", "reps INTEGER,", "seconds INTEGER,").forEach { assertTrue(it, byTable.getValue("workout_sets").contains(it)) }
        listOf("kind", "value REAL", "moment", "measured_at", "local_date", "workout_id TEXT,").forEach { assertTrue(it, byTable.getValue("body_measurements").contains(it)) }
    }

    @Test fun aNewDatabaseAndAnUpgradeBothRunIt() {
        val store = source("Store.kt")
        assertTrue(store.contains("        upgradeToV17(db)\n") || store.contains("        upgradeToV17(db)\r\n"))
        assertTrue(store.contains("if (oldVersion < 17) upgradeToV17(db)"))
        assertTrue(Regex("upgradeToV17\\(db\\)\\s+upgradeToV18\\(db\\)").containsMatchIn(store))
        assertTrue(store.contains("if (oldVersion < 18) upgradeToV18(db)"))
    }

    @Test fun aRowOfAnUnknownPlanDayIsLeftOutNotAnError() {
        val store = source("Store.kt")
        assertTrue(store.contains("planDay = PlanDay.fromWire(cursor.getString(2)) ?: return null"))
        assertTrue(store.contains("cursor.map(::readWorkout).filterNotNull()"))
    }

    @Test fun noSyncCodeReadsTheseTables() {
        listOf("Syncer.kt", "SyncSession.kt", "ServerClient.kt", "SyncWorker.kt").forEach { file ->
            val text = source(file)
            (tables + planTables + listOf("TrainingStore", "BodyMeasurement", "WorkoutSet", "PlanRows", "PlanStore", "water_glasses", "WaterStore", "Glass")).forEach { assertFalse("$it in $file", text.contains(it)) }
        }
    }
}
