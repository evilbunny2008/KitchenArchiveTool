package com.odiousapps.kat.nextcloudapi

import android.app.Application
import android.content.Context
import android.util.Log
import com.nextcloud.android.sso.api.NextcloudAPI
import com.odiousapps.kat.db.DbRecipeRepository
import com.odiousapps.kat.services.sync.SyncProgressIndicatorInterface
import com.odiousapps.kat.util.Filesystem
import org.json.JSONObject
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.Executors

class Sync(mContext: Context) {

   private val mApplication = mContext.applicationContext as Application

   private val mAccounts: Accounts = Accounts(mContext.applicationContext)
   private val mAPI: NextcloudAPI = mAccounts.getApiToAccount()!!
   private val mCookbookAPI: CookbookAPI = CookbookAPI(mAPI)
   private var mClosed = false
   private var mFilesystem = Filesystem(mContext)
   private var mStatusCallbacks = arrayListOf<SyncProgressIndicatorInterface>()

   companion object {
      private val TAG = Sync::class.toString()
      const val METADATA = "METADATA"
      const val RECIPE = "recipe.json"
      const val NEW_FILE_MARKER = "NEWFILE"

      // Kitchen Archive Tool's dateModified/dateCreated are ISO 8601 date-time
      // strings (e.g. "2026-07-21T01:49:13+0000"), not integers -- confirmed
      // directly from the server's own response. The previous code read
      // this field with JSONObject.optInt(), which silently falls back to
      // its 0 default for any non-numeric value, so every single recipe
      // compared as "older than 0" and forced a full re-download on every
      // sync, regardless of whether anything had actually changed. This
      // was misattributed to an "upstream API inconsistency" (see the old
      // comment below, now corrected) -- it was a client-side parsing bug.
      private val DATE_MODIFIED_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ")

      /**
       * The local folder name for a recipe called [name]. Recipe names are
       * used as folder names, so a '/' (e.g. "Half/Half Pizza") would
       * otherwise turn into a sub-folder, and the recipe would sync but
       * never be found. Slashes become U+2215 (division slash), which looks
       * the same; names without one keep their existing folder unchanged.
       */
      fun folderNameFor(name: String): String {
         val safe = name.replace('/', '\u2215').replace('\u0000', ' ')
         return when (safe) {
            "", ".", ".." -> "_$safe"
            else -> safe
         }
      }
   }

   /**
    * Parses a Kitchen Archive Tool dateModified/dateCreated string (ISO 8601,
    * e.g. "2026-07-21T01:49:13+0000") into epoch seconds, for comparison.
    * Returns 0 if the field is missing or unparseable, matching the
    * previous code's "treat as very old / force re-download" fallback for
    * that case.
    */
   private fun parseDateModified(json: JSONObject): Long {
      val raw = json.optString("dateModified", "")
      if (raw.isEmpty()) return 0L
      return try {
         OffsetDateTime.parse(raw, DATE_MODIFIED_FORMATTER).toEpochSecond()
      } catch (_: DateTimeParseException) {
         try {
            // fall back to the standard colon-offset ISO format (e.g.
            // "+00:00" instead of "+0000"), in case a different server
            // version formats it that way
            OffsetDateTime.parse(raw).toEpochSecond()
         } catch (_: DateTimeParseException) {
            0L
         }
      }
   }

   /**
    * This function calls downloadRecipes() on the main thread.
    */
   fun synchronizeRecipesAsync() {
      if (mClosed) {
         throw ApiClosedException("The Api has already been closed. Please reinstantiate this class!")
      }

      Executors.newSingleThreadExecutor().submit {
         synchronizeRecipes()
      }
   }

   /**
    * This function starts a bidirectional sync with the cookbook api.
    * It requires that the api is not closed.
    *
    */
   fun synchronizeRecipes() {

      if (mClosed) {
         throw ApiClosedException("The Api has already been closed. Please reinstantiate this class!")
      }

      // mCookbookAPI is already initialized as a field, wrapping mAPI --
      // previously this line re-fetched a brand new NextcloudAPI connection
      // here and reassigned mCookbookAPI to wrap it, orphaning the original
      // mAPI connection (which is all closeAPI() actually closes) and
      // leaking a live AIDL connection to the Nextcloud Files app on every
      // single sync. Sync instances are always constructed immediately
      // before use (see SyncWorker.doWork()), so there was never a reason
      // to re-fetch here.
      val remoteList = mCookbookAPI.getRecipes()
      // recipe_id -> the folder its current name maps to, for spotting renames
      val recipeFolders = HashMap<String, String>()
      var i = 1
      for (recipe in remoteList) {
         val recipeMetadata = JSONObject(recipe)
         val recipeId = recipeMetadata.getString("recipe_id")
         val name = recipeMetadata.getString("name")
         Log.d(TAG, "Pulling Recipe: $name")
         mStatusCallbacks.forEach {
            it.updateProgress(i++, remoteList.size, name)
         }

         // dateModified is an ISO 8601 string, not an integer -- see
         // parseDateModified()'s doc comment for why this matters.
         val dateRemote = parseDateModified(recipeMetadata)
         val dateLocal = parseDateModified(readMetadata(name))

         // Todo: This breaks when both local and remote recipe have changed.
         //       The last one changed will be used.
         //       We need to think about if we want that. (When we implement editing)
         if (dateRemote > dateLocal || dateRemote == 0L) {
            Log.d(TAG, "Local Recipe out of date: $name")
            try {
               downloadRecipe(recipeMetadata)
            } catch (e: Exception) {
               e.printStackTrace()
               Log.e(TAG, "Error pulling recipe: ${e.message}")
            }
         } else if (dateRemote < dateLocal) {
            Log.w(TAG, "Remote Recipe out of date: $name")
            //update file on the remote
         } else {
            Log.d(TAG, "The Recipe is unchanged. Not syncing.")
         }
         recipeFolders[recipeId] = folderNameFor(name)
      }
      cleanOldRecipes(recipeFolders)
      addNewRecipes()
      // Deliberately not closing the API connection here -- both real
      // callers (SyncWorker, LoginActivity) already call closeAPI()
      // themselves right after this returns. Closing it a second time
      // here too meant every sync double-closed the connection; if that
      // throws (double-close isn't guaranteed to be a safe no-op), it
      // would propagate out of the caller's own closeAPI() call and get
      // reported as a sync failure even though synchronizeRecipes() had
      // already fully succeeded moments earlier -- including the local DB
      // insert of anything just downloaded, which would already be
      // sitting there correctly despite the misleading failure result.
   }

   /**
    * Uploads recipes that have the NEW_FILE_MARKER file present.
    * Only works on the currently selected useraccount
    */
   private fun addNewRecipes() {
      val username = mAccounts.getCurrentAccount()!!.name
      val externalDir = mFilesystem.getInternalStoragePath()
      val folders = File(externalDir, "recipes/$username/")
      val results = folders.listFiles()
      if (results != null) {
         for (folder in results) {
            if (File(folder, NEW_FILE_MARKER).exists()) {
               pushJsonToRemote(folder)
            }
         }
      }
   }

   /**
    * Uploads a recipe.
    * If a recipe already exists, it will retry with (Copy) appended to the recipe name.
    * It moves the recipe to the appropriate folder if (Copy) was appended.
    * Todo: Move Folder if (Copy) appended
    */
   private fun pushJsonToRemote(folder: File, recipeNameAppendix: String = "") {
      val json = JSONObject(mFilesystem.readInternalFile(File(folder, RECIPE)))
      json.put("name", json.get("name$recipeNameAppendix"))
      val id = mCookbookAPI.createRecipe(json)
      if (id != null) {
         json.put("id", id.toInt())
         mFilesystem.writeDataToInternal(
            "recipes/${folder.name}/${getUsername()}/",
            RECIPE,
            json.toString().toByteArray()
         )

         // this seems tedious, but I think the api is not quite ready.
         val remoteList = mCookbookAPI.getRecipes()
         for (recipe in remoteList) {
            val recipeId = JSONObject(recipe).getString("recipe_id")
            if (recipeId == id) {
               mFilesystem.writeDataToInternal(
                  "recipes/${getUsername()}/${folder.name}/",
                  METADATA,
                  JSONObject(recipe).toString().toByteArray()
               )
            }
         }
         File(folder, NEW_FILE_MARKER).delete()
      } else {
         Log.w(TAG, "Upload failed! Recipe probably already exists!")
         pushJsonToRemote(folder, "(Copy)")
      }
   }

   /**
    * If a recipe is no longer available on the server, it will be deleted from the filesystem locally.
    *
    * Todo: Think about moving the recipe to a different "DELETED" folder, to allow the user to restore it.
    */
   private fun cleanOldRecipes(recipeFolders: Map<String, String>) {
      Log.d(TAG, "Clean old recipes")
      val username = mAccounts.getCurrentAccount()!!.name
      val externalDir = mFilesystem.getInternalStoragePath()
      val folders = File(externalDir, "recipes/$username/")
      val results = folders.listFiles()
      if (results != null) {
         for (folder in results) {
            if (!File(folder, NEW_FILE_MARKER).exists()) {
               val metadataContent = mFilesystem.readInternalFile(File(folder, METADATA))
               if (metadataContent.isNotEmpty()) {
                  val id = JSONObject(metadataContent).getString("recipe_id")
                  val currentFolder = recipeFolders[id]
                  if (currentFolder == null) {
                     Log.d(TAG, "This recipe is to be deleted: ${folder.absolutePath}")
                     mFilesystem.deleteRecursive(folder)
                  } else if (folder.name != currentFolder) {
                     removeRenamedFolder(folder, File(folders, currentFolder), username)
                  }
               } else {
                  Log.w(TAG, "Metadatafile empty while cleaning old recipes!")
               }
            }
         }
      }
   }

   /**
    * A recipe renamed on the server is downloaded into a folder named after
    * its new name, while its old folder still holds the same recipe_id.
    * Kept, the old folder showed as a second copy that could never go away,
    * and deleting it deleted the renamed recipe on the server (deletes go
    * by recipe_id). The old folder is only removed once the new one has
    * downloaded; if that failed this sync, the old copy stays until the
    * next one. Its DB row moves to the new folder first, so the star
    * goes with it.
    */
   private fun removeRenamedFolder(oldFolder: File, newFolder: File, username: String) {
      if (!File(newFolder, METADATA).exists() || !File(newFolder, RECIPE).exists()) {
         Log.w(TAG, "Renamed recipe not downloaded yet, keeping ${oldFolder.name} for now")
         return
      }
      // Shared storage can be case-insensitive: after a rename that only changes case, both
      // names are the same directory, and deleting the "old" one would delete the recipe.
      val sameDir = try {
         java.nio.file.Files.isSameFile(oldFolder.toPath(), newFolder.toPath())
      } catch (_: Exception) {
         true
      }
      if (sameDir) return
      val newName = try {
         JSONObject(mFilesystem.readInternalFile(File(newFolder, RECIPE))).getString("name")
      } catch (e: Exception) {
         Log.w(TAG, "Could not read the renamed recipe, keeping ${oldFolder.name} for now: ${e.message}")
         return
      }
      Log.d(TAG, "Recipe renamed: ${oldFolder.name} -> ${newFolder.name}")
      try {
         DbRecipeRepository.getInstance(mApplication).moveRenamedRecipe(
            "/$username/${oldFolder.name}/$RECIPE", "/$username/${newFolder.name}/$RECIPE", newName)
      } catch (e: Exception) {
         // Only the star is at stake here; the folder still has to go.
         Log.e(TAG, "Could not move the renamed recipe's DB row: ${e.message}")
      }
      mFilesystem.deleteRecursive(oldFolder)
   }

   /**
    * Downloads a singular recipe from the remote api. The id is extracted from the
    * recipeMetadata-Json-Object. After that, the appropritate folder is created,
    * and all files downloaded to it.
    */
   private fun downloadRecipe(recipeMetadata: JSONObject) {
      val recipeId = recipeMetadata.getString("recipe_id")
      val name = recipeMetadata.getString("name")

      val recipe = mCookbookAPI.getRecipe(recipeId)
      val username = mAccounts.getCurrentAccount()!!.name
      val folder = folderNameFor(name)

      // use known name, recipe.json, to find recipe again when changes have been made.
      mFilesystem.writeDataToInternal("recipes/$username/$folder/", RECIPE, recipe.toByteArray())
      mFilesystem.writeDataToInternal("recipes/$username/$folder/", METADATA, recipeMetadata.toString().toByteArray())

      val sizes = arrayOf("thumb", "thumb16", "full")
      for (size in sizes) {
         try {
            val bytes = mCookbookAPI.getImage(recipeId, size)
            if (bytes != null) {
               mFilesystem.writeDataToInternal("recipes/$username/$folder/", "$size.jpg", bytes)
            }
         } catch (e: Exception) {
            Log.e(TAG, "Error pulling image - $size: ${e.message}")
         }
      }
   }

   private fun getUsername(): String {
      if (mAccounts.getCurrentAccount() == null) {
         Log.e(TAG, "There is no account, cannot create directory!")
         return "local"
      }
      return mAccounts.getCurrentAccount()!!.name

   }

   private fun readMetadata(name: String): JSONObject {
      val username = mAccounts.getCurrentAccount()!!.name
      val externalDir = mFilesystem.getInternalStoragePath()
      val file = File(externalDir, "recipes/$username/${folderNameFor(name)}/$METADATA")
      val json = mFilesystem.readInternalFile(file)
      if (json == "") {
         return JSONObject()
      }
      return JSONObject(json)
   }

   fun closeAPI() {
      mClosed = true
      mAPI.close()
   }

   fun registerUpdateCallback(callback: SyncProgressIndicatorInterface) {
      mStatusCallbacks.add(callback)
   }
}
