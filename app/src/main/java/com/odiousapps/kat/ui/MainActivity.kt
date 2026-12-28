/*
 * MainActivity.kt
 *
 * Copyright 2020 by MicMun
 */
package com.odiousapps.kat.ui

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.Patterns
import android.view.Menu
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SearchView.OnQueryTextListener
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.databinding.DataBindingUtil
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import androidx.navigation.ui.NavigationUI
import androidx.preference.PreferenceManager
import com.bumptech.glide.Glide
import com.odiousapps.kat.nextcloudapi.Accounts
import com.odiousapps.kat.nextcloudapi.AvatarCache
import com.odiousapps.kat.nextcloudapi.AvatarFetcher
import com.odiousapps.kat.nextcloudapi.CookbookAPI
import com.odiousapps.kat.nextcloudapi.RecipeImportClient
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import com.nextcloud.android.sso.AccountImporter
import com.nextcloud.android.sso.exceptions.AccountImportCancelledException
import com.nextcloud.android.sso.exceptions.NextcloudFilesAppAccountNotFoundException
import com.nextcloud.android.sso.exceptions.NoCurrentAccountSelectedException
import com.nextcloud.android.sso.helper.SingleAccountHelper
import com.nextcloud.android.sso.model.SingleSignOnAccount
import com.nextcloud.android.sso.ui.UiExceptionManager
import com.odiousapps.kat.MainApplication
import com.odiousapps.kat.R
import com.odiousapps.kat.data.CategoryFilter
import com.odiousapps.kat.data.RecipeFilter
import com.odiousapps.kat.data.SortValue
import com.odiousapps.kat.databinding.ActivityMainBinding
import com.odiousapps.kat.db.DbRecipeRepository
import com.odiousapps.kat.services.sync.SyncScheduler
import com.odiousapps.kat.settings.PreferenceData
import com.odiousapps.kat.ui.accountswitcher.AccountSwitcherBottomSheet
import com.odiousapps.kat.nextcloudapi.AccountLogout
import com.odiousapps.kat.ui.recipelist.RecipeSearchCallback
import com.odiousapps.kat.util.Filesystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.logging.Logger

/**
 * Main Activity of the app.
 *
 * @author MicMun
 * @version 2.0, 05.03.23
 */
class MainActivity : AppCompatActivity(), AccountSwitcherBottomSheet.AccountSwitcherHost {

   companion object {
      const val THEME_PREFERENCE_DEFAULT = 2

      /** Text shared to KAT from another app, passed on by LoginActivity. */
      const val EXTRA_SHARED_TEXT = "com.odiousapps.kat.SHARED_TEXT"

      /** The first web address in shared text: browsers often send "Page title https://...". */
      fun findSharedUrl(text: String): String? {
         val matcher = Patterns.WEB_URL.matcher(text)
         while (matcher.find()) {
            val url = matcher.group()
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) return url
         }
         return null
      }
   }

   private lateinit var binding: ActivityMainBinding
   private lateinit var drawerLayout: DrawerLayout
   private lateinit var currentSettingViewModel: CurrentSettingViewModel
   private lateinit var preferenceData: PreferenceData

   private var asyncFilter: RecipeFilter? = null
   private var mRecipeSearchCallback: RecipeSearchCallback? = null

   private var mAllowSearchToTrigger = true

   // Used to tell a paste (many characters arriving at once) apart from a
   // URL being typed character by character, and to avoid asking twice
   // about the same pasted URL (a paste followed by submit fires both).
   private var mLastSearchQueryLength = 0
   private var mLastOfferedImportUrl: String? = null

   override fun onCreate(savedInstanceState: Bundle?) {
      preferenceData = PreferenceData.getInstance()

      if (!preferenceData.isInitializedSync()) {
         lifecycleScope.launch(Dispatchers.Main) {
            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(application)
            preferenceData.migrateSharedPreferences(sharedPreferences)
            if (!preferenceData.isInitialized()) {
               preferenceData.setSort(SortValue.NAME_A_Z.sort)
               preferenceData.setTheme(THEME_PREFERENCE_DEFAULT)
               preferenceData.setStorageAccessed(false)
            }
         }
      }


      setTheme(R.style.AppTheme_Light)
      // apply theme
      when (preferenceData.getThemeSync()) {
         0 -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
         1 -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
         2 -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
      }

      super.onCreate(savedInstanceState)
      // targetSdk 35+ only enforces edge-to-edge on Android 15 and later;
      // this turns it on for older versions too (minSdk is 29), so every
      // device gets the same transparent bars and the inset handling below
      // applies everywhere. Also picks light/dark status bar icons from the
      // current night mode, replacing the deprecated android:statusBarColor.
      enableEdgeToEdge()
      binding = DataBindingUtil.setContentView(this, R.layout.activity_main)

      // targetSdk 35+ enforces edge-to-edge display, so content draws behind
      // the status bar by default -- without this, the app bar's icons
      // (menu/search/sort/account) render underneath the system status bar.
      // Pads the app bar down by exactly the status bar's height instead.
      ViewCompat.setOnApplyWindowInsetsListener(binding.appBar) { view, windowInsets ->
         val statusBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
         view.updatePadding(top = statusBarInsets.top)
         windowInsets
      }

      // Same edge-to-edge issue as the app bar above, but for the bottom
      // navigation/gesture bar -- without this, the last row of the recipe
      // list (and any other screen hosted here) renders underneath it.
      // Applied to the nav host container itself rather than per-fragment,
      // so every screen in the nav graph gets this fix in one place.
      ViewCompat.setOnApplyWindowInsetsListener(binding.navHostFragment) { view, windowInsets ->
         val navigationBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
         // Not just bottom: in landscape (common with 3-button
         // navigation), the nav bar moves to a side edge instead of
         // staying at the bottom -- the same insets object then reports
         // a non-zero left or right instead, with bottom at 0. Handling
         // only bottom leaves that side's content rendering underneath it.
         view.updatePadding(left = navigationBarInsets.left, right = navigationBarInsets.right, bottom = navigationBarInsets.bottom)
         windowInsets
      }

      // Same edge-to-edge issue as the app bar above, but for the nav
      // drawer -- without this, the header's icon+"KAT" text renders
      // underneath the status bar, and the last menu item(s) render
      // underneath the bottom navigation/gesture bar. fitsSystemWindows
      // ="true" on the NavigationView in XML alone isn't enough here:
      // this app already explicitly consumes/handles insets itself (see
      // appBar/navHostFragment just above), which takes precedence over
      // NavigationView's own legacy fitsSystemWindows-based inset
      // handling under enforced edge-to-edge (targetSdk 35+), so it
      // needs the same explicit listener treatment as everything else.
      // Both top and bottom padding are set in this one listener call,
      // not two separate ones -- only one OnApplyWindowInsetsListener can
      // be attached per view, so a second call here would just replace
      // this one rather than adding to it.
      ViewCompat.setOnApplyWindowInsetsListener(binding.navView) { view, windowInsets ->
         val statusBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
         val navigationBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
         view.updatePadding(top = statusBarInsets.top, bottom = navigationBarInsets.bottom)
         windowInsets
      }

      // toolbar
      setupToolbars()

      // drawer layout
      drawerLayout = binding.drawerLayout

      // settings
      val factory = CurrentSettingViewModelFactory(MainApplication.AppContext)

      with(binding) {
         currentSettingViewModel =
            ViewModelProvider(MainApplication.AppContext, factory)[CurrentSettingViewModel::class.java]
         navView.setNavigationItemSelectedListener { item ->
            setVisualSearchTerm("", false)
            when (item.itemId) {
               R.id.menu_all_categories -> currentSettingViewModel.setNewCategory(
                  CategoryFilter(
                     CategoryFilter.CategoryFilterOption.ALL_CATEGORIES
                  )
               )

               R.id.menu_uncategorized -> currentSettingViewModel.setNewCategory(
                  CategoryFilter(
                     CategoryFilter.CategoryFilterOption.UNCATEGORIZED
                  )
               )

               else -> {
                  if (item.groupId == R.id.menu_categories_group) {
                     currentSettingViewModel.setNewCategory(
                        CategoryFilter(
                           CategoryFilter.CategoryFilterOption.CATEGORY, item.title.toString()
                        )
                     )
                  }
               }
            }
            handleNavigationDrawerSelection(item.itemId)
            drawerLayout.closeDrawers()
            true
         }


         searchText.setOnClickListener {
            searchToolbar.visibility = View.VISIBLE
            normalToolbar.visibility = View.GONE
            searchbar.isIconified = false
         }

         backButton.setOnClickListener {
            searchToolbar.visibility = View.GONE
            normalToolbar.visibility = View.VISIBLE
         }

         sortorder.setOnClickListener {
            mRecipeSearchCallback?.showSortSelector()
         }

         accountSwitcher.setOnClickListener {
            AccountSwitcherBottomSheet().show(supportFragmentManager, "account_switcher")
         }

         searchbar.setOnQueryTextListener(object : OnQueryTextListener,
            android.widget.SearchView.OnQueryTextListener {

            override fun onQueryTextChange(qString: String): Boolean {
               val isPaste = qString.length - mLastSearchQueryLength > 1
               mLastSearchQueryLength = qString.length
               if (qString.trim() != mLastOfferedImportUrl) {
                  mLastOfferedImportUrl = null
               }
               if (mAllowSearchToTrigger) {
                  search(qString)
                  if (isPaste) {
                     offerImportIfUnknownUrl(qString)
                  }
               }
               return true
            }

            override fun onQueryTextSubmit(qString: String): Boolean {
               if (mAllowSearchToTrigger) {
                  search(qString)
                  offerImportIfUnknownUrl(qString)
               }
               return true
            }
         })
      }
      SyncScheduler.reschedule(applicationContext)
      updateProfilePicture()

      if (preferenceData.isSyncServiceEnabledSync()) {
         lifecycleScope.launch(Dispatchers.Main) {
            preferenceData.setStorageAccessed(true)
         }
      }
      handleIntent(intent)
   }

   private fun handleNavigationDrawerSelection(item: Int) {
      val navHostFragment = supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
      val navController = navHostFragment.findNavController()
      when (item) {
         R.id.menu_search_extended -> {
            navController.navigate(R.id.searchFormFragment)
            showToolbar(showToolbar = true, showSearch = false)
         }
         R.id.app_settings -> {
            navController.navigate(R.id.preferenceFragment)
            showToolbar(showToolbar = true, showSearch = false)
         }
         R.id.app_import_recipe -> {
            showImportRecipeDialog()
         }
         R.id.menu_all_categories, R.id.menu_uncategorized -> {
            navController.navigate(R.id.recipeListFragment)
            showToolbar(showToolbar = true, showSearch = true)
         }
         else -> {
            navController.navigate(R.id.recipeListFragment)
            showToolbar(showToolbar = true, showSearch = true)
         }
      }
   }

   override fun onNewIntent(intent: Intent) {
      super.onNewIntent(intent)
      handleIntent(intent)
   }

   // --- Recipe import from URL ---------------------------------------------
   //
   // Flow: ask for a URL -> download the page on-device and POST its HTML
   // (plus the URL) to the configured bridge script (RecipeImportClient),
   // which converts the page and returns recipe JSON-LD -> upload that JSON-LD into Cookbook ourselves, using the
   // NextcloudAPI connection this app already has via SSO for the current
   // account (CookbookAPI.createRecipe(), the same call the
   // copy-recipe-between-accounts feature already uses).
   //
   // The bridge script never sees, stores, or needs any Nextcloud
   // credential for any account -- its only job is "URL in, recipe JSON
   // out". An earlier version of this feature had the bridge upload
   // directly on the app's behalf, which meant getting it a dedicated app
   // password via Nextcloud's own Login Flow v2 (WebView + polling) and
   // storing that password encrypted on-device. None of that is needed
   // anymore now that the upload happens here instead.

   private fun showImportRecipeDialog(sharedUrl: String? = null) {
      val recipeUrlEditText = EditText(this).apply {
         hint = getString(R.string.recipe_import_dialog_hint)
         inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
         // From a share: filled in, but still confirmed with Import before anything is uploaded.
         sharedUrl?.let { setText(it) }
      }

      // Plain EditText has no built-in margin from a dialog's edges;
      // wrapping it in a padded container avoids the text field running
      // flush against the dialog's own frame.
      val margin = (24 * resources.displayMetrics.density).toInt()
      val container = FrameLayout(this).apply {
         setPadding(margin, margin / 2, margin, 0)
         addView(recipeUrlEditText)
      }

      val dialog = AlertDialog.Builder(this)
         .setTitle(R.string.recipe_import_dialog_title)
         .setView(container)
         .setPositiveButton(R.string.recipe_import_dialog_positive, null)
         .setNegativeButton(android.R.string.cancel, null)
         .show()

      // Replace the positive button's listener after show(): the one set
      // via the builder always dismisses the dialog, which would throw
      // away the input instead of letting the user fix an empty/bad URL.
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
         val recipeUrl = recipeUrlEditText.text.toString().trim()
         if (recipeUrl.isEmpty() || !Patterns.WEB_URL.matcher(recipeUrl).matches()) {
            recipeUrlEditText.error = getString(R.string.recipe_import_dialog_invalid_url)
            recipeUrlEditText.requestFocus()
            return@setOnClickListener
         }
         dialog.dismiss()
         fetchAndUploadRecipe(recipeUrl)
      }
   }

   /**
    * Called when a URL is pasted (or submitted) into the search bar. If no
    * recipe in the current account came from that URL, offers to import
    * it; if one did, swaps the search term for that recipe's name so it
    * shows up in the list (a name search on the URL itself never would).
    */
   private fun offerImportIfUnknownUrl(query: String) {
      val recipeUrl = query.trim()
      if (!recipeUrl.startsWith("http://", ignoreCase = true) &&
         !recipeUrl.startsWith("https://", ignoreCase = true)
      ) return
      if (!Patterns.WEB_URL.matcher(recipeUrl).matches()) return
      if (recipeUrl == mLastOfferedImportUrl) return
      mLastOfferedImportUrl = recipeUrl

      lifecycleScope.launch {
         val existing = withContext(Dispatchers.IO) {
            val recipeDir = preferenceData.getRecipeDir().first()
            DbRecipeRepository.getInstance(application).findRecipeByUrl(recipeUrl, recipeDir)
         }
         if (isFinishing || isDestroyed) return@launch
         // The search bar may have moved on while the lookup ran.
         if (binding.searchbar.query.toString().trim() != recipeUrl) return@launch

         if (existing != null) {
            val name = existing.recipeCore.name
            setVisualSearchTerm(name, false)
            search(name)
            return@launch
         }

         AlertDialog.Builder(this@MainActivity)
            .setTitle(R.string.recipe_import_search_prompt_title)
            .setMessage(getString(R.string.recipe_import_search_prompt, recipeUrl))
            .setPositiveButton(R.string.recipe_import_dialog_positive) { _, _ ->
               fetchAndUploadRecipe(recipeUrl)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
      }
   }

   private fun fetchAndUploadRecipe(recipeUrl: String) {
      lifecycleScope.launch {
         // getCurrentAccount() does blocking AccountManager IPC
         // (@WorkerThread), so it can't run on the main thread here.
         val account = withContext(Dispatchers.IO) { Accounts(this@MainActivity).getCurrentAccount() }
         if (account == null) {
            showImportResultDialog(false, getString(R.string.current_account_not_found_exception_message))
            return@launch
         }

         Toast.makeText(this@MainActivity, R.string.recipe_import_in_progress, Toast.LENGTH_SHORT).show()

         val fetchResult = withContext(Dispatchers.IO) {
            RecipeImportClient.importRecipe(this@MainActivity, recipeUrl)
         }
         when (fetchResult) {
            is RecipeImportClient.Result.Failure -> {
               showImportResultDialog(false, getString(R.string.recipe_import_failure, fetchResult.reason))
               return@launch
            }
            is RecipeImportClient.Result.Success -> uploadImportedRecipe(fetchResult.recipe)
         }
      }
   }

   private suspend fun uploadImportedRecipe(recipe: JSONObject) {
      val name = recipe.optString("name").ifEmpty { recipe.optString("url") }

      val newId = withContext(Dispatchers.IO) {
         val api = Accounts(this@MainActivity).getApiToAccount() ?: return@withContext null
          api.use { api ->
              CookbookAPI(api).createRecipe(recipe)
          }
      }

      if (newId != null) {
         showImportResultDialog(true, getString(R.string.recipe_import_upload_success, name))
         // So the new recipe shows up without needing a manual
         // pull-to-refresh -- same reasoning as RecipeListFragment's own
         // sync-on-resume fix.
         SyncScheduler.syncNow(applicationContext)
      } else {
         showImportResultDialog(false, getString(R.string.recipe_import_upload_failure, name))
      }
   }

   /**
    * A dialog rather than a toast: the import can take a while, and a
    * toast that fires while the person has looked away (or a long
    * failure reason that gets cut off) is easy to miss entirely.
    */
   private fun showImportResultDialog(success: Boolean, message: String) {
      if (isFinishing || isDestroyed) return
      AlertDialog.Builder(this)
         .setTitle(if (success) R.string.recipe_import_success_title else R.string.recipe_import_failure_title)
         .setMessage(message)
         .setPositiveButton(android.R.string.ok, null)
         .show()
   }

   fun getMenu(): Menu {
      return binding.navView.menu
   }

   override fun onSupportNavigateUp(): Boolean {
      val navController = this.findNavController(R.id.navHostFragment)
      return NavigationUI.navigateUp(navController, drawerLayout)
   }

   private fun setupToolbars() {
      binding.menuButton.setOnClickListener {
         binding.drawerLayout.openDrawer(
            GravityCompat.START
         )
      }
   }

   /**
    * Handle intent for search.
    *
    * @param intent incoming intent.
    */
   private fun handleIntent(intent: Intent?) {
      intent?.getStringExtra(EXTRA_SHARED_TEXT)?.let { shared ->
         // Handled once: the activity is recreated with the same intent on rotation.
         intent.removeExtra(EXTRA_SHARED_TEXT)
         val url = findSharedUrl(shared)
         if (url != null) {
            showImportRecipeDialog(url)
         } else {
            Toast.makeText(this, R.string.recipe_import_share_no_url, Toast.LENGTH_LONG).show()
         }
      }
      if (Intent.ACTION_SEARCH == intent?.action) {
         val query = intent.getStringExtra(SearchManager.QUERY)
         if (query != null) {
            search(query)
         }
      }
   }

   private fun search(query: String) {
      val filter = RecipeFilter(RecipeFilter.QueryType.QUERY_NAME, query)
      mRecipeSearchCallback?.searchRecipes(filter)
   }

   /**
    * This filter will be applied the next time the recipe-list is opened.
    * This is used for the advanced SearchFormFragment
    */
   fun setAsyncFilter(filter: RecipeFilter?) {
      asyncFilter = filter
   }

   /**
    * Get the filter set. Returns null if no filter exists.
    */
   fun getAsyncFilter(): RecipeFilter? {
      return asyncFilter
   }

   fun setVisualSearchTerm(value: String, focus: Boolean) {
      //Disable and reenable query trigger
      mAllowSearchToTrigger = false
      binding.searchbar.setQuery(value, false)
      mAllowSearchToTrigger = true

      if (focus) {
         binding.searchText.performClick()
      }
   }

   fun showToolbar(showToolbar: Boolean, showSearch: Boolean = true, showSort: Boolean = true) {
      if (showToolbar) {
         binding.appBar.visibility = View.VISIBLE
      } else {
         binding.appBar.visibility = View.GONE
      }
      if (showSearch) {
         binding.searchText.visibility = View.VISIBLE
      } else {
         binding.searchText.visibility = View.INVISIBLE
      }
      if (showSort) {
         binding.sortorder.visibility = View.VISIBLE
      } else {
         binding.sortorder.visibility = View.INVISIBLE
      }
   }

   fun setRecipeSearchCallback(callback: RecipeSearchCallback?) {
      mRecipeSearchCallback = callback
   }

   @Deprecated("Deprecated in Java")
   override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
      @Suppress("DEPRECATION")
      super.onActivityResult(requestCode, resultCode, data)
      try {
         AccountImporter.onActivityResult(
            requestCode, resultCode, data, this
         ) { account ->
            val context = applicationContext

            // As this library supports multiple accounts we created some helper methods if you only want to use one.
            // The following line stores the selected account as the "default" account which can be queried by using
            // the SingleAccountHelper.getCurrentSingleSignOnAccount(context) method
            SingleAccountHelper.commitCurrentAccount(context, account.name)

            // Get the "default" account
            var ssoAccount: SingleSignOnAccount? = null
            try {
               ssoAccount = SingleAccountHelper.getCurrentSingleSignOnAccount(context)
            } catch (e: NextcloudFilesAppAccountNotFoundException) {
               UiExceptionManager.showDialogForException(context, e)
            } catch (e: NoCurrentAccountSelectedException) {
               UiExceptionManager.showDialogForException(context, e)
            }
            SingleAccountHelper.commitCurrentAccount(context, ssoAccount!!.name)
            val username = ssoAccount.name


            val externalDir = Filesystem(context).getInternalStoragePath()
            val file = File(externalDir, "recipes/$username/")
            val prefs = PreferenceData.getInstance()
            runBlocking {
               withContext(Dispatchers.IO) {
                  prefs.setRecipeDir(file.absolutePath)
               }
            }
            PreferenceData.getInstance().setSyncServiceEnabled()

            updateProfilePicture()
            SyncScheduler.syncNow(applicationContext)
         }
      } catch (_: AccountImportCancelledException) {
      }
   }

   override fun onRequestPermissionsResult(
      requestCode: Int,
      permissions: Array<out String>,
      grantResults: IntArray
   ) {
      super.onRequestPermissionsResult(requestCode, permissions, grantResults)
      AccountImporter.onRequestPermissionsResult(requestCode, permissions, grantResults, this)
   }

   override fun onAccountSwitched() {
      updateProfilePicture()
   }

   override fun onLogOutRequested() {
      lifecycleScope.launch {
         val account = withContext(Dispatchers.IO) { Accounts(this@MainActivity).getCurrentAccount() } ?: return@launch
         if (isFinishing || isDestroyed) return@launch
         AlertDialog.Builder(this@MainActivity)
            .setTitle(getString(R.string.log_out_confirm_title, account.name))
            .setMessage(R.string.log_out_confirm_message)
            .setPositiveButton(R.string.log_out_confirm_positive) { _, _ -> logOut(account.name) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
      }
   }

   /**
    * Runs on a plain background thread rather than lifecycleScope, so rotating
    * the screen part-way doesn't cancel it after the account is already gone.
    */
   private fun logOut(accountName: String) {
      val appContext = applicationContext
      val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
      java.util.concurrent.Executors.newSingleThreadExecutor().submit {
         val remaining = AccountLogout.logOut(appContext, accountName)
         if (remaining.isNotEmpty()) {
            AccountLogout.switchTo(appContext, remaining.first())
            mainHandler.post { if (!isDestroyed) onAccountSwitched() }
         } else {
            LoginActivity.markLoggedOut(appContext)
            mainHandler.post {
               appContext.startActivity(
                  Intent(appContext, LoginActivity::class.java)
                     .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
               )
            }
         }
      }
   }

   private fun updateProfilePicture() {
      // SingleAccountHelper.getCurrentSingleSignOnAccount() is documented
      // @WorkerThread (it does blocking AccountManager/Binder IPC calls) --
      // this was previously being called directly on the main thread here.
      lifecycleScope.launch {
         val ssoAccount = try {
            withContext(Dispatchers.IO) {
               SingleAccountHelper.getCurrentSingleSignOnAccount(applicationContext)
            }
         } catch (_: NextcloudFilesAppAccountNotFoundException) {
            Logger.getLogger(this::class.java.name).severe("Please install the nextcloud app.")
            return@launch
         } catch (_: NoCurrentAccountSelectedException) {
            Logger.getLogger(this::class.java.name).severe("Please select an account.")
            return@launch
         }

         // long-press indicator of the current account -- doesn't affect the
         // tap behavior, which opens the system account chooser as before
         binding.accountSwitcher.tooltipText = ssoAccount.name

         // Shows instantly from a previous fetch (AvatarCache is keyed by
         // account name, so unlike Glide's own cache -- deliberately left
         // disabled below -- there's no risk of a stale image from a
         // *different* account leaking through here after a switch).
         val cachedBytes = withContext(Dispatchers.IO) { AvatarCache.read(applicationContext, ssoAccount.name) }
         if (cachedBytes != null) {
            loadAvatar(cachedBytes)
         }

         // Refreshed in the background regardless of whether a cached
         // image was just shown, so the cache (and the displayed image,
         // if it actually changed) stay current without ever blocking on
         // the network first. See AvatarFetcher's doc comment: fetched
         // ourselves, rather than handed to Glide as a URL/SingleSignOnUrl,
         // because nextcloud-commons:sso-glide's Glide integration leaks
         // the underlying network resource on every load.
         val freshBytes = withContext(Dispatchers.IO) {
            val api = Accounts(applicationContext).getApiToAccount()
             api.use { api ->
                 api?.let { AvatarFetcher.fetchAvatarBytes(it, ssoAccount) }
             }
         }
         if (freshBytes != null) {
            withContext(Dispatchers.IO) { AvatarCache.write(applicationContext, ssoAccount.name, freshBytes) }
            // Skip the reload entirely if nothing actually changed: Glide
            // resets the target to .placeholder() before swapping in a new
            // image on every load, even when the bytes are identical --
            // triggering a visible flicker back to the placeholder icon on
            // every single screen open, which defeats the point of caching
            // (a correct cache hit would otherwise be invisible, since the
            // avatar was already showing correctly from cachedBytes above).
            if (cachedBytes == null || !freshBytes.contentEquals(cachedBytes)) {
               loadAvatar(freshBytes)
            }
         } else if (cachedBytes == null) {
            // nothing cached and the fetch failed -- fall back to the placeholder
            loadAvatar(null)
         }
      }
   }

   private fun loadAvatar(bytes: ByteArray?) {
      Glide
         .with(this@MainActivity)
         // Both Glide cache layers are deliberately skipped: AvatarCache
         // above already handles persistence (correctly keyed per
         // account), so Glide caching these bytes too would just be
         // redundant -- and a stale image from a *different* account
         // silently lingering here after switching would be a real,
         // confusing correctness bug.
         .load(bytes)
         .skipMemoryCache(true)
         .diskCacheStrategy(DiskCacheStrategy.NONE)
         .placeholder(R.drawable.ic_baseline_account_circle_24)
         .error(R.drawable.ic_baseline_account_circle_24)
         .apply(RequestOptions.circleCropTransform())
         .into(binding.accountSwitcher)
   }

   fun setSortIcon(sort: SortValue) {
      val id = when (sort) {
         SortValue.NAME_A_Z -> R.drawable.sort_alphabetical_ascending
         SortValue.NAME_Z_A -> R.drawable.sort_alphabetical_descending
         SortValue.DATE_ASC -> R.drawable.sort_calendar_ascending
         SortValue.DATE_DESC -> R.drawable.sort_calendar_descending
         SortValue.TOTAL_TIME_ASC -> R.drawable.sort_clock_ascending_outline
         SortValue.TOTAL_TIME_DESC -> R.drawable.sort_clock_descending_outline
      }

      binding.sortorder.setImageDrawable(ContextCompat.getDrawable(this, id))
   }
}
