package com.vektorlog.gps.data.local

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.DriverManager

/**
 * Executes the actual KSP-exported Room v1 schema (`schemas/.../1.json`) against
 * a real SQLite engine via sqlite-jdbc, verifying DDL validity, indexes, and
 * foreign-key ON DELETE CASCADE behavior.
 */
class VektorLogDatabaseSchemaTest {

    @Test
    fun roomV1Schema_executesCleanlyAndEnforcesForeignKeyCascade() {
        val schemaFile = File("schemas/com.vektorlog.gps.data.local.VektorLogDatabase/1.json")
            .takeIf { it.exists() }
            ?: File("app/schemas/com.vektorlog.gps.data.local.VektorLogDatabase/1.json")
        assertTrue("Exported Room schema 1.json must exist at ${schemaFile.absolutePath}", schemaFile.exists())

        val root = JSONObject(schemaFile.readText())
        val db = root.getJSONObject("database")
        assertEquals(1, db.getInt("version"))

        val entities = db.getJSONArray("entities")
        assertEquals(5, entities.length())

        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute("PRAGMA foreign_keys = ON;")

                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val tableName = entity.getString("tableName")
                    val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
                    st.execute(createSql)

                    val indices = entity.optJSONArray("indices")
                    if (indices != null) {
                        for (j in 0 until indices.length()) {
                            val idxSql = indices.getJSONObject(j)
                                .getString("createSql")
                                .replace("\${TABLE_NAME}", tableName)
                            st.execute(idxSql)
                        }
                    }
                }

                // Verify inserting a track + child point + cascade delete
                st.execute(
                    """INSERT INTO tracks (id, name, notes, tags, startedAtMs, isActive, transportMode, profileName,
                       distanceMeters, movingDurationMs, totalDurationMs, avgSpeedMps, maxSpeedMps,
                       elevationGainM, elevationLossM, pointCount)
                       VALUES (1, 'Test Track', '', '', 1700000000000, 0, 'WALKING', 'BALANCED_SMART',
                       100.0, 60000, 60000, 1.5, 2.0, 5.0, 2.0, 1);"""
                )
                st.execute(
                    """INSERT INTO track_points (trackId, timestampMs, latitude, longitude, rawLatitude, rawLongitude,
                       altitudeM, speedMps, bearingDeg, accuracyM, satellitesUsed, gradePercent, transportMode, provider)
                       VALUES (1, 1700000000000, 56.9496, 24.1052, 56.9496, 24.1052, 10.0, 1.5, 90.0, 5.0, 12, 0.0, 'WALKING', 'gps');"""
                )

                st.executeQuery(
                    "SELECT trackId, latitude, longitude, speedMps, altitudeM, timestampMs, gradePercent, transportMode, accuracyM FROM track_points WHERE trackId = 1"
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals(1L, rs.getLong("trackId"))
                    assertEquals("WALKING", rs.getString("transportMode"))
                    assertEquals(5.0, rs.getDouble("accuracyM"), 0.01)
                }

                // Verify clearActiveFlagOnAllTracks query syntax
                st.execute("UPDATE tracks SET isActive = 1 WHERE id = 1;")
                st.execute("UPDATE tracks SET isActive = 0, endedAtMs = COALESCE(endedAtMs, 1700000099999) WHERE isActive = 1;")
                st.executeQuery("SELECT isActive, endedAtMs FROM tracks WHERE id = 1").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(0, rs.getInt("isActive"))
                    assertEquals(1700000099999L, rs.getLong("endedAtMs"))
                }

                // Deleting parent track MUST cascade delete child track_points
                st.execute("DELETE FROM tracks WHERE id = 1;")
                st.executeQuery("SELECT COUNT(*) FROM track_points WHERE trackId = 1").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(0, rs.getInt(1))
                }
            }
        }
    }
}
