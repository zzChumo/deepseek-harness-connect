package android.app

import android.content.Context
import javax.swing.JOptionPane

/** Placeholder view type for the date picker's callback signature. */
class DatePicker
class TimePicker

/**
 * Android's date/time pickers, standing in with a Swing input dialog.
 *
 * The desktop build has no Material pickers; a modal text dialog over the window is the smallest
 * honest replacement, and the values land in the same callbacks the phone code uses. (A proper
 * Compose picker is a polish item, not a port blocker.)
 */
class DatePickerDialog(
    private val context: Context,
    private val listener: OnDateSetListener?,
    private val year: Int,
    private val month: Int,
    private val day: Int,
) {
    fun interface OnDateSetListener {
        fun onDateSet(view: DatePicker?, year: Int, month: Int, day: Int)
    }

    fun show() {
        val initial = String.format(java.util.Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day)
        val input = JOptionPane.showInputDialog(null, "Date (yyyy-MM-dd)", initial) ?: return
        val parts = input.trim().split('-').mapNotNull { it.toIntOrNull() }
        if (parts.size == 3) listener?.onDateSet(DatePicker(), parts[0], parts[1] - 1, parts[2])
    }
}

class TimePickerDialog(
    private val context: Context,
    private val listener: OnTimeSetListener?,
    private val hourOfDay: Int,
    private val minute: Int,
    private val is24HourView: Boolean,
) {
    fun interface OnTimeSetListener {
        fun onTimeSet(view: TimePicker?, hourOfDay: Int, minute: Int)
    }

    fun show() {
        val initial = String.format(java.util.Locale.ROOT, "%02d:%02d", hourOfDay, minute)
        val input = JOptionPane.showInputDialog(null, "Time (HH:mm)", initial) ?: return
        val parts = input.trim().split(':').mapNotNull { it.toIntOrNull() }
        if (parts.size >= 2) listener?.onTimeSet(TimePicker(), parts[0], parts[1])
    }
}
