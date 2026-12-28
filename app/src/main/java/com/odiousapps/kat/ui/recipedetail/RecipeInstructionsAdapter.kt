/*
 * RecipeIngredientsAdapter.kt
 *
 * Copyright 2020 by MicMun
 */
package com.odiousapps.kat.ui.recipedetail

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.odiousapps.kat.R
import com.odiousapps.kat.databinding.InstructionsItemBinding
import com.odiousapps.kat.db.model.DbInstruction

/**
 * Adapter for recipe ingredients.
 *
 * @author MicMun
 * @version 1.2, 01.05.21
 */
class RecipeInstructionsAdapter(private val instructions: List<DbInstruction>,
                                private val progress: CookingProgress) :
   RecyclerView.Adapter<RecipeInstructionsAdapter.InstructionsViewHolder>() {

   override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): InstructionsViewHolder {
      return InstructionsViewHolder.from(parent)
   }

   override fun getItemCount() = instructions.size

   override fun onBindViewHolder(holder: InstructionsViewHolder, position: Int) {
      val ingredient = instructions[position].instruction.trim()
      holder.bind(position + 1, ingredient, position in progress.doneSteps) { pos ->
         if (!progress.doneSteps.remove(pos)) progress.doneSteps.add(pos)
      }
   }

   class InstructionsViewHolder private constructor(val binding: InstructionsItemBinding) :
      RecyclerView.ViewHolder(binding.root) {
      /**
       * Binds the data to the views.
       *
       * @param instruction Instruction String to show in view.
       */
      fun bind(counter: Int, instruction: String, done: Boolean, onToggle: (Int) -> Unit) {
         binding.instruction = instruction
         binding.counter = counter.toString()
         // Set from the stored state every time: a recycled row otherwise kept the
         // previous step's tick.
         setDone(done)
         //listener to mark as done or undone
         val onClick = { _: View ->
            val pos = bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
               onToggle(pos)
               setDone(binding.instructionsListSwitcher.currentView.id != R.id.instructionDoneSymbol)
            }
         }
         binding.instructionListPosition.setOnClickListener(onClick)
         binding.instructionDoneSymbol.setOnClickListener(onClick)
         binding.instructionsItemText.setOnClickListener(onClick)
         binding.executePendingBindings()
      }

      private fun setDone(done: Boolean) {
         val switcher = binding.instructionsListSwitcher
         val wanted = if (done) binding.instructionDoneSymbol else binding.instructionListPosition
         if (switcher.currentView !== wanted) switcher.displayedChild = switcher.indexOfChild(wanted)
         val flags = binding.instructionsItemText.paintFlags
         binding.instructionsItemText.paintFlags =
            if (done) flags or Paint.STRIKE_THRU_TEXT_FLAG else flags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
      }

      companion object {
         fun from(parent: ViewGroup): InstructionsViewHolder {
            val layoutInflater = LayoutInflater.from(parent.context)
            val binding = InstructionsItemBinding.inflate(layoutInflater, parent, false)
            return InstructionsViewHolder(binding)
         }
      }
   }
}
