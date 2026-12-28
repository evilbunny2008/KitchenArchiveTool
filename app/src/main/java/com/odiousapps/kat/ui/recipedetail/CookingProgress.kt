/*
 * CookingProgress.kt
 */
package com.odiousapps.kat.ui.recipedetail

import android.os.Bundle

/**
 * What the cook has ticked off and the yield they chose. The rows' own views
 * used to hold this, so rotating the screen (which rebuilds them) reset it, and
 * scrolling a long list did too, or showed a recycled row's tick on another
 * step. It lives in [RecipeViewModel] so it survives rotation, and is copied
 * into the saved state in case the app is stopped while in the background.
 */
class CookingProgress {
   val tickedIngredients = mutableSetOf<Int>()
   val doneSteps = mutableSetOf<Int>()
   var chosenYield: Float? = null

   fun isEmpty() = tickedIngredients.isEmpty() && doneSteps.isEmpty() && chosenYield == null

   fun saveTo(outState: Bundle) {
      outState.putIntArray(KEY_INGREDIENTS, tickedIngredients.toIntArray())
      outState.putIntArray(KEY_STEPS, doneSteps.toIntArray())
      chosenYield?.let { outState.putFloat(KEY_YIELD, it) }
   }

   fun restoreFrom(state: Bundle) {
      state.getIntArray(KEY_INGREDIENTS)?.let { tickedIngredients.addAll(it.toList()) }
      state.getIntArray(KEY_STEPS)?.let { doneSteps.addAll(it.toList()) }
      if (state.containsKey(KEY_YIELD)) chosenYield = state.getFloat(KEY_YIELD)
   }

   private companion object {
      const val KEY_INGREDIENTS = "progress_ticked_ingredients"
      const val KEY_STEPS = "progress_done_steps"
      const val KEY_YIELD = "progress_chosen_yield"
   }
}
