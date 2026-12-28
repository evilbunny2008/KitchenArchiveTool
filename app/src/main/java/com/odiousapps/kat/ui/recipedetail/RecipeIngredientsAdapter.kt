/*
 * RecipeIngredientsAdapter.kt
 *
 * Copyright 2020 by MicMun
 */
package com.odiousapps.kat.ui.recipedetail

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.doOnTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import com.odiousapps.kat.MainApplication
import com.odiousapps.kat.R
import com.odiousapps.kat.databinding.IngredientsItemBinding
import com.odiousapps.kat.databinding.TabIngredientsBinding
import com.odiousapps.kat.db.model.DbIngredient

/**
 * Adapter for recipe ingredients.
 *
 * @author MicMun
 * @version 1.5, 23.11.21
 */
@SuppressLint("NotifyDataSetChanged")
class RecipeIngredientsAdapter(
   private val tabBinding: TabIngredientsBinding,
   private val recipeName: String,
   private val baseYield: Float,
   private val ingredients: List<DbIngredient>,
   private val progress: CookingProgress) :
   RecyclerView.Adapter<RecipeIngredientsAdapter.IngredientsViewHolder>() {

   init {
      setYieldInput(progress.chosenYield ?: baseYield)
      tabBinding.yieldInput.doOnTextChanged { text, _, _, _ ->
         text?.toString()?.toFloatOrNull()?.let { progress.chosenYield = it }
         notifyDataSetChanged()
      }
      tabBinding.yieldMinus.setOnClickListener { calculateYield(false) }
      tabBinding.yieldPlus.setOnClickListener { calculateYield(true) }
      tabBinding.cpIngredientsBtn.setOnClickListener {
         copy()
      }
      tabBinding.shareIngredientsBtn.setOnClickListener { share() }
      if (ingredients.isEmpty()) tabBinding.shareIngredientsBtn.visibility = View.GONE
      if(ingredients.isNotEmpty()) {
         tabBinding.labelNoContent.visibility = View.GONE
      }
   }

   override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): IngredientsViewHolder {
      return IngredientsViewHolder.from(parent)
   }

   override fun getItemCount() = ingredients.size

   override fun onBindViewHolder(holder: IngredientsViewHolder, position: Int) {
      holder.bind(scaledIngredient(ingredients[position].ingredient, highlight = true),
                  position in progress.tickedIngredients) { pos, ticked ->
         if (ticked) progress.tickedIngredients.add(pos) else progress.tickedIngredients.remove(pos)
      }
   }

   /**
    * The ingredient line with its amount scaled to the chosen yield. With
    * [highlight], scaled amounts are wrapped in <b> for the list; without,
    * it is plain text (for the clipboard).
    */
   private fun scaledIngredient(raw: String, highlight: Boolean): String {
      var ingredient = raw.trim()
      val factor = getYieldInput() / baseYield
      if (factor != 1f) {
         // Replaces the first decimal found with a scaled value. This is usually the amount,
         // but there may be exceptions. We highlight it in bold print to make the user aware.
         ingredient = scaleIngredientAmount(amountRegexString, ingredient, factor, highlight)
         // Replace the decimal after a '-' with a scaled value, if there is a range of amounts.
         ingredient = scaleIngredientAmount("-\\s?$amountRegexString", ingredient, factor, highlight)
      }
      return ingredient
   }

   private fun calculateYield(increase: Boolean) {
      val current = getYieldInput()
      var future: Float

      val numbersSet = arrayListOf(
         1F,
         (4F/5F),
         (3F/4F),
         0.66F,  //actually calculating the value breaks the system, since the ui can only show two decimal places
         (1F/2F),
         0.33F,
         (1F/4F),
         0.12F,
         0F
      )

      if(increase){
         // If yield gets increased
         if(current>=1){
            // add one if above 1 portion
            future = current + 1
         } else {
            // calculate next bigger fraction
            var index = numbersSet.indexOf(current) - 1
            if(0 > index-1) {
               index = 0
            }
            future = numbersSet[index]
         }
      } else {
         if(current>1){
            future = (current - 1)
         } else {
            // calculate next smaller fraction
            var index = numbersSet.indexOf(current) + 1
            if(numbersSet.size < index) {
               index = numbersSet.size
            }
            future = numbersSet[index]
         }
      }

      setYieldInput(future)
   }

   class IngredientsViewHolder private constructor(val binding: IngredientsItemBinding) :
      RecyclerView.ViewHolder(binding.root) {
      /**
       * Binds the data to the views.
       *
       * @param ingredient Ingredient String to show in view.
       * @param ticked whether it has been ticked off.
       * @param onToggle records a tap (position, now ticked), so the tick outlives this view.
       */
      fun bind(ingredient: String, ticked: Boolean, onToggle: (Int, Boolean) -> Unit) {
         @Suppress("DEPRECATION")
         binding.ingredientsItemText.text = Html.fromHtml(ingredient)
         // The row is a CheckBox: set its box as well as the strike-through.
         binding.ingredientsItemText.isChecked = ticked
         setStrike(ticked)
         binding.ingredientsItemText.setOnClickListener {
            val pos = bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            // The click has already toggled the box.
            val now = binding.ingredientsItemText.isChecked
            onToggle(pos, now)
            setStrike(now)
         }
         binding.executePendingBindings()
      }

      private fun setStrike(on: Boolean) {
         val flags = binding.ingredientsItemText.paintFlags
         binding.ingredientsItemText.paintFlags =
            if (on) flags or Paint.STRIKE_THRU_TEXT_FLAG else flags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
      }

      companion object {
         fun from(parent: ViewGroup): IngredientsViewHolder {
            val layoutInflater = LayoutInflater.from(parent.context)
            val binding = IngredientsItemBinding.inflate(layoutInflater, parent, false)
            return IngredientsViewHolder(binding)
         }
      }
   }

   private fun getYieldInput(): Float {
      return try {
         tabBinding.yieldInput.text.toString().toFloat()
      } catch (_: NumberFormatException) {
         baseYield
      }
   }

   private fun setYieldInput(yieldAmount: Float) {
      tabBinding.yieldInput.setText(prettyString(yieldAmount))
   }

   private fun prettyString(f: Float): String {
      // 1f.toString() -> "1.0", but just "1" looks better in the ingredient list and rounded to two decimals, too
      val tmp = "%.2f".format(f).replace(',', '.').toFloat()
      return if (tmp.toInt().toFloat() == tmp) tmp.toInt().toString() else tmp.toString()
   }

   private fun scaleIngredientAmount(regexStr: String, ingredient: String, factor: Float, highlight: Boolean): String {
      return regexStr.toRegex().find(ingredient)?.let {
         val amount = it.groups[1]!! // don't include the "-\s?" on the second replace
         val fraction = it.groups[4]?.value // Unicode fraction
         val newValue = factor *
                        if (!fraction.isNullOrEmpty()) { // e.g. "1 ½", "¾"
                           val integer = it.groups[3]?.value ?: ""
                           amount.value.replace(fraction, fractionsMap[fraction]!!)
                              .replace(integer, integer.trim())
                        } else { // e.g. "4.5", "2,7"
                           amount.value.replace(',', '.')
                        }.toFloat()
         val scaled = prettyString(newValue)
         ingredient.replaceRange(amount.range, if (highlight) "<b>$scaled</b>" else scaled)
      } ?: ingredient
   }

   private fun copy() {
      // Copy what's shown: the amounts for the chosen yield, not the originals.
      val ingredientStr = ingredients.joinToString(separator = "\n") { scaledIngredient(it.ingredient, highlight = false) }
      val app = MainApplication.AppContext
      val clipBoardManager = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      val clipData = ClipData.newPlainText(app.getString(R.string.tab_ingredients_title), ingredientStr)
      // primaryClip is nullable on the getter but not the setter, so the
      // suggested `primaryClip = clipData` is a val and won't compile
      @Suppress("UsePropertyAccessSyntax")
      clipBoardManager.setPrimaryClip(clipData)
      Snackbar.make(tabBinding.ingredientsView, app.getString(R.string.copy_ing_message), Snackbar.LENGTH_SHORT).show()
   }

   /**
    * Sends the list, for the chosen yield, through the share sheet, e.g. to Nextcloud
    * Notes as a shopping list (upstream issue #69). Lines are a Markdown checklist,
    * which Notes shows as tick boxes and other apps show as plain text.
    */
   private fun share() {
      val list = ingredients.joinToString(separator = "\n") { "- [ ] " + scaledIngredient(it.ingredient, highlight = false) }
      val send = Intent(Intent.ACTION_SEND).apply {
         type = "text/plain"
         // No EXTRA_SUBJECT: Nextcloud Notes joins it to the text as "subject: text", which
         // put the recipe name in the title twice. The name is the text's first line instead.
         putExtra(Intent.EXTRA_TEXT, "$recipeName\n\n$list")
      }
      val context = tabBinding.root.context
      context.startActivity(Intent.createChooser(send, context.getString(R.string.share_ingredients)))
   }

   companion object {
      private val fractionsMap = mapOf(
         "½" to ".5",
         "⅓" to ".3333",
         "⅕" to ".2",
         "⅙" to ".1666",
         "⅛" to ".125",
         "⅔" to ".6666",
         "⅖" to ".4",
         "⅚" to ".8333",
         "⅜" to ".375",
         "¾" to ".75",
         "⅗" to ".6",
         "⅝" to ".625",
         "⅞" to ".875",
         "⅘" to ".8",
         "¼" to ".25",
         "⅐" to ".1429",
         "⅑" to ".1111",
         "⅒" to ".1"
      )

      // e.g. "4.5", "2,7", "1 ½", "¾"
      private val amountRegexString =
         "(((\\d+\\s?)?([${fractionsMap.keys.joinToString(separator = "")}]))|(\\d+([.,]\\d+)?))"
   }
}
