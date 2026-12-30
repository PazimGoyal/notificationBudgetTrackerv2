package ca.personalbudget.local.data

/** Quick review never bypasses the explicit duplicate/transfer/hold flows. */
object QuickReview {
    fun canApprove(tx:Transaction,account:FinancialAccount?):Boolean =
        account!=null && !account.archived && tx.accountId==account.id && tx.currency.equals(account.currency,true) &&
            tx.status in setOf("REVIEW","POSTED") && tx.kind in setOf("PURCHASE","FEE","INCOME","REFUND") &&
            tx.transferGroupId==null && tx.matchedTransactionId==null && tx.amountMinor>0 &&
            !(tx.rawText.contains("[Historical list]")&&tx.status!="POSTED") &&
            ((tx.kind in setOf("INCOME","REFUND")&&tx.direction=="INFLOW") ||
                (tx.kind in setOf("PURCHASE","FEE")&&tx.direction=="OUTFLOW"))
    fun reason(tx:Transaction,account:FinancialAccount?):String=when{
        tx.status=="DUPLICATE_REVIEW"->"Resolve possible duplicates first."
        tx.rawText.contains("[Historical list]")&&tx.status!="POSTED"->"Verify the historical transaction date in the full editor before posting."
        tx.kind in setOf("TRANSFER","CARD_PAYMENT")||tx.transferGroupId!=null||tx.matchedTransactionId!=null->"Review both legs or confirm no link is needed."
        tx.status=="PENDING"||tx.kind=="HOLD"->"Review the settled transaction; don't post a pending hold."
        account==null||account.archived->"Choose an active account in Edit."
        !tx.currency.equals(account.currency,true)->"Account currency must match the transaction."
        else->"Verify the transaction type, direction and amount in Edit."
    }
}
