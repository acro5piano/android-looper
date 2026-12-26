package app.guitarlooper.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter fun kindToString(k: TakeKind): String = k.name
    @TypeConverter fun stringToKind(s: String): TakeKind = runCatching { TakeKind.valueOf(s) }.getOrDefault(TakeKind.Take)
}

@Database(entities = [SessionEntity::class, TakeEntity::class, AudioAssetEntity::class], version = 1, exportSchema = true)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): LooperDao

    companion object {
        fun open(context: Context, name: String = "looper.db"): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name).build()
    }
}
