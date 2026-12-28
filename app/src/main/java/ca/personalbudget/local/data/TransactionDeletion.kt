package ca.personalbudget.local.data

/** Calculate the complete deletion before committing it. A saved balance is a point-in-time
 * snapshot, not a running total: only covered, explicitly reversed entries amend the snapshot.
 * Live ledger movements disappear automatically when their rows disappear. */
object TransactionDeletion {
    data class Impact(
        val account:FinancialAccount,
        val before:Long,
        val after:Long,
        val snapshotAfter:Long,
        val coveredDeleted:Int,
        val appliedRemoved:Int
    ) {
        val delta get()=Math.subtractExact(after,before)
        val snapshotChanged get()=snapshotAfter!=account.balanceMinor
    }

    data class Plan(
        val deleted:List<Transaction>,
        val retainedForReview:List<Transaction>,
        val impacts:List<Impact>,
        val coveredCount:Int,
        val noBalanceEffectCount:Int,
        val errors:List<String>
    )

    fun plan(ids:List<Long>,rows:List<Transaction>,accounts:List<FinancialAccount>,
             reverseCovered:Boolean,includeLinked:Boolean=false):Plan {
        val byId=rows.associateBy{it.id}
        val selected=ids.distinct().mapNotNull{byId[it]}
        val deletedIds=selected.mapTo(linkedSetOf()){it.id}
        if(includeLinked)selected.forEach{row->ActivityEntries.counterpart(row,byId)?.let{deletedIds.add(it.id)}}
        val deleted=deletedIds.mapNotNull{byId[it]}.sortedBy{it.id}
        // Match the DAO's unlink operation: surviving counterpart remains for review,
        // so its independently applied movement is removed but saved balances stay put.
        val retained=rows.filter{it.id !in deletedIds&&it.matchedTransactionId?.let{counterpart->counterpart in deletedIds}==true}.sortedBy{it.id}
        val retainedIds=retained.mapTo(hashSetOf()){it.id}
        val accountById=accounts.associateBy{it.id}
        val changedAccountIds=(deleted+retained).mapNotNull{it.accountId}.distinct()
        val rowsByAccount=rows.groupBy{it.accountId}
        val deletedByAccount=deleted.groupBy{it.accountId}
        val errors=mutableListOf<String>()
        val impacts=changedAccountIds.mapNotNull{accountById[it]}.sortedWith(compareBy<FinancialAccount>{it.name.lowercase(java.util.Locale.ROOT)}.thenBy{it.id}).map{account->
            val present=rowsByAccount[account.id].orEmpty()
            val covered=deletedByAccount[account.id].orEmpty().filter{AccountLedger.effect(account,it)==BalanceEffect.COVERED_BY_SNAPSHOT}
            val applied=(deletedByAccount[account.id].orEmpty()+retained.filter{it.accountId==account.id})
                .count{AccountLedger.effect(account,it)==BalanceEffect.APPLIED}
            val before=AccountLedger.balance(account,present)
            val snapshotAfter=if(reverseCovered)covered.fold(account.balanceMinor){value,row->
                Math.subtractExact(value,AccountLedger.bookedMovement(account,row))
            }else account.balanceMinor
            val amended=account.copy(balanceMinor=snapshotAfter)
            if(snapshotAfter!=account.balanceMinor&&!InvestmentTracking.validAccount(amended))
                errors.add(account.name+": the correction would make the saved investment value invalid. Keep the saved balance or reconcile the investment value first.")
            val remaining=present.filterNot{it.id in deletedIds}.map{
                if(it.id in retainedIds)it.copy(status="REVIEW",transferGroupId=null,matchedTransactionId=null,balanceTreatment="AUTO",balanceTreatmentSnapshotAt=null)
                else it
            }
            Impact(account,before,AccountLedger.balance(amended,remaining),snapshotAfter,covered.size,applied)
        }
        val notCounted=deleted.count{row->
            val account=row.accountId?.let(accountById::get)
            account==null||AccountLedger.effect(account,row) !in setOf(BalanceEffect.APPLIED,BalanceEffect.COVERED_BY_SNAPSHOT)
        }
        return Plan(deleted,retained,impacts,impacts.sumOf{it.coveredDeleted},notCounted,errors)
    }
}
