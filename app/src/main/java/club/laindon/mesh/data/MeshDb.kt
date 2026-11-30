package club.laindon.mesh.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [MeshRecord::class, Contact::class], version = 1, exportSchema = false)
abstract class MeshDb : RoomDatabase() {
    abstract fun records(): RecordDao
    abstract fun contacts(): ContactDao

    companion object {
        @Volatile
        private var instance: MeshDb? = null

        fun of(context: Context): MeshDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, MeshDb::class.java, "mesh.db",
            ).fallbackToDestructiveMigration().build().also { instance = it }
        }
    }
}
