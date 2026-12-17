package eu.kanade.tachiyomi.data.library

import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecentsQueryPerformanceTest {

    @Test
    fun `updates and recents queries stay under 100 ms with 2000 chapters`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE mangas(
                        _id INTEGER NOT NULL PRIMARY KEY,
                        source INTEGER NOT NULL,
                        url TEXT NOT NULL,
                        title TEXT NOT NULL,
                        artist TEXT,
                        author TEXT,
                        description TEXT,
                        genre TEXT,
                        status INTEGER NOT NULL,
                        thumbnail_url TEXT,
                        favorite INTEGER NOT NULL,
                        last_update INTEGER,
                        next_update INTEGER,
                        initialized INTEGER NOT NULL,
                        viewer_flags INTEGER NOT NULL,
                        chapter_flags INTEGER NOT NULL,
                        cover_last_modified INTEGER NOT NULL,
                        date_added INTEGER NOT NULL,
                        date_modified INTEGER NOT NULL DEFAULT 0,
                        update_strategy INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE chapters(
                        _id INTEGER NOT NULL PRIMARY KEY,
                        manga_id INTEGER NOT NULL,
                        url TEXT NOT NULL,
                        name TEXT NOT NULL,
                        scanlator TEXT,
                        read INTEGER NOT NULL,
                        bookmark INTEGER NOT NULL,
                        last_page_read INTEGER NOT NULL,
                        pages_left INTEGER NOT NULL,
                        chapter_number REAL NOT NULL,
                        source_order INTEGER NOT NULL,
                        date_fetch INTEGER NOT NULL,
                        date_upload INTEGER NOT NULL,
                        memo TEXT NOT NULL DEFAULT '{}'
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE excluded_scanlators(
                        manga_id INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        UNIQUE(manga_id, name)
                    )
                    """.trimIndent(),
                )
                st.execute("CREATE INDEX chapters_manga_id_index ON chapters(manga_id)")
                st.execute("CREATE INDEX chapters_date_fetch_index ON chapters(date_fetch)")
                st.execute("CREATE INDEX chapters_manga_date_fetch_index ON chapters(manga_id, date_fetch)")
                st.execute("CREATE INDEX library_favorite_index ON mangas(favorite) WHERE favorite = 1")
                st.execute("CREATE INDEX mangas_favorite_index ON mangas(favorite)")

                val now = System.currentTimeMillis()
                db.autoCommit = false
                val mangaInsert = db.prepareStatement(
                    "INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer_flags, chapter_flags, cover_last_modified, date_added, date_modified) VALUES (?,?,?,?,0,1,1,0,0,0,?,0)",
                )
                val chapterInsert = db.prepareStatement(
                    "INSERT INTO chapters(_id, manga_id, url, name, scanlator, read, bookmark, last_page_read, pages_left, chapter_number, source_order, date_fetch, date_upload) VALUES (?,?,?,?,NULL,0,0,0,0,?,?,?,?)",
                )
                for (m in 1..20) {
                    mangaInsert.setInt(1, m)
                    mangaInsert.setInt(2, 1)
                    mangaInsert.setString(3, "/manga/$m")
                    mangaInsert.setString(4, "Manga $m")
                    mangaInsert.setLong(5, now - m)
                    mangaInsert.executeUpdate()
                }
                var chapterId = 1
                for (m in 1..20) {
                    for (c in 1..100) {
                        chapterInsert.setInt(1, chapterId)
                        chapterInsert.setInt(2, m)
                        chapterInsert.setString(3, "/manga/$m/chapter/$c")
                        chapterInsert.setString(4, "Chapter $c")
                        chapterInsert.setDouble(5, c.toDouble())
                        chapterInsert.setInt(6, c)
                        chapterInsert.setLong(7, now + chapterId)
                        chapterInsert.setLong(8, now + chapterId)
                        chapterInsert.executeUpdate()
                        chapterId++
                    }
                }
                db.commit()
                db.autoCommit = true

                val recentsSql = """
                    SELECT M.*, C.*
                    FROM mangas AS M
                    JOIN chapters AS C ON M._id = C.manga_id
                    LEFT JOIN excluded_scanlators AS S
                      ON C.manga_id = S.manga_id AND C.scanlator = S.name
                    WHERE M.favorite = 1 AND C.date_fetch > M.date_added
                      AND lower(M.title) LIKE '%' || '' || '%'
                      AND (0 = 0 OR S.name IS NULL)
                    ORDER BY C.date_fetch DESC
                    LIMIT 20 OFFSET 0
                """.trimIndent()
                val historySql = """
                    SELECT C._id
                    FROM chapters AS C
                    JOIN mangas AS M ON M._id = C.manga_id
                    WHERE C.read = 1
                    ORDER BY C.date_fetch DESC
                    LIMIT 20
                """.trimIndent()

                // Warm up the connection and page cache.
                db.createStatement().use { st ->
                    st.executeQuery(recentsSql).close()
                }

                val start = System.nanoTime()
                repeat(10) {
                    db.createStatement().use { st ->
                        st.executeQuery(recentsSql).use { rs ->
                            var rows = 0
                            while (rs.next()) rows++
                            assertTrue(rows > 0)
                        }
                    }
                }
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                assertTrue(elapsedMs < 100, "Updates query took $elapsedMs ms")

                val plan = StringBuilder()
                db.createStatement().use { st ->
                    st.executeQuery("EXPLAIN QUERY PLAN $recentsSql").use { rs ->
                        while (rs.next()) plan.append(rs.getString("detail")).append('\n')
                    }
                }
                assertFalse(plan.contains("SCAN chapters"), "Query plan should use the date_fetch index: $plan")

                val historyStart = System.nanoTime()
                db.createStatement().use { st ->
                    st.executeQuery(historySql).use { rs -> while (rs.next()) Unit }
                }
                val historyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - historyStart)
                assertTrue(historyMs < 100, "Recents query took $historyMs ms")
            }
        }
    }
}
