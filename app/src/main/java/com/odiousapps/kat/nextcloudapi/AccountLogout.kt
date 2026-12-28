/*
 * AccountLogout.kt
 */
package com.odiousapps.kat.nextcloudapi

import android.accounts.AccountManager
import android.app.Application
import android.content.Context
import androidx.annotation.WorkerThread
import com.nextcloud.android.sso.AccountImporter
import com.nextcloud.android.sso.helper.SingleAccountHelper
import com.odiousapps.kat.db.DbRecipeRepository
import com.odiousapps.kat.services.sync.SyncScheduler
import com.odiousapps.kat.settings.PreferenceData
import com.odiousapps.kat.util.Filesystem
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Logs KAT out of one Nextcloud account. Nothing is deleted on the server:
 * KAT forgets the account's access token and removes what it downloaded for
 * it (recipe folder, DB rows and so the stars, cached avatar). The account
 * itself stays in the Nextcloud Files app, and can be added back.
 */
object AccountLogout {
   // Android-SingleSignOn (1.3.4) has no per-account log-out, only
   // AccountImporter.clearAllAuthTokens(), so its own keys are used: each
   // account's token is stored under this prefix plus the account name, and
   // the current account under the second key (see AccountImporter and
   // SingleAccountHelper). Check these if the library is updated.
   private const val SSO_ACCOUNT_KEY_PREFIX = "PREF_ACCOUNT_STRING"
   private const val SSO_CURRENT_ACCOUNT_KEY = "PREF_CURRENT_ACCOUNT_STRING"
   private const val NEXTCLOUD_ACCOUNT_TYPE = "nextcloud"

   /** @return the accounts KAT can still use once this one is gone. */
   @WorkerThread
   fun logOut(context: Context, accountName: String): List<String> {
      val app = context.applicationContext
      // Stop syncs first, so none downloads into the folder about to be removed.
      SyncScheduler.cancelAll(app)

      val prefs = AccountImporter.getSharedPreferences(app)
      val editor = prefs.edit().remove(SSO_ACCOUNT_KEY_PREFIX + accountName)
      if (prefs.getString(SSO_CURRENT_ACCOUNT_KEY, null) == accountName) editor.remove(SSO_CURRENT_ACCOUNT_KEY)
      editor.commit()

      Filesystem(app).getInternalStoragePath()?.let { storage ->
         val recipeDir = File(storage, "recipes/$accountName")
         DbRecipeRepository.getInstance(app as Application).deleteRecipesInDir(recipeDir.absolutePath)
         Filesystem(app).deleteRecursive(recipeDir)
      }
      AvatarCache.delete(app, accountName)
      return usableAccounts(app)
   }

   /** Makes [accountName] current and points the list and sync at it, as the account switcher does. */
   @WorkerThread
   fun switchTo(context: Context, accountName: String) {
      val app = context.applicationContext
      SingleAccountHelper.commitCurrentAccount(app, accountName)
      Filesystem(app).getInternalStoragePath()?.let { storage ->
         runBlocking { PreferenceData.getInstance().setRecipeDir(File(storage, "recipes/$accountName/").absolutePath) }
      }
      SyncScheduler.reschedule(app)
      SyncScheduler.syncNow(app)
   }

   /** Accounts KAT has been given access to (the same test the account switcher uses). */
   private fun usableAccounts(context: Context): List<String> =
      AccountManager.get(context).getAccountsByType(NEXTCLOUD_ACCOUNT_TYPE).mapNotNull { account ->
         try {
            AccountImporter.getSingleSignOnAccount(context, account.name).name
         } catch (_: Exception) {
            null
         }
      }
}
