package io.github.vlukyanets.lemonflow.data.db

import android.content.Context
import androidx.room.Room
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

object DatabaseFactory {
    const val DATABASE_NAME = "lemonflow.db"

    /**
     * Opens the SQLCipher-encrypted database. Does Keystore and disk work: call off the main
     * thread. [name] is for tests; the app always uses [DATABASE_NAME].
     */
    fun create(context: Context, name: String = DATABASE_NAME): LemonFlowDatabase {
        System.loadLibrary("sqlcipher")
        val passphrase = DatabaseKeyStore(context).passphrase()
        return Room.databaseBuilder(context, LemonFlowDatabase::class.java, name)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .build()
    }
}
