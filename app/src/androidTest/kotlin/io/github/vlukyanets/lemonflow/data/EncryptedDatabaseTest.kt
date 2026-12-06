package io.github.vlukyanets.lemonflow.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.vlukyanets.lemonflow.data.db.DatabaseFactory
import io.github.vlukyanets.lemonflow.data.db.DatabaseKeyStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalTime

/** The SQLCipher database and its Keystore-protected key work on a real device. */
@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "encrypted-db-test.db"

    @After
    fun deleteDatabase() {
        context.deleteDatabase(name)
    }

    @Test
    fun passphraseIsStableAcrossCalls() {
        val first = DatabaseKeyStore(context).passphrase()
        val second = DatabaseKeyStore(context).passphrase()

        assertEquals(32, first.size)
        assertArrayEquals(first, second)
    }

    @Test
    fun dataSurvivesReopeningAndTheFileIsEncrypted() = runBlocking {
        val first = DatabaseFactory.create(context, name)
        SettingsRepository { first }.update(Settings(closeTime = LocalTime.of(2, 30)))
        first.close()

        val second = DatabaseFactory.create(context, name)
        assertEquals(LocalTime.of(2, 30), SettingsRepository { second }.get().closeTime)
        second.close()

        val header = context.getDatabasePath(name).inputStream().use { it.readNBytes(16) }
        assertFalse("Plain SQLite header found", header.decodeToString().startsWith("SQLite format 3"))
    }
}
