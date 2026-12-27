/*
 * RecipeDatabase.kt
 *
 * Copyright 2021 by MicMun
 */
package com.odiousapps.kat.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.odiousapps.kat.db.model.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Database for recipes.
 *
 * @author MicMun
 * @version 1.0, 19.02.21
 */
@Database(
   entities = [DbRecipeCore::class, DbInstruction::class, DbIngredient::class,
      DbTool::class, DbKeyword::class, DbRecipeKeywordRelation::class, DbReview::class],
   version = 6, exportSchema = false
)
abstract class RecipeDatabase : RoomDatabase() {
   abstract fun recipeDataDao(): RecipeDataDao

   companion object {
      @Volatile
      private var INSTANCE: RecipeDatabase? = null
      private const val NUMBER_OF_THREADS = 4
      val databaseWriteExecutor: ExecutorService = Executors.newFixedThreadPool(NUMBER_OF_THREADS)

      /**
       * No schema change. Up to version 5 a sync dropped the keyword links of every recipe
       * it didn't re-read, so this marks all recipes as unread: the next load reads every
       * recipe.json again and restores the links, keeping starred state (which a destructive
       * migration would lose).
       */
      private val MIGRATION_5_6 = object : Migration(5, 6) {
         override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE recipes SET fs_lastModified = 0")
         }
      }

      fun getDatabase(context: Context): RecipeDatabase {
         synchronized(this) {
            var instance = INSTANCE

            if (instance == null) {
               instance = Room
                  .databaseBuilder(context.applicationContext, RecipeDatabase::class.java, "recipe-db")
                  // dropAllTables = true per Google's own recommendation: otherwise Room can
                  // leave obsolete data behind when table names/existence change between versions
                  .addMigrations(MIGRATION_5_6)
                  .fallbackToDestructiveMigration(dropAllTables = true)
                  .build()
               INSTANCE = instance
            }
            return instance
         }
      }
   }
}
