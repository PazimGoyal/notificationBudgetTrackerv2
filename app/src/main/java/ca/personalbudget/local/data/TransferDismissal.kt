package ca.personalbudget.local.data

import androidx.room.Entity

/** Reject this particular pair, without disabling other potential links for either side. */
@Entity(tableName = "transfer_dismissals", primaryKeys = ["leftId", "rightId"])
data class TransferDismissal(val leftId: Long, val rightId: Long) {
    companion object {
        fun of(a: Long, b: Long) = TransferDismissal(minOf(a, b), maxOf(a, b))
    }
}
