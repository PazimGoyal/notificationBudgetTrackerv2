package ca.personalbudget.local.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [Transaction::class], version = 1, exportSchema = false)
abstract class BudgetDatabase : RoomDatabase() {
    abstract fun transactions(): TransactionDao
    companion object {
        @Volatile private var INSTANCE: BudgetDatabase? = null
        fun get(context: Context): BudgetDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, BudgetDatabase::class.java, "personal-budget.db").build().also { INSTANCE = it }
        }
    }
}
