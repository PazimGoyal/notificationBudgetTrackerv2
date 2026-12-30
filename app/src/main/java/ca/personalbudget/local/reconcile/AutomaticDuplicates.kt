package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.Transaction

/** Automatic merging is reversible, but it must still be selective. Identical
 * purchases from the same source can be genuine separate purchases. */
object AutomaticDuplicates {
    fun eligible(row:Transaction)=row.status in setOf("POSTED","REVIEW","DUPLICATE_REVIEW")&&
        row.kind !in setOf("HOLD","TRANSFER","CARD_PAYMENT")&&row.transferGroupId==null&&row.matchedTransactionId==null&&
        row.balanceTreatment=="AUTO"&&!row.rawText.contains("[Historical list]")&&row.amountMinor>0

    fun distinctSources(left:Collection<String>,right:Collection<String>):Boolean {
        val a=left.filter{it!="LEGACY"&&it.isNotBlank()}.toSet()
        val b=right.filter{it!="LEGACY"&&it.isNotBlank()}.toSet()
        if(a.isEmpty()||b.isEmpty()||a.intersect(b).isNotEmpty())return false
        if((NotificationDuplicates.LEGACY in a&&b.any(NotificationDuplicates::isNotification))||
            (NotificationDuplicates.LEGACY in b&&a.any(NotificationDuplicates::isNotification)))return false
        return true
    }

    fun strong(a:Transaction,b:Transaction,left:Collection<String>,right:Collection<String>):Boolean {
        if(!eligible(a)||!eligible(b)||a.userConfirmed&&b.userConfirmed)return false
        val sourcesA=NotificationDuplicates.sources(a,left);val sourcesB=NotificationDuplicates.sources(b,right)
        if(NotificationDuplicates.opposite(sourcesA,sourcesB))
            return NotificationDuplicates.strong(a,b,sourcesA,sourcesB)
        if(!distinctSources(left,right)||sourcesA.intersect(sourcesB).isNotEmpty())return false
        if(a.accountId==null||a.accountId!=b.accountId||!ImportReconciler.possible(a,b))return false
        val compatible=a.kind==b.kind||a.kind=="UNKNOWN"||b.kind=="UNKNOWN"||
            setOf(a.kind,b.kind).all{it in setOf("PURCHASE","FEE")}
        if(!compatible)return false
        val dayGap=StatementDates.daysApart(a.occurredAt,b.occurredAt)
        val similarity=ImportReconciler.similarity(a.merchant,b.merchant)
        // Allow a small settlement-date difference for statements, but only
        // with highly similar merchant descriptions.
        val statement=(left+right).any{it in setOf("CSV","PDF","SCREENSHOT")}
        if(sourcesA.isNotEmpty()&&sourcesB.isNotEmpty())return dayGap==0L&&similarity>=0.9&&
            kotlin.math.abs(a.occurredAt-b.occurredAt)<=3L*60L*1000L
        return dayGap==0L&&similarity>=0.9||statement&&dayGap<=2L&&similarity>=0.92
    }
}
