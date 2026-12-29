package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Persist only the exact pair rejected by the user, not a broad merchant/amount rule. */
@Entity(tableName="duplicate_dismissals",primaryKeys=["leftId","rightId"],
    foreignKeys=[
        ForeignKey(entity=Transaction::class,parentColumns=["id"],childColumns=["leftId"],onDelete=ForeignKey.CASCADE),
        ForeignKey(entity=Transaction::class,parentColumns=["id"],childColumns=["rightId"],onDelete=ForeignKey.CASCADE)
    ],indices=[Index("rightId")])
data class DuplicateDismissal(val leftId:Long,val rightId:Long) {
    companion object {
        fun of(a:Long,b:Long)=DuplicateDismissal(minOf(a,b),maxOf(a,b))
    }
}
